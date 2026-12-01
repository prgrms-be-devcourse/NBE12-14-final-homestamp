package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 보낼 때 받는 회원의 인증된 번호가 없는 문자(#100). 같은 번호로 다른 사람이 가입하면 앞 회원의 번호가 풀린다({@code Member.releasePhone}, 06
 * ACC-3a). 그 회원은 계정과 자리가 그대로라 요청을 받는 쪽으로 남지만, 번호를 다시 받는 길이 없다(A #100 7297915836).
 *
 * <p>문자를 끈 회원과 같은 규칙으로 끝낸다(03 1-1 "타이머 시작점", 06 NOTI-3d): 문자 통지는 보내기 전 취소({@code CANCELLED})로 끝내고,
 * 그 요청의 같은 종류 서비스 안 알림(요청과 함께 만든 응답 필요 알림·재통지 알림)을 만든 시각을 닿은 시각으로 본다. 요청 통지면 기다림이 시작되고, 재통지면 미확인
 * 기한이 적힌다({@link NoticeWaitStart#reached}). 알림 통지는 열람으로 바꾸지 않는다(읽은 것이 아님). 이렇게 하지 않으면 통지가 "곧 보낼게요"에
 * 남고, 회원이 알림을 열 때까지 재통지·미확인·⑤가 열리지 않는다.
 *
 * <p>그 알림이 없으면(서비스 안 알림을 만들기 전에 넣은 문자) 통지만 취소하고 기다림은 시작하지 않는다(만든 적 없는 알림 시각을 꾸며내지 않음). 요청이 이미 끝났으면
 * {@code reached}가 버린다. 요청이 없는 통지(알림 문자 등)도 취소만 한다.
 *
 * <p>잠금은 다른 통지 결과 적기와 같은 순서다(호실 → 통지 → 요청, {@link NoticeWaitStart}). 작업자가 가져간({@code SENDING}) 줄이고
 * 통지가 발송 요청됨일 때만 바꾼다. 트랜잭션이 되돌아가면 줄은 {@code SENDING}에 남아 멈춘 줄 복구가 다시 넘긴다.
 */
@Component
public class MemberWithoutPhoneNotices {

  private static final Logger log = LoggerFactory.getLogger(MemberWithoutPhoneNotices.class);

  private final NoticeRepository notices;
  private final OutboxRepository outbox;
  private final NoticeWaitStart waitStart;
  private final Clock clock;
  private final TransactionTemplate transaction;

  public MemberWithoutPhoneNotices(
      NoticeRepository notices,
      OutboxRepository outbox,
      NoticeWaitStart waitStart,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.notices = notices;
    this.outbox = outbox;
    this.waitStart = waitStart;
    this.clock = clock;
    this.transaction = new TransactionTemplate(transactionManager);
  }

  /** 가져간 줄과 그 문자 통지를 취소로 끝내고, 짝인 서비스 안 알림 시각으로 닿음을 적는다. */
  public void settle(UUID outboxId, UUID noticeId) {
    Boolean started =
        transaction.execute(status -> {
          waitStart.lockRoomOf(noticeId);
          Notice notice = notices.findForUpdate(noticeId).orElse(null);
          Outbox row = outbox.findById(outboxId).orElse(null);
          if (notice == null
              || row == null
              || !row.isSending()
              || !notice.markCancelled(clock.instant())) {
            return null;
          }
          row.markCancelledBeforeSend();
          Optional<Notice> shown = inAppPair(notice);
          return shown.isPresent() && waitStart.reached(shown.get(), shown.get().getCreatedAt());
        });
    if (Boolean.TRUE.equals(started)) {
      log.warn("받는 회원의 인증된 번호가 없어 문자를 취소하고 서비스 안 알림 시각부터 셈: notice={}", noticeId);
    } else if (started != null) {
      log.warn("받는 회원의 인증된 번호가 없어 문자를 취소함(기다림은 바꾸지 않음): notice={}", noticeId);
    }
  }

  /** 같은 요청·종류·받는 자리의 서비스 안 알림 통지 가운데 이 문자를 만든 때까지 만든 가장 최근 것. */
  private Optional<Notice> inAppPair(Notice sms) {
    if (sms.getResponseRequestId() == null
        || (sms.getKind() != NoticeKind.REQUEST && sms.getKind() != NoticeKind.RENOTIFY)) {
      return Optional.empty();
    }
    List<Notice> found =
        notices.findByRequest(
            sms.getResponseRequestId(),
            List.of(sms.getKind()),
            NoticeChannel.IN_APP,
            EnumSet.allOf(NoticeStatus.class));
    return found.stream()
        .filter(n -> sms.getRecipientPartyId().equals(n.getRecipientPartyId()))
        // 이 문자와 같은 행동(또는 그 앞)에서 만든 알림만 짝이다. 뒤에 만든 알림(다음 재통지 등)의 시각을 끌어오지 않는다
        .filter(n -> !n.getCreatedAt().isAfter(sms.getCreatedAt()))
        .findFirst();
  }
}
