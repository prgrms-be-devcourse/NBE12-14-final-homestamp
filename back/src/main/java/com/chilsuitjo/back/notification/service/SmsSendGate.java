package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.SmsQuotaRepository;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.QuietHours;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 아웃박스 문자를 업체에 넘기기 직전에 보는 두 문(06 0-1, NOTI-1b·9). 둘 다 문자를 버리지 않고 <b>미룬다</b>. 미룬 것은 실패도 무응답도 아니다:
 * 통지는 {@code REQUESTED}로 남고 기다림은 전달된 시각부터 세므로(03 1-4) 받는 사람이 불리해지지 않는다.
 *
 * <ol>
 *   <li>밤 보류({@code notice.quiet-hours}): 보내지 않고 끝나는 시각으로 미룬다
 *   <li>하루 한도: 받는 번호({@code sms.daily.recipient}), 보낸 사람 계정({@code sms.daily.member}), 서비스
 *       전체({@code sms.daily.total}에서 인증 문자 몫 {@code sms.daily.verify-reserve}를 뺀 데까지)를 한 트랜잭션에서 함께
 *       센다. 하나라도 닿으면 모두 되돌리고 다음 날 보류가 끝나는 시각으로 미룬다. 인증 문자는 아웃박스를 거치지 않고 {@code total}까지
 *       쓴다(decisions 2026-11-29)
 *   <li>보낸 사람은 받는 자리의 맞은편 자리 회원이다(초대·요청은 사람이 한 행동). 서버가 보내는 재통지·안내({@code INFO})는 계정 한도에 세지 않는다(03
 *       K "한도")
 * </ol>
 *
 * <p>세는 단위는 업체를 부르는 한 번이다(모으기 전이라 아웃박스 한 줄 = 문자 한 통, NOTI-9d). 센 뒤 업체가 실패로 답하거나 결과를 몰라도 되돌리지 않는다.
 * 요청이 업체로 나가지 않은 것이 확실할 때({@code NOT_SENT})만 이 시도에 센 세 키를 함께 되돌린다({@link #giveBack}, decisions
 * 2026-11-29가 2026-11-18을 바꿈). 그래서 업체 장애 동안의 다시 시도가 받는 번호의 하루 몫을 쓰지 않는다.
 *
 * <p>한도에 닿았을 때 알림(06 NOTI-9b·9c): 세 한도를 모두 보고 닿은 것을 각각 판단한다(받는 번호에 먼저 닿아도 계정·전체 한도도 본다). 보낸 사람 계정
 * 한도면 그 회원에게 서비스 안 알림 {@code SMS_DAILY_LIMIT_REACHED}를 하루 한 번(같은 {@code rate_counter}로 센다). 서비스 전체
 * 한도면 지표 {@code homestamp.sms.daily.total.reached}를 하나 올린다(태그 없음). 알림과 지표는 <b>미루기가 커밋된 뒤</b> {@link
 * #reportHeld}로 처리한다: 미루기 저장이 실패해 다시 시도로 가면 "내일 아침에 보내요" 알림이 남지 않는다. 알림이 실패해도 이미 커밋한 미루기는 그대로다.
 * Slack은 앱이 부르지 않고 모니터링의 Grafana 알림 규칙이 이 숫자로 보낸다(04 "장애 알림": 지표 이름·숫자만, 규칙과 수신 확인은 운영 활성화 때). 받는
 * 번호 한도에 닿은 사실은 보낸 쪽에 이유를 말하지 않는다(decisions 2026-11-13).
 *
 * <p>{@code app.sms.send-gate.enabled}는 테스트 클래스패스에서만 끈다: 테스트는 실제 시계와 같은 번호·같은 DB를 함께 써서, 켜 두면 밤에
 * 돌리거나 한 번호로 다섯 통을 넘기는 다른 테스트가 미뤄진다. 이 문을 보는 테스트는 켜고 시각을 정해 부른다. {@code prod}에서 끄면 시작하지 않는다.
 */
@Service
public class SmsSendGate {

  private static final Logger log = LoggerFactory.getLogger(SmsSendGate.class);

  private final SmsQuotaRepository quota;
  private final PhoneHmacs phoneHmacs;
  private final CounterpartReader counterparts;
  private final TransactionTemplate transaction;
  private final QuietHours quietHours;
  private final ZoneId zone;
  private final int recipientLimit;
  private final int memberLimit;
  private final int totalLimit;
  private final int verifyReserve;
  private final boolean enabled;
  private final InAppNotifier inApp;
  private final Counter totalReached;

  public SmsSendGate(
      SmsQuotaRepository quota,
      PhoneHmacs phoneHmacs,
      CounterpartReader counterparts,
      PlatformTransactionManager transactionManager,
      @Value("${app.zone}") ZoneId zone,
      @Value("${notice.quiet-hours.start}") LocalTime quietStart,
      @Value("${notice.quiet-hours.end}") LocalTime quietEnd,
      @Value("${sms.daily.recipient}") int recipientLimit,
      @Value("${sms.daily.member}") int memberLimit,
      @Value("${sms.daily.total}") int totalLimit,
      @Value("${sms.daily.verify-reserve}") int verifyReserve,
      @Value("${app.sms.send-gate.enabled:true}") boolean enabled,
      Environment environment,
      InAppNotifier inApp,
      MeterRegistry meters) {
    if (!enabled && environment.acceptsProfiles(Profiles.of("prod"))) {
      throw new IllegalStateException("prod에서는 밤 보류·하루 문자 한도(app.sms.send-gate.enabled)를 끌 수 없어요");
    }
    if (verifyReserve < 0 || verifyReserve >= totalLimit) {
      throw new IllegalStateException(
          "인증 문자 몫(sms.daily.verify-reserve)은 0 이상, 전체 한도(sms.daily.total) 미만이어야 해요");
    }
    this.quota = quota;
    this.phoneHmacs = phoneHmacs;
    this.counterparts = counterparts;
    this.transaction = new TransactionTemplate(transactionManager);
    this.zone = zone;
    this.quietHours = new QuietHours(quietStart, quietEnd, zone);
    this.recipientLimit = recipientLimit;
    this.memberLimit = memberLimit;
    this.totalLimit = totalLimit;
    this.verifyReserve = verifyReserve;
    this.enabled = enabled;
    this.inApp = inApp;
    this.totalReached =
        Counter.builder(TOTAL_REACHED)
            .description("서비스 전체 하루 문자 한도에 닿아 미룬 문자 수(06 NOTI-9c)")
            .register(meters);
  }

  /** 서비스 전체 한도에 닿아 미룬 문자 수 지표(06 NOTI-9c). 숫자만이고 태그가 없다. */
  static final String TOTAL_REACHED = "homestamp.sms.daily.total.reached";

  /** 밤 보류 시간이면 보낼 시각. 아무것도 세지 않는다. */
  Optional<Instant> quietUntil(Instant now) {
    if (!enabled) {
      return Optional.empty();
    }
    return quietHours.holdUntil(now);
  }

  /**
   * 이 문자 한 통을 오늘 한도에 센다. 셌으면 센 키를 담고 바로 보내면 된다. 한도에 닿았으면 아무것도 세지 않고 보낼 시각과 닿은 한도 전부를 돌려준다(알림은 하지
   * 않음, {@link #reportHeld}). 세 키는 늘 같은 순서(받는 번호 → 계정 → 전체)로 잠근다. 번호는 HMAC으로만 키에 쓴다. 보낸 사람은 잠그지 않고
   * 업체 호출 전에 짧게 읽는다. DB·HMAC·자리 조회 오류는 예외로 올린다(보내지 않고 다시 시도).
   */
  Quota takeQuota(Notice notice, String phone, Instant now) {
    if (!enabled) {
      return Quota.NONE;
    }
    LocalDate day = LocalDate.ofInstant(now, zone);
    String recipientKey = "sms:" + phoneHmacs.phoneHmac(phone);
    UUID sender = senderOf(notice);
    // 하나에 닿아도 나머지를 마저 본다(닿은 것을 모두 알아야 계정 알림·전체 지표를 빠뜨리지 않음). 하나라도 닿으면 모두 되돌린다
    Set<Limit> hit =
        transaction.execute(status -> {
          EnumSet<Limit> reached = EnumSet.noneOf(Limit.class);
          if (!quota.tryCount(recipientKey, day, recipientLimit)) {
            reached.add(Limit.RECIPIENT);
          }
          if (sender != null && !quota.tryCount("sms-member:" + sender, day, memberLimit)) {
            reached.add(Limit.MEMBER);
          }
          if (!quota.tryCount("sms-total", day, totalLimit - verifyReserve)) {
            reached.add(Limit.TOTAL);
          }
          if (!reached.isEmpty()) {
            status.setRollbackOnly();
          }
          return reached;
        });
    if (hit.isEmpty()) {
      List<String> keys =
          sender == null
              ? List.of(recipientKey, "sms-total")
              : List.of(recipientKey, "sms-member:" + sender, "sms-total");
      return new Quota(null, day, keys, Set.of(), null);
    }
    return new Quota(quietHours.nextDayStart(now), day, List.of(), Set.copyOf(hit), sender);
  }

  /**
   * 한도로 미룬 것이 커밋된 뒤 부른다(06 NOTI-9b·9c). 전체 한도에 닿았으면 지표를 올리고, 계정 한도에 닿았으면 보낸 사람에게 알린다. 둘 다 닿았으면 둘 다
   * 한다. 받는 번호 한도는 알리지 않는다. 실패는 로그만 남기고 올리지 않는다(미루기는 이미 커밋됨).
   */
  void reportHeld(Quota held) {
    if (held.reached().contains(Limit.TOTAL)) {
      // 06 NOTI-9c: 숫자만 알린다(번호·회원·호실 없이). Slack은 이 지표로 Grafana가 보낸다
      totalReached.increment();
      log.warn("서비스 전체 하루 문자 한도에 닿아 미룸: limit={}, verifyReserve={}", totalLimit, verifyReserve);
    }
    if (held.reached().contains(Limit.MEMBER) && held.sender() != null) {
      notifyMemberLimit(held.sender(), held.day());
    }
  }

  /**
   * 보낸 사람에게 계정 한도 알림을 그날 한 번만 남긴다(06 NOTI-9b). 한 번은 {@code rate_counter}의 {@code
   * sms-member-notice:<회원>}(한도 1)로 센다: 여러 작업자가 같은 날 함께 닿아도 하나만 센다. 알림과 세기는 한 트랜잭션이라 알림이 실패하면 세기도
   * 되돌려 다음 미루기 때 다시 남긴다. 탈퇴했거나 탈퇴 중인 회원에게는 알림이 만들어지지 않는다({@link InAppNotifier}). 실패는 로그만 남기고 미루기를
   * 막지 않는다. 문자를 보내지 않는다(알림만).
   */
  private void notifyMemberLimit(UUID sender, LocalDate day) {
    try {
      transaction.executeWithoutResult(status -> {
        if (quota.tryCount(MEMBER_NOTICE + sender, day, 1)) {
          inApp.notify(InfoCommand.account(sender, InAppTopic.SMS_DAILY_LIMIT_REACHED));
        }
      });
    } catch (RuntimeException e) {
      log.warn("계정 문자 한도 알림 실패(미루기는 그대로): error={}", e.getClass().getName());
    }
  }

  /** 계정 한도 알림을 하루 한 번 세는 키 앞부분. */
  static final String MEMBER_NOTICE = "sms-member-notice:";

  /**
   * 요청이 업체로 나가지 않은 것이 확실한 시도({@code NOT_SENT})에 센 한도를 모두 되돌린다. 한 트랜잭션이고, 실패하면 예외를 올린다(부르는 쪽은 로그만
   * 남기고 넘어간다: 더 센 쪽으로 남아 업체 한도를 넘지 않는다).
   */
  void giveBack(Quota taken) {
    if (taken.keys().isEmpty()) {
      return;
    }
    transaction.executeWithoutResult(
        status -> taken.keys().forEach(k -> quota.giveBack(k, taken.day())));
  }

  /**
   * 한도 확인 결과. {@code holdUntil}이 있으면 미루고 {@code reached}는 닿은 한도 전부, {@code sender}는 계정 한도를 센 회원이다.
   * 없으면 보내고, {@code keys}는 이번에 센 키다(문이 꺼졌으면 비었음). {@code day}는 센 날이다.
   */
  record Quota(
      Instant holdUntil, LocalDate day, List<String> keys, Set<Limit> reached, UUID sender) {
    static final Quota NONE = new Quota(null, null, List.of(), Set.of(), null);

    Optional<Instant> hold() {
      return Optional.ofNullable(holdUntil);
    }
  }

  /**
   * 계정 한도에 셀 회원. 재통지와 안내({@code INFO})는 서버가 보내 빈 값이다(03 K "한도", 사람이 한 행동이 만든 문자만 센다). 다시 보낸 통지는
   * 재통지를 다시 보낸 것이어도 보낸 측이 누른 문자라 센다(06 NOTI-6b). 그 밖의 문자는 받는 자리의 맞은편 자리 회원이 보낸 것이다: 초대는 초대한 측, 요청은
   * 요청한 측이고 한 호실의 자리는 두 측뿐이다. 맞은편 자리에 회원이 없으면 계정 한도에 세지 않는다.
   */
  private UUID senderOf(Notice notice) {
    if (!notice.isResend()
        && (notice.getKind() == NoticeKind.RENOTIFY || notice.getKind() == NoticeKind.INFO)) {
      return null;
    }
    RoomParties parties = counterparts.read(notice.getRoomRecordId(), PartySide.TENANT);
    UUID recipient = notice.getRecipientPartyId();
    PartyFacts other;
    if (parties.mine() != null && recipient.equals(parties.mine().partyId())) {
      other = parties.counterpart();
    } else if (parties.counterpart() != null && recipient.equals(parties.counterpart().partyId())) {
      other = parties.mine();
    } else {
      // 받는 자리가 이 호실의 두 자리 어디에도 없다(자리가 바뀐 뒤 등). 엉뚱한 계정에 세지 않고 받는 번호·전체 한도만 센다
      log.warn("문자 받는 자리를 호실에서 찾지 못해 계정 한도는 세지 않음: notice={}", notice.getId());
      return null;
    }
    return other == null ? null : other.memberId();
  }

  enum Limit {
    RECIPIENT,
    MEMBER,
    TOTAL
  }
}
