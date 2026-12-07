package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.repository.SmsGateway;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
import com.chilsuitjo.back.notification.rule.NoticeText;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import com.chilsuitjo.back.notification.rule.SmsMode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 아웃박스 문자 작업자(04 4-2). 한 번 돌 때:
 *
 * <ol>
 *   <li>보낼 시각이 지난 줄을 {@code SKIP LOCKED}로 잠가 {@code SENDING}으로 바꾸고 커밋한다
 *   <li>트랜잭션 밖에서 번호를 읽고 업체를 부른다(번호는 이 안에서만 쓰고 저장·로그하지 않음)
 *   <li>결과를 줄마다 새 트랜잭션으로 적는다
 * </ol>
 *
 * <p>업체에 닿지 못하면 {@code notice.send.retry}(1분·5분, 그 뒤 15분마다) 간격으로 다시 시도하고, 넣은 지 {@code
 * delivery.unknown-after}(3일)가 지나면 최종 실패로 둔다(06 0-1). 최종 실패는 "다시 보내기 → 또 실패면 혼자 진행"으로 이어지므로(03
 * 1-1), 업체 장애를 받는 사람 탓으로 돌리지 않으려고 짧게 포기하지 않는다.
 *
 * <p>업체를 부르기 직전에 밤 보류와 하루 한도({@link SmsSendGate})를 본다. 닿으면 보내지 않고 미룬다(실패가 아님).
 *
 * <p>문자 모으기(03 1-4, 04 4-2, NOTI-1): 연결된 회원에게 가는 요청·재통지 문자를 보낼 때, 같은 호실·같은 받는 자리의 보낼 시각이 된 다른 대기 줄을
 * 함께 잠가 한 통("확인할 일 N건이 있어요")으로 보낸다. 받는 사람·수신 거부·범위·밤·한도는 받는 사람마다 같아 이끄는 줄에서 한 번만 보고 한도도 한 통으로 센다.
 * 통지 행은 그대로 따로 두고 결과를 줄마다 적으며, 같은 업체 메시지 ID와 묶음 ID(이끄는 통지 ID)를 남겨 전달 결과가 함께 적힌다. 가입 전 상대·링크를 담은
 * 문자·정산 끝내기는 모으지 않는다.
 *
 * <p>업체 호출 중에 앱이 멈추면 줄이 {@code SENDING}으로 남고, 켜질 때 다시 보내지 않고 전달 결과 조회로 맞춘다(OPS-1, 2주차). 그래서 "자동으로 두
 * 번 보내지 않는다".
 */
@Service
public class OutboxWorker {

  private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);

  /** 한 통에 모으는 통지 수의 상한(이끄는 통지 포함). 넘는 줄은 다음 차례에 따로 모인다. */
  static final int COLLECT_LIMIT = 20;

  /** 이끄는 줄과 함께 잠가 가져온 줄. */
  private record Collected(UUID outboxId, UUID noticeId) {}

  /** 가져간 줄과 가져가기 전 보낼 시각(가져가면 {@code next_attempt_at}이 가져간 시각으로 바뀐다). */
  private record Claimed(UUID outboxId, Instant dueAt) {}

  /**
   * 문자 모으기 구간(06 0-1 {@code notice.collect}). 이끄는 줄의 보낼 시각 + 이 구간까지 보낼 시각이 되는 대기 줄을 함께 묶는다(첫 줄 기준,
   * 연장 없음, #677 3번). 운영은 설정에서 받고, 생성자로 만든 테스트 작업자는 문서 값 2분이다.
   */
  private Duration collectWindow = NoticeOutbox.DEFAULT_COLLECT;

  @Autowired
  void collectWindow(@Value("${notice.collect:2m}") Duration collectWindow) {
    if (collectWindow == null || collectWindow.isNegative()) {
      throw new IllegalArgumentException("notice.collect는 0 이상이어야 해요");
    }
    this.collectWindow = collectWindow;
  }

  private final OutboxRepository outbox;
  private final NoticeRepository notices;
  private final InviteLinks inviteLinks;
  private final LinkAddresses linkAddresses;
  private final RecipientDirectory recipients;
  private final SmsOptOuts smsOptOuts;
  private final SmsGateway gateway;
  private final Clock clock;
  private final TransactionTemplate transaction;
  private final int batchSize;
  private final List<Duration> retryDelays;
  private final Duration giveUpAfter;
  private final boolean sendingDisabled;
  private final DeliveryPollSchedule deliveryPollSchedule;
  private final SmsSendGate gate;
  private final SmsSendHold sendHold;

  /** 번호가 풀린 회원의 문자(#100). 직접 만든 테스트 작업자에서는 없고, 그때는 줄만 끝낸다. */
  private final MemberWithoutPhoneNotices withoutPhone;

  private final SmsRecipientScope scope;

  /**
   * 문자 줄의 보낸 결과를 적은 수({@code result} 태그 하나, 번호·ID 없음, 04 11장 "서비스 숫자" 발송 성공·실패). 업체를 부른 결과와, 업체를
   * 부르기 전 단계(번호·통지 조회 등)가 실패해 다시 시도하거나 포기한 줄을 센다. 결과를 적는 트랜잭션이 커밋된 뒤에만 센다. 모은 문자(NOTI-1)는 한 통으로 센다.
   * 값: {@code sent}·{@code unknown}(결과 모름, 보낸 것으로 봄)·{@code rejected}(업체 거절)·{@code held}(우리 설정
   * 오류)·{@code retry}·{@code not_sent}(다시 시도)·{@code gave_up}(기한이 지나 최종 실패). 보내기 전 취소·건너뛴 줄과 이미 끝난
   * 줄은 세지 않는다.
   */
  public static final String SEND_RESULT = "homestamp.sms.send.result";

  /**
   * {@link #SEND_RESULT}의 {@code result} 값 전부. 앱이 켜질 때 모두 0으로 만들어 둔다: 처음 생긴 카운터의 첫 표본이 이미 1이면
   * Prometheus의 {@code increase}가 그 한 건을 놓친다(#808 리뷰).
   */
  static final List<String> SEND_RESULTS =
      List.of("sent", "unknown", "rejected", "held", "retry", "not_sent", "gave_up");

  /** 결과별 카운터. 직접 만든 테스트 작업자에서는 비어 있고, 그때는 세지 않는다. */
  private final Map<String, Counter> sendResults;

  /** 운영 문자 범위 없이(모두 보냄) 만든다. 범위를 보지 않는 테스트가 쓴다. 앱은 범위를 받는 생성자로 만든다. */
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      int batchSize,
      List<Duration> retryDelays,
      Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      String smsMode) {
    this(
        outbox,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        batchSize,
        retryDelays,
        giveUpAfter,
        deliveryPollSchedule,
        gate,
        smsMode,
        phone -> true);
  }

  /** 운영 문자 범위만 받는다(보류 없음). 범위를 보는 테스트가 쓴다. */
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      @Value("${app.outbox.worker.batch-size:50}") int batchSize,
      @Value("${app.notice.send.retry:1m,5m,15m}") List<Duration> retryDelays,
      @Value("${app.delivery.unknown-after:3d}") Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      @Value("${" + SmsMode.PROPERTY + ":}") String smsMode,
      SmsRecipientScope scope) {
    this(
        outbox,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        batchSize,
        retryDelays,
        giveUpAfter,
        deliveryPollSchedule,
        gate,
        smsMode,
        scope,
        SmsSendHold.NEVER);
  }

  /** 운영 문자 범위 없이(모두 보냄) 전체 보류만 받는다. 보류를 보는 테스트가 쓴다. */
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      int batchSize,
      List<Duration> retryDelays,
      Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      String smsMode,
      SmsSendHold sendHold) {
    this(
        outbox,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        batchSize,
        retryDelays,
        giveUpAfter,
        deliveryPollSchedule,
        gate,
        smsMode,
        phone -> true,
        sendHold);
  }

  /** 번호 없는 회원 처리 없이(줄만 끝냄) 범위·보류를 받는다. 직접 만드는 테스트가 쓴다. */
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      int batchSize,
      List<Duration> retryDelays,
      Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      String smsMode,
      SmsRecipientScope scope,
      SmsSendHold sendHold) {
    this(
        outbox,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        batchSize,
        retryDelays,
        giveUpAfter,
        deliveryPollSchedule,
        gate,
        smsMode,
        scope,
        sendHold,
        null);
  }

  /** 발송 결과 지표 없이 만든다. 직접 만드는 테스트가 쓴다. */
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      int batchSize,
      List<Duration> retryDelays,
      Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      String smsMode,
      SmsRecipientScope scope,
      SmsSendHold sendHold,
      MemberWithoutPhoneNotices withoutPhone) {
    this(
        outbox,
        notices,
        inviteLinks,
        linkAddresses,
        recipients,
        smsOptOuts,
        gateway,
        clock,
        transactionManager,
        batchSize,
        retryDelays,
        giveUpAfter,
        deliveryPollSchedule,
        gate,
        smsMode,
        scope,
        sendHold,
        withoutPhone,
        null);
  }

  /**
   * 운영 생성자. {@code scope}는 운영 문자 범위(#588), {@code sendHold}는 전체 신규 문자 보류(#623), {@code
   * withoutPhone}은 번호가 풀린 회원에게 가는 문자를 서비스 안 알림으로 셈(#100), {@code meters}는 발송 결과 지표({@link
   * #SEND_RESULT})다.
   */
  @Autowired
  public OutboxWorker(
      OutboxRepository outbox,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      LinkAddresses linkAddresses,
      RecipientDirectory recipients,
      SmsOptOuts smsOptOuts,
      SmsGateway gateway,
      Clock clock,
      PlatformTransactionManager transactionManager,
      @Value("${app.outbox.worker.batch-size:50}") int batchSize,
      @Value("${app.notice.send.retry:1m,5m,15m}") List<Duration> retryDelays,
      @Value("${app.delivery.unknown-after:3d}") Duration giveUpAfter,
      DeliveryPollSchedule deliveryPollSchedule,
      SmsSendGate gate,
      @Value("${" + SmsMode.PROPERTY + ":}") String smsMode,
      SmsRecipientScope scope,
      SmsSendHold sendHold,
      MemberWithoutPhoneNotices withoutPhone,
      MeterRegistry meters) {
    if (retryDelays.isEmpty()) {
      throw new IllegalArgumentException("app.notice.send.retry가 비어 있어요");
    }
    // 기한은 문자를 보낸 뒤 결과를 적을 때 계산한다. 그때 틀린 설정이 드러나면 이미 보낸 문자 줄이 SENDING에 남으므로 만들 때 막는다.
    // DB(timestamptz)는 마이크로초까지라, 그보다 작은 단위가 있으면 보낸 시각과 기한이 같은 값으로 저장될 수 있다
    if (giveUpAfter == null
        || giveUpAfter.compareTo(Duration.ofNanos(1_000)) < 0
        || giveUpAfter.getNano() % 1_000 != 0) {
      throw new IllegalArgumentException("app.delivery.unknown-after는 1마이크로초 이상이고 마이크로초 단위여야 해요");
    }
    this.outbox = outbox;
    this.notices = notices;
    this.inviteLinks = inviteLinks;
    this.linkAddresses = linkAddresses;
    this.recipients = recipients;
    this.smsOptOuts = smsOptOuts;
    this.gateway = gateway;
    this.clock = clock;
    this.transaction = new TransactionTemplate(transactionManager);
    this.batchSize = batchSize;
    this.retryDelays = List.copyOf(retryDelays);
    this.giveUpAfter = giveUpAfter;
    this.deliveryPollSchedule = deliveryPollSchedule;
    this.gate = gate;
    this.sendHold = sendHold;
    this.withoutPhone = withoutPhone;
    this.sendResults =
        meters == null
            ? Map.of()
            : SEND_RESULTS.stream()
                .collect(
                    Collectors.toUnmodifiableMap(
                        r -> r,
                        r ->
                            Counter.builder(SEND_RESULT)
                                .tag("result", r)
                                .description("문자 줄의 보낸 결과를 적은 수(커밋 뒤)")
                                .register(meters)));
    this.scope = Objects.requireNonNull(scope, "scope");
    // 값 검사·조합 거절은 SmsModeGuard가 기동 전에 한다. 여기서는 모르는 값을 조용히 다른 방식으로 읽지 않게만 막는다
    this.sendingDisabled =
        SmsMode.parse(smsMode)
                .orElseThrow(() -> new IllegalStateException("문자 방식(app.sms.mode)을 읽을 수 없어요"))
            == SmsMode.DISABLED;
  }

  /** 이번 판에 업체가 우리 설정 때문에 요청을 받지 않았나({@code HELD}). 그러면 남은 줄은 다음 판으로 미룬다. */
  private volatile boolean heldThisRun;

  /**
   * 한 번 돌고 처리한 줄 수를 돌려준다. 한 줄에서 예외가 나도 나머지 줄은 처리한다. 전체 신규 문자 보류 중이면({@link SmsSendHold}) 줄마다 꺼내기 전에
   * 보고 멈춘다: 줄은 대기 그대로 남고 시도 수도 늘지 않는다. 이미 업체에 넘긴 줄의 전달 결과 조회는 이 작업자가 아니라 계속 돈다. 업체가 설정 오류({@code
   * HELD})로 답하면 전체 보류를 시작하고 이번 판도 멈춘다(저장이 실패하면 이 앱만 저장될 때까지 보류로 봄, {@link JpaSmsSendHold}).
   */
  public int runOnce() {
    int processed = 0;
    heldThisRun = false;
    while (processed < batchSize && !heldThisRun && !sendHold.isHeld()) {
      Claimed claimed = claim();
      if (claimed == null) {
        break;
      }
      UUID outboxId = claimed.outboxId();
      processed++;
      try {
        process(outboxId, claimed.dueAt());
      } catch (RuntimeException e) {
        log.error("아웃박스 줄 처리 실패: outbox={}, error={}", outboxId, e.getClass().getName());
      }
    }
    return processed;
  }

  private Claimed claim() {
    return transaction.execute(status -> {
      Instant now = clock.instant();
      List<Outbox> rows = outbox.lockDueSms(now, 1);
      if (rows.isEmpty()) {
        return null;
      }
      Outbox row = rows.getFirst();
      Instant dueAt = row.getNextAttemptAt();
      row.markSending(now);
      return new Claimed(row.getId(), dueAt);
    });
  }

  /**
   * 업체를 부르기 전 단계(통지·번호 읽기)에서 예외가 나면 업체에 닿지 않은 게 확실하므로 다시 시도하게 둔다. 부른 뒤 결과를 적다가 실패하면 줄이 {@code
   * SENDING}으로 남고 전달 결과 조회로 맞춘다(다시 보내지 않음).
   */
  private void process(UUID outboxId, Instant dueAt) {
    Optional<Notice> notice;
    Optional<String> phone;
    boolean memberWithoutPhone = false;
    boolean optedOut;
    boolean optedOutWithoutPhone = false;
    Optional<String> address = Optional.empty();
    boolean linkUnsendable = false;
    boolean memberLink = false;
    try {
      Outbox row = outbox.findById(outboxId).orElse(null);
      if (row == null) {
        return;
      }
      Optional<UUID> savedNoticeId = row.noticeId();
      if (savedNoticeId.isEmpty() || !("sms:" + savedNoticeId.get()).equals(row.getDedupeKey())) {
        transaction.executeWithoutResult(status ->
            outbox.findById(outboxId).filter(Outbox::isSending).ifPresent(Outbox::markFailed));
        log.error("문자 작업의 payload 또는 중복 방지 키가 올바르지 않음: outbox={}", outboxId);
        return;
      }
      notice = notices.findById(savedNoticeId.get());
      if (notice.isEmpty()) {
        // 호실이 지워져 통지도 함께 지워졌다(통지는 호실 CASCADE, 아웃박스는 FK 없음). 보낼 것이 없다.
        transaction.executeWithoutResult(status ->
            outbox.findById(outboxId).filter(Outbox::isSending).ifPresent(Outbox::markDone));
        return;
      }
      if (notice.get().getLinkId() != null
          && inviteLinks.isInvalidatedInvite(notice.get().getLinkId())) {
        cancelInvalidatedInvite(outboxId, notice.get().getId());
        return;
      }
      // 요청·재통지 문자인데 그 요청이 이미 기다림이 아니면(답함·거둠·닫힘·미확인) 보내지 않는다(WaitService.answered·withdrawn "대기 재통지를
      // 취소", #677 1번). 이 확인 뒤 업체를 부르는 동안 닫힌 요청의 문자는 나간다. 조회가 실패하면 예외라 다시 시도로 둔다
      if (outbox.isRequestClosed(notice.get().getId())) {
        cancelClosedRequest(outboxId, notice.get().getId());
        return;
      }
      if (sendingDisabled) {
        // disabled는 받는 사람을 읽지 않고 보내지 않은 채 끝낸다(decisions 2026-11-25·26 운영 문자 모드). 꺼진 동안의 문자가 켤 때
        // 한꺼번에
        // 나가지 않게 다시 시도하지 않고, 업체 실패가 아니라서 통지를 최종 실패로 두지도 않는다. 받는 사람 상태를 꾸며내지 않으려고 resolve를 부르지 않는다
        skipWhileDisabled(outboxId, notice.get().getId());
        return;
      }
      Recipient recipient = recipients.resolve(notice.get().getRecipientPartyId());
      phone = phoneOf(recipient);
      memberWithoutPhone = recipient instanceof Recipient.UnverifiedMember;
      // 수신 거부는 서비스 전체에서 그 번호로 보내지 않는다(03 K "수신 중단"). 넣을 때가 아니라 업체를 부르기 직전에 다시 본다: 넣은 뒤 거부한 번호에
      // 가지 않게(decisions 2026-11-27 수신 거부 조회 "발송 직전 재확인"). 조회가 실패하면 예외라 아래에서 보내지 않고 다시 시도로 둔다(false로
      // 바꾸지 않음)
      optedOut = phone.isPresent() && smsOptOuts.isOptedOut(phone.get());
      UUID linkId = notice.get().getLinkId();
      // 문자 그만 받기는 같은 번호로 초대된 자리의 번호를 비운다(03 K, #754). 그러면 위 검사가 번호 없음으로 끝나 수신 거부에 닿지 못하고, 통지가
      // 발송 요청됨에 남아 보낸 쪽이 "곧 보낼게요"에 멈췄다(F-20). 번호가 빈 초대 자리면 링크가 받은 번호의 HMAC으로 수신 거부를 다시 본다.
      // 다른 이유로 번호가 없는 자리(번호 없이 만든 자리·거절·받을 사람 없음)는 그대로 둔다. 조회가 실패하면 예외라 다시 시도로 둔다
      optedOutWithoutPhone =
          phone.isEmpty()
              && recipient instanceof Recipient.InviteeWithoutPhone
              && linkId != null
              && inviteLinks.invitePhoneHmac(linkId).map(smsOptOuts::isOptedOutHmac).orElse(false);
      if (phone.isPresent() && !optedOut && linkId != null) {
        // 링크 주소는 업체를 부르기 직전에 이 통지의 링크로만 만든다(통지마다 한 통이라 다른 통지의 링크가 섞이지 않음). 받는 자리가 다르거나 그 사이 닫힌
        // 링크면 빈 값이라 보내지 않는다. 조회가 실패하면 예외라 다시 시도로 둔다
        address =
            linkAddresses.inviteAddress(
                notice.get().getRoomRecordId(), linkId, notice.get().getRecipientPartyId());
        linkUnsendable = address.isEmpty();
      } else if (phone.isPresent()
          && !optedOut
          && recipient instanceof Recipient.VerifiedMember
          && notice.get().getResponseRequestId() != null) {
        // 연결된 회원의 요청 문자에는 토큰 없는 /r/ 주소를 붙인다(NOTI-3c, 08 13장 ③). 로그인한 받는 사람만 연다
        address = Optional.of(linkAddresses.memberAddress(notice.get().getId()));
        memberLink = true;
      }
    } catch (RuntimeException e) {
      log.warn("보내기 전 단계 실패, 다시 시도: outbox={}, error={}", outboxId, e.getClass().getName());
      finish(outboxId, null, SmsSendResult.retry());
      return;
    }
    if (phone.isEmpty() && memberWithoutPhone && withoutPhone != null) {
      // 번호가 풀린 회원(#100): 문자를 끈 회원과 같이 서비스 안 알림 시각으로 세고 통지는 취소로 끝낸다
      withoutPhone.settle(outboxId, notice.get().getId());
      return;
    }
    if (optedOutWithoutPhone) {
      skipOptedOut(outboxId, notice.get().getId());
      return;
    }
    if (phone.isEmpty()) {
      skipWithoutPhone(outboxId, notice.get().getId());
      return;
    }
    if (optedOut) {
      skipOptedOut(outboxId, notice.get().getId());
      return;
    }
    if (linkUnsendable) {
      skipUnsendableLink(outboxId, notice.get());
      return;
    }
    // 운영 문자 범위(#588) 밖이면 업체를 부르지 않고 한도도 쓰지 않는다. 판정이 실패하면 업체에 닿지 않았으니 다시 시도로 둔다
    boolean inScope;
    try {
      inScope = scope.allows(phone.get());
    } catch (RuntimeException e) {
      log.warn("운영 문자 범위 확인 실패, 다시 시도: outbox={}, error={}", outboxId, e.getClass().getName());
      finish(outboxId, null, SmsSendResult.retry());
      return;
    }
    if (!inScope) {
      cancelOutsideScope(outboxId, notice.get().getId());
      return;
    }
    // 밤 보류·하루 한도는 수신 거부·번호·링크 확인 뒤, 업체를 부르기 직전에 본다: 보내지 않을 문자로 한도를 쓰지 않게. 밤이면 아무것도 세지 않는다
    Instant now = clock.instant();
    Optional<Instant> holdUntil;
    SmsSendGate.Quota taken = SmsSendGate.Quota.NONE;
    try {
      holdUntil = gate.quietUntil(now);
      if (holdUntil.isEmpty()) {
        taken = gate.takeQuota(notice.get(), phone.get(), now);
        holdUntil = taken.hold();
      }
    } catch (RuntimeException e) {
      log.warn("문자 한도 확인 실패, 다시 시도: outbox={}, error={}", outboxId, e.getClass().getName());
      finish(outboxId, null, SmsSendResult.retry());
      return;
    }
    if (holdUntil.isPresent()) {
      boolean held;
      try {
        held = hold(outboxId, notice.get().getId(), holdUntil.get());
      } catch (RuntimeException e) {
        // 업체에 넘기지 않은 것이 확실하다. SENDING으로 남기면 "보냈을 수 있음"으로 다뤄져 다시 꺼내지 않으므로 다시 시도로 둔다
        log.warn("문자 미루기 실패, 다시 시도: outbox={}, error={}", outboxId, e.getClass().getName());
        finish(outboxId, null, SmsSendResult.retry());
        return;
      }
      // 한도 알림·지표는 미루기가 커밋된 뒤에만(06 NOTI-9b·9c). 실패해도 미루기는 그대로다
      if (held) {
        try {
          gate.reportHeld(taken);
        } catch (RuntimeException e) {
          log.warn("문자 한도 알림 실패(미루기는 그대로): outbox={}, error={}", outboxId, e.getClass().getName());
        }
      }
      return;
    }
    // 연결된 회원의 요청 문자면 같은 받는 사람·같은 호실의 보낼 시각이 된 줄을 모은다. 받는 사람·수신 거부·범위·밤·한도는 받는 사람마다 같아 다시 보지
    // 않고, 한도는 위에서 한 통으로 셌다
    List<Collected> collected = memberLink ? collect(notice.get(), dueAt, now) : List.of();
    SmsSendResult result = send(notice.get(), phone.get(), address, memberLink, collected.size());
    UUID leadId = notice.get().getId();
    if (result.outcome() == SmsSendResult.Outcome.SUPPRESSED) {
      // 앞 범위 검사를 지났는데 업체 접점에서 막혔다(빈틈). 앞 검사와 같이 보내기 전 취소로 끝낸다: 다시 시도하면 포기 때 최종 실패가 된다
      giveBack(outboxId, taken);
      cancelOutsideScope(outboxId, leadId);
      for (Collected other : collected) {
        cancelOutsideScope(other.outboxId(), other.noticeId());
      }
      return;
    }
    // HELD도 업체가 인증·권한 단계에서 받지 않아 접수되지 않았다: 다시 시도마다 세면 설정을 고칠 때까지 번호·계정·전체 한도가 바닥난다(#623 A 답)
    if (result.outcome() == SmsSendResult.Outcome.NOT_SENT
        || result.outcome() == SmsSendResult.Outcome.HELD) {
      giveBack(outboxId, taken);
    }
    if (collected.isEmpty()) {
      finish(outboxId, leadId, result, leadId);
    } else {
      finishCollected(outboxId, leadId, collected, result);
    }
    if (result.outcome() == SmsSendResult.Outcome.HELD) {
      startHold(outboxId);
    }
  }

  /**
   * 이끄는 통지와 한 통으로 보낼 다른 대기 줄을 잠가 {@code SENDING}으로 커밋한다(가져가기와 같은 모양). 모으기 대상이 아니거나 잠그기·읽기가 실패하면 이끄는
   * 줄만 보낸다: 남은 줄은 대기 그대로라 다음 차례에 나간다.
   */
  private List<Collected> collect(Notice lead, Instant dueAt, Instant now) {
    // 구간은 이끄는 줄의 보낼 시각에서 센다(작업자가 늦게 돌아도 넓어지지 않음). 미룬 줄은 미룬 시각이 기준이다
    Instant dueBy = (dueAt == null ? now : dueAt).plus(collectWindow);
    try {
      List<Collected> collected =
          transaction.execute(status -> {
            if (!outbox.isCollectable(lead.getId())) {
              return List.<Collected>of();
            }
            // 이끄는 통지를 먼저 잠근다: 통지 → 줄 순서(취소·복구와 같음)를 고정하고, 아래 묶음 적기가 기다리지 않게 한다
            notices.findForUpdate(lead.getId());
            List<Collected> rows = new ArrayList<>();
            for (Outbox row :
                outbox.lockCollectable(
                    lead.getRoomRecordId(),
                    lead.getRecipientPartyId(),
                    lead.getId(),
                    dueBy,
                    now,
                    COLLECT_LIMIT - 1)) {
              Optional<UUID> noticeId = row.noticeId();
              if (noticeId.isEmpty()) {
                continue; // 질의가 통지와 맞춘 줄이라 오지 않는다. 오면 그 줄은 대기 그대로 둔다
              }
              row.markSending(now);
              rows.add(new Collected(row.getId(), noticeId.get()));
            }
            if (!rows.isEmpty()) {
              // 업체를 부르기 전에 묶음을 DB에 남긴다. 결과를 적기 전에 앱이 멈춰도 어떤 통지가 같은 문자였는지 복구가 안다(묶음 통지는 질의가 이미 잠갔다)
              List<UUID> members = new ArrayList<>();
              members.add(lead.getId());
              rows.forEach(c -> members.add(c.noticeId()));
              notices.assignBatch(members, lead.getId());
            }
            return rows;
          });
      return collected == null ? List.of() : collected;
    } catch (RuntimeException e) {
      log.warn("문자 모으기 실패, 이 통지만 보냄: notice={}, error={}", lead.getId(), e.getClass().getName());
      return List.of();
    }
  }

  /** 설정 오류면 전체 보류를 시작한다. 실패해도 줄은 이미 대기로 남았고 이번 판은 멈추므로 다음 판에 다시 시도된다. */
  private void startHold(UUID outboxId) {
    try {
      sendHold.startForProviderConfig();
    } catch (RuntimeException e) {
      log.error("설정 오류인데 전체 문자 보류를 시작하지 못함: outbox={}, error={}", outboxId, e.getClass().getName());
    }
  }

  /** 요청이 나가지 않은 것이 확실한 시도의 한도를 되돌린다. 실패해도 이 줄의 다시 시도는 막지 않는다(더 센 쪽으로 남음). */
  private void giveBack(UUID outboxId, SmsSendGate.Quota taken) {
    try {
      gate.giveBack(taken);
    } catch (RuntimeException e) {
      log.warn("나가지 않은 문자의 한도 되돌리기 실패: outbox={}, error={}", outboxId, e.getClass().getName());
    }
  }

  /**
   * 밤 보류·하루 한도로 미룬다(06 0-1, NOTI-1b·9a~c). 줄은 {@code PENDING}으로 돌아가 그 시각에 다시 꺼내고, 통지는 {@code
   * REQUESTED} 그대로다. 실패·무응답으로 적지 않는다.
   *
   * <p>통지의 보낼 예정 시각(포기 기준, {@link #giveUpBase})은 <b>업체에 아직 한 번도 시도하지 않은 줄</b>일 때만 옮긴다(#370 Q1). 업체에
   * 닿지 못해 다시 시도하던 줄이 밤에 걸릴 때마다 옮기면 기준이 매일 아침 새로 잡혀 최종 실패("문자가 가지 않았어요"·[다시 보내기])가 끝내 오지 않는다.
   *
   * <p>예외: 설정 오류({@code HELD}, #623)는 업체가 요청을 접수하지 않은 것이라 다시 시도할 때마다 기준을 그 시각으로 옮긴다({@code finish}의
   * {@code HELD}). 설정이 틀렸던 기간은 업체 장애가 아니어서 포기 기한을 쓰지 않는다.
   */
  private boolean hold(UUID outboxId, UUID noticeId, Instant until) {
    return Boolean.TRUE.equals(
        transaction.execute(status -> {
          Outbox row = outbox.findById(outboxId).orElse(null);
          if (row == null || !row.holdUntil(until)) {
            return false;
          }
          // holdUntil이 이번 가져감을 되돌린 뒤의 횟수다. 0이면 업체를 부른 적이 없다. 한도 확인·미루기 저장 실패의 다시 시도도 횟수에 남아
          // 그 뒤 미루기는 기준을 옮기지 않는다(최종 실패가 이를 뿐 끝나지 않는 일은 없음)
          if (row.getAttempts() == 0) {
            notices.findForUpdate(noticeId).ifPresent(n -> n.deferTo(until));
          }
          return true;
        }));
  }

  /**
   * 운영 문자 범위(#588) 밖이다. 업체를 부르지 않고 통지와 줄을 함께 보내기 전 취소로 끝낸다(운영 정책으로 끝냄). 취소한 줄은 다시 꺼내지 않으므로 범위를 넓혀도
   * 이 문자는 나가지 않는다. 확인 요청·서비스 안 알림은 건드리지 않고, 최종 실패가 아니라 문자가 가지 않음·다시 보내기·혼자 진행을 열지 않는다. 기다림은 전달·열람
   * 증거가 있어야 시작하므로 이 취소로 시작하지도 않는다. 로그에는 범위 밖이라는 것만 남긴다(번호·허용 목록 없음).
   */
  private void cancelOutsideScope(UUID outboxId, UUID noticeId) {
    transaction.executeWithoutResult(status -> {
      Notice notice = notices.findForUpdate(noticeId).orElse(null);
      Outbox row = outbox.findById(outboxId).orElse(null);
      if (row == null || row.getStatus() != OutboxStatus.SENDING) {
        return;
      }
      if (notice != null) {
        notice.markCancelled(clock.instant());
      }
      // 통지가 그 사이 다른 일로 끝났어도(예: 번호 고치기 취소) 이 줄은 업체를 부르지 않았으니 SENDING("보냈을 수 있음")에 남기지 않는다
      row.markCancelledBeforeSend();
    });
    log.info("운영 문자 범위 밖이라 보내기 전 취소로 끝냄: notice={}", noticeId);
  }

  /**
   * 요청·재통지 문자를 가져갔는데 그 요청이 이미 기다림({@code WAITING})이 아니면 통지와 줄을 함께 보내기 전 취소로 끝낸다(03 K "보내기 전 취소"와 같은
   * 끝: 다시 보내기·혼자 진행·기다림 시작 없음). 줄이 이 작업자가 가져간 {@code SENDING}이고 통지가 발송 요청됨일 때만 바꾼다.
   */
  private void cancelClosedRequest(UUID outboxId, UUID noticeId) {
    Boolean cancelled =
        transaction.execute(status -> {
          Notice notice = notices.findForUpdate(noticeId).orElse(null);
          Outbox row = outbox.findById(outboxId).orElse(null);
          if (notice != null
              && row != null
              && row.getStatus() == OutboxStatus.SENDING
              && notice.markCancelled(clock.instant())) {
            row.markCancelledBeforeSend();
            return true;
          }
          return false;
        });
    if (Boolean.TRUE.equals(cancelled)) {
      log.info("요청이 이미 기다림이 아니라 보내기 전 취소로 끝냄: notice={}", noticeId);
    }
  }

  /**
   * 가져간 줄(첫 시도든 {@code RETRY} 뒤 다시 시도든)의 초대 링크가 업체에 보내기 전에 이미 무효면 이 시도는 보내지 않고 통지와 줄을 함께 취소로 끝낸다.
   * 줄이 이 작업자가 가져간 {@code SENDING}이고 통지가 발송 요청됨일 때만 바꾼다.
   */
  private void cancelInvalidatedInvite(UUID outboxId, UUID noticeId) {
    transaction.executeWithoutResult(status -> {
      Notice notice = notices.findForUpdate(noticeId).orElse(null);
      Outbox row = outbox.findById(outboxId).orElse(null);
      if (notice != null
          && row != null
          && row.getStatus() == OutboxStatus.SENDING
          && notice.markCancelled(clock.instant())) {
        row.markCancelledBeforeSend();
      }
    });
  }

  /**
   * 보낼 번호가 없다. 수신 거부·탈퇴·합류처럼 요청을 닫는 일이 넣은 뒤에 일어났거나, 문자 대신 서비스 안 알림으로 갔어야 하는 경우다. 업체 실패가 아니므로 통지를 최종
   * 실패로 두지 않는다("문자가 가지 않았어요"와 [다시 보내기]가 뜨면 이유가 틀리다). 줄만 보내지 않은 채 끝내고 운영이 볼 수 있게 남긴다.
   *
   * <p>연결된 회원의 번호 인증이 풀린 경우(다른 계정이 같은 번호를 인증, 불변식 8)는 여기로 오지 않고 {@link MemberWithoutPhoneNotices}가
   * 통지를 취소하고 서비스 안 알림 시각으로 센다(#100). 여기는 받을 회원이 없는 자리(번호 없는 초대 자리·거절·받을 사람 없음)와 그 처리가 없는 테스트 작업자다.
   * 문자 그만 받기로 번호가 비워진 초대 자리는 여기로 오지 않고 {@link #skipOptedOut}으로 간다(F-20).
   *
   * <p>번호를 고쳐 다시 초대할 때 옛 링크의 보내지 않은 문자를 막는 것은 이 작업자가 아니다. room이 {@code save} 안에서 넘긴 링크 ID의 줄을
   * {@link SmsCancellation}으로 취소하고(03 K "보내기 전 취소", room 호출은 아직 없음), 작업자는 {@code PENDING}만 가져가서 취소된
   * 줄을 보내지 않는다. 이미 가져간({@code SENDING}) 줄도 발송 직전 링크가 무효인 것을 확인하면 취소한다. 확인을 끝낸 뒤 업체 호출에 들어가는 경합은 막지
   * 못한다(#100).
   */
  private void skipWithoutPhone(UUID outboxId, UUID noticeId) {
    transaction.executeWithoutResult(status ->
        outbox.findById(outboxId).filter(Outbox::isSending).ifPresent(Outbox::markFailed));
    log.warn("보낼 번호가 없어 문자를 보내지 않음: notice={}", noticeId);
  }

  /**
   * 받는 번호가 수신 거부 목록에 있다. 연결된 회원이든 가입 전 상대(초대 번호)든 통지와 줄을 보내기 전 취소({@code CANCELLED})로 끝낸다(03 K "보내기
   * 전 취소", #100 7298606818 후속, 초대 번호는 A 7302051494 (나)). 회원은 서비스 안 알림이 따로 있어 보낸 쪽 한 줄이 그 알림 줄이 되고,
   * 초대 번호는 취소한 통지가 줄을 정하지 않아 보낸 쪽이 "곧 보낼게요"에 멈추지 않으며 수신 거부도 드러나지 않는다. 다시 초대 규칙은 바꾸지 않는다: 같은 번호는
   * 초대·번호 고치기의 {@code PHONE_OPTED_OUT} 검사가 막아 수신 거부인 동안 링크·통지가 다시 생기지 않고, 다른 번호로 고치면 옛 링크가 무효라 취소한
   * 통지는 다시 초대 때 닿지 않은 통지로 세지 않는다. 지금 번호와 같은 번호로 고치기는 예전처럼 {@code VALIDATION_FAILED}다(이 변경 전에도 같음).
   * 업체 실패가 아니므로 통지를 최종 실패로 두지 않는다("문자가 가지 않았어요"·[다시 보내기]가 뜨면 이유가 틀림). 예전에는 통지를 발송 요청됨에 남겨 보낸 쪽 한 줄이
   * "곧 보낼게요"에 멈췄다. 기다림 시작점은 바꾸지 않는다: 회원이면 서비스 안 알림을 읽을 때부터 센다(#492, 번호가 풀린 회원 {@link
   * MemberWithoutPhoneNotices}의 "알림을 만든 시각"과 다름). 로그에는 번호를 남기지 않는다.
   */
  private void skipOptedOut(UUID outboxId, UUID noticeId) {
    Boolean cancelled =
        transaction.execute(status -> {
          Notice notice = notices.findForUpdate(noticeId).orElse(null);
          Outbox row = outbox.findById(outboxId).orElse(null);
          if (row == null || !row.isSending()) {
            return false;
          }
          // 통지가 그 사이 다른 일로 끝났어도 이 줄은 업체를 부르지 않았으니 SENDING("보냈을 수 있음")에 남기지 않는다
          row.markCancelledBeforeSend();
          return notice != null && notice.markCancelled(clock.instant());
        });
    log.warn("받는 번호가 수신 거부라 문자를 보내기 전 취소함: notice={}, cancelled={}", noticeId, cancelled);
  }

  /**
   * 번호가 있는 두 결과만 보낸다. 인증 풀림·번호 지움·받을 사람 없음은 빈 값이다(#242). 판정할 수 없으면 {@code resolve}가 예외를 올려 다시 시도로
   * 둔다(빈 값으로 바꾸지 않음).
   */
  private static Optional<String> phoneOf(Recipient recipient) {
    return switch (recipient) {
      case Recipient.VerifiedMember member -> Optional.of(member.phone());
      case Recipient.Invitee invitee -> Optional.of(invitee.phone());
      case Recipient.UnverifiedMember unverified -> Optional.empty();
      case Recipient.InviteeWithoutPhone withoutPhone -> Optional.empty();
      case Recipient.Unavailable unavailable -> Optional.empty();
    };
  }

  /**
   * 통지의 링크로 이 받는 사람에게 보낼 주소를 만들 수 없다: 확인 뒤에 링크가 닫혔거나, 링크의 받는 자리·호실이 통지와 다르거나, 지금 키로 만든 토큰이 저장된 해시와
   * 다르다. 링크가 닫혔으면 무효 링크와 같이 취소로 끝낸다. 나머지는 다른 사람에게 갈 링크나 열리지 않는 링크를 보내지 않으려고 줄만 보내지 않은 채 끝내고 통지는 그대로
   * 둔다(업체 실패가 아님). 개발·설정 오류라 error로 남기고, 주소·토큰은 남기지 않는다.
   */
  private void skipUnsendableLink(UUID outboxId, Notice notice) {
    boolean invalidated;
    try {
      invalidated = inviteLinks.isInvalidatedInvite(notice.getLinkId());
    } catch (RuntimeException e) {
      // 아직 업체를 부르지 않았다. 다시 시도로 둔다(보내기 전 단계 실패와 같음)
      log.warn("보내기 전 단계 실패, 다시 시도: outbox={}, error={}", outboxId, e.getClass().getName());
      finish(outboxId, null, SmsSendResult.retry());
      return;
    }
    if (invalidated) {
      cancelInvalidatedInvite(outboxId, notice.getId());
      return;
    }
    transaction.executeWithoutResult(
        status -> outbox.findById(outboxId).ifPresent(Outbox::markFailed));
    log.error("통지의 링크로 이 받는 사람에게 보낼 주소를 만들 수 없어 보내지 않음: notice={}", notice.getId());
  }

  /** disabled에서 보내지 않고 끝낸다. 번호가 없을 때와 같은 끝(줄만 끝내고 통지는 그대로)이고, 로그로 이유를 구분한다. */
  private void skipWhileDisabled(UUID outboxId, UUID noticeId) {
    transaction.executeWithoutResult(status ->
        outbox.findById(outboxId).filter(Outbox::isSending).ifPresent(Outbox::markFailed));
    log.warn("문자 발송이 꺼져 있어(app.sms.mode=disabled) 보내지 않음: notice={}", noticeId);
  }

  private SmsSendResult send(
      Notice notice, String phone, Optional<String> address, boolean memberLink, int collected) {
    // 본문은 업체를 부르기 전에 만든다. 여기서 실패하면 업체에 닿지 않았으니 결과 모름이 아니라 다시 시도로 둔다
    String text;
    try {
      text =
          collected > 0
              ? NoticeText.ofMemberBatch(collected + 1, address.orElseThrow())
              : address
                  .map(value ->
                      memberLink
                          ? NoticeText.ofMember(notice.getKind(), value)
                          : NoticeText.of(notice.getKind(), value))
                  .orElseGet(() -> NoticeText.of(notice.getKind()));
    } catch (RuntimeException e) {
      log.warn("문자 본문을 만들지 못함, 다시 시도: notice={}, error={}", notice.getId(), e.getClass().getName());
      return SmsSendResult.retry();
    }
    try {
      return gateway.send(new SmsMessage(notice.getId(), phone, text));
    } catch (RuntimeException e) {
      // 업체에 닿았는지 모른다. 보낸 것으로 보고 다시 보내지 않는다. 예외 문구에 번호가 있을 수 있어 종류만 남긴다.
      log.warn(
          "문자 발송 중 예외, 결과 모름으로 둠: notice={}, error={}", notice.getId(), e.getClass().getName());
      return SmsSendResult.unknown();
    }
  }

  private void finish(UUID outboxId, UUID noticeId, SmsSendResult result) {
    finish(outboxId, noticeId, result, noticeId);
  }

  /** {@code batchLeadId}는 이 문자를 이끈 통지(모으기가 아니면 자기 자신). 보냈으면 통지에 묶음 ID로 남는다. */
  private void finish(UUID outboxId, UUID noticeId, SmsSendResult result, UUID batchLeadId) {
    String counted =
        transaction.execute(
            status -> record(outboxId, noticeId, result, batchLeadId, clock.instant()));
    count(counted);
  }

  /**
   * 모은 문자(NOTI-1)의 결과를 이끄는 줄과 모은 줄 모두에 <b>한 트랜잭션</b>으로 적는다. 한 줄만 적히고 나머지가 {@code SENDING}에 남으면 멈춘 줄
   * 복구가 업체가 받지 않은 줄까지 보낸 것으로 맞추기 때문이다. 통지를 ID 순서로 먼저 잠근다(취소·결과 조회와 같은 통지 → 줄 순서).
   */
  private void finishCollected(
      UUID leadOutboxId, UUID leadId, List<Collected> collected, SmsSendResult result) {
    String counted =
        transaction.execute(status -> {
          Instant now = clock.instant();
          List<UUID> ids = new ArrayList<>();
          ids.add(leadId);
          collected.forEach(c -> ids.add(c.noticeId()));
          ids.stream().sorted().forEach(notices::findForUpdate);
          String lead = record(leadOutboxId, leadId, result, leadId, now);
          for (Collected other : collected) {
            record(other.outboxId(), other.noticeId(), result, leadId, now);
          }
          return lead;
        });
    // 모은 문자는 업체에 한 통이라 이끄는 줄의 결과로 한 번 센다
    count(counted);
  }

  /** 결과를 적는 트랜잭션이 커밋된 뒤에 부른다({@link #SEND_RESULT}). */
  private void count(String result) {
    Counter counter = result == null ? null : sendResults.get(result);
    if (counter == null) {
      return;
    }
    try {
      counter.increment();
    } catch (RuntimeException e) {
      log.warn("문자 발송 결과 지표를 남기지 못함: result={}, error={}", result, e.getClass().getSimpleName());
    }
  }

  /** 한 줄의 결과를 적고 지표에 셀 결과 이름을 돌려준다(세지 않으면 null). 트랜잭션 안에서만 부른다. */
  private String record(
      UUID outboxId, UUID noticeId, SmsSendResult result, UUID batchLeadId, Instant now) {
    Outbox row = outbox.findById(outboxId).orElseThrow();
    if (!row.isSending()) {
      // 멈춘 줄 복구(SendingRecovery)가 이미 결과 모름으로 맞췄다. 되살리면(다시 시도) 자동으로 두 번 보내게 되고, 통지는 이미 앞으로 갔다
      log.warn("이미 끝난 문자 줄의 결과는 적지 않음: outbox={}, status={}", outboxId, row.getStatus());
      return null;
    }
    Notice notice = noticeId == null ? null : notices.findForUpdate(noticeId).orElse(null);
    switch (result.outcome()) {
      case SENT, UNKNOWN -> {
        row.markDone();
        if (notice != null) {
          // 전달 확인 기한은 보낸 이 순간의 설정으로 한 번만 정해 저장한다(06 0-1). 뒤에 설정을 바꿔도 이 통지의 기한은 그대로다
          Instant deliveryCheckDueAt = DeliveryPollSchedule.deadline(now, giveUpAfter);
          notice.markSent(
              result.providerMessageId(),
              now,
              deliveryPollSchedule.first(now, deliveryCheckDueAt),
              deliveryCheckDueAt,
              batchLeadId);
        }
        return result.outcome() == SmsSendResult.Outcome.SENT ? "sent" : "unknown";
      }
      case REJECTED -> {
        row.markDone();
        if (notice != null) {
          notice.markFailed(now);
        }
        return "rejected";
      }
      case HELD -> {
        // 운영 설정 오류(#623 (가)): 포기하지 않고 마지막 간격으로 계속 다시 시도한다. 설정을 고치면 알아서 나가고, 요청이 닫히면 기존 취소 규칙이
        // 끝낸다. 포기 기준을 이번 시각으로 옮겨(deferTo) 설정이 틀렸던 기간이 업체 장애 기한을 쓰지 않게 한다. 통지는 발송 요청됨 그대로("곧
        // 보낼게요")
        heldThisRun = true;
        Notice target =
            notice != null ? notice : row.noticeId().flatMap(notices::findForUpdate).orElse(null);
        if (target != null) {
          target.deferTo(now);
          target.leaveBatch();
        }
        row.retryAt(now.plus(retryDelays.getLast()));
        return "held";
      }
      case RETRY, NOT_SENT -> {
        Instant next = now.plus(retryDelay(row.getAttempts()));
        if (next.isAfter(giveUpDeadline(row, notice, now))) {
          if (noticeId == null) {
            UUID savedNoticeId =
                row.noticeId().orElseThrow(() -> new IllegalStateException("문자 작업에 통지 ID가 없어요"));
            notice = notices.findForUpdate(savedNoticeId).orElse(null);
            if (notice == null) {
              // 호실 삭제로 통지가 사라졌으면 보낼 대상도 없다.
              row.markDone();
              return null;
            }
          }
          row.markFailed();
          // disabled는 업체를 부른 적이 없어 업체 실패가 아니다: 통지를 최종 실패로 두지 않는다(skipWhileDisabled와 같음). 최종 실패는
          // 다시 보내기·문자가 가지 않음(03 1-1 ⑤)의 근거라, 앞 단계 장애로 포기한 줄이 혼자 진행을 열지 않게 한다.
          // 포기는 업체가 한 번도 접수하지 않은 채(연결 실패·계정·잔액·발신번호·호출 한도·보내기 전 단계 장애) 기한이 지난 것이라 받는 사람 탓이
          // 아니다: 확인되지 않은 운영 원인으로 남겨 ⑤의 근거에서 빼고, 다시 보내기 횟수는 그대로 둔다(#588 원칙, decisions 2026-12-07)
          if (notice != null && !sendingDisabled) {
            notice.markFailed(now, NoticeFailureCause.OPERATIONAL_SUSPECTED);
          }
          return "gave_up";
        }
        if (notice != null) {
          notice.leaveBatch();
        }
        row.retryAt(next);
        return result.outcome() == SmsSendResult.Outcome.RETRY ? "retry" : "not_sent";
      }
    }
    return null;
  }

  /**
   * 업체에 닿지 못한 문자를 포기하는 기준 시각. 넣은 시각이지만, 첫 업체 시도 전에 밤·한도로 미뤘으면 미룬 끝(통지 {@code scheduled_for})이다: 한도로
   * 며칠 미룬 문자가 처음 보내는 날 한 번 닿지 못했다고 바로 최종 실패(→ 다시 보내기·혼자 진행, 03 1-1)가 되지 않게. 미룬 시간은 업체 장애가 아니다. 다시
   * 시도하던 줄의 미루기는 기준을 옮기지 않는다({@link #hold}).
   */
  /**
   * 포기 기한: 기준 시각 + 업체 장애 기한 + 그 사이 전체 문자 보류로 꺼내지 않은 시간. 보류 기록을 읽지 못하면 이번에는 포기하지 않는다(모르는 채로 최종 실패를
   * 만들지 않음, 다음 시도에서 다시 본다).
   */
  private Instant giveUpDeadline(Outbox row, Notice known, Instant now) {
    Instant base = giveUpBase(row, known);
    try {
      return base.plus(giveUpAfter).plus(sendHold.heldBetween(base, now));
    } catch (RuntimeException e) {
      log.warn(
          "문자 보류 기간을 읽지 못해 이번에는 포기하지 않음: outbox={}, error={}", row.getId(), e.getClass().getName());
      return Instant.MAX;
    }
  }

  private Instant giveUpBase(Outbox row, Notice known) {
    // 미룬 적이 있을 때만 scheduled_for를 본다: 넣을 때 scheduled_for = 통지를 만든 시각이라, 그보다 뒤여야 미룬 끝이다
    Notice target =
        known != null ? known : row.noticeId().flatMap(notices::findForUpdate).orElse(null);
    Instant scheduled = target == null ? null : target.getScheduledFor();
    boolean deferred = scheduled != null && scheduled.isAfter(target.getCreatedAt());
    return deferred && scheduled.isAfter(row.getCreatedAt()) ? scheduled : row.getCreatedAt();
  }

  /** {@code attempts}번째 시도 뒤의 간격. 목록을 다 쓰면 마지막 간격을 계속 쓴다. */
  private Duration retryDelay(int attempts) {
    return retryDelays.get(Math.min(Math.max(attempts, 1), retryDelays.size()) - 1);
  }
}
