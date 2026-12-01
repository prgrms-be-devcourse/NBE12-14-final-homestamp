package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import com.chilsuitjo.back.notification.rule.OutboxKind;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 받는 회원이 서비스 안 알림으로 이미 본 요청의, 아직 나가지 않은 첫 요청 문자를 보내기 전 취소한다(#471 7298952277 2번, 03 K "보내기 전 취소").
 * 연결·다시 공유 뒤 확인 목록을 본 회원에게 같은 요청을 문자로 또 알리지 않으려는 것이다. 요청 문자는 모으기({@code notice.collect}) 뒤에 나가서 그사이
 * 목록을 보면 이 길을 탄다.
 *
 * <p>대상은 모두 만족하는 통지뿐이다: 문자이고 첫 요청 통지({@code REQUEST}, 재통지·다시 보내기·초대 링크 문자 아님), 발송 요청됨, 문자 줄이 아직
 * 작업자가 가져가지 않은 {@code PENDING}, 그 요청에서 받는 자리의 서비스 안 알림이 열람. 작업자가 가져간({@code SENDING}) 줄은 이미 업체로 가는
 * 중일 수 있어 그대로 둔다.
 *
 * <p>부르는 쪽이 호실과 통지를 잠근 뒤 부른다. 여기서는 문자 줄을 기다려 잠근다({@link OutboxRepository#lockByDedupeKeys}, 작업자가
 * 가져가는 중이면 그 결과를 봄). 잠금 순서는 다른 취소({@link SmsCancellationService})와 같은 호실 → 통지 → 문자 줄이다.
 */
@Component
@RequiredArgsConstructor
public class SeenSmsCancellation {

  private static final Logger log = LoggerFactory.getLogger(SeenSmsCancellation.class);

  private final NoticeRepository notices;
  private final OutboxRepository outbox;

  /**
   * @param locked 부르는 쪽이 잠근 발송 요청됨 문자 통지들
   * @param recipientPartyId 받는 자리(지금 회원이 본 사람)
   * @param at 취소 시각
   * @return 취소한 수
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int cancelSeen(List<Notice> locked, UUID recipientPartyId, Instant at) {
    List<Notice> targets =
        locked.stream()
            .filter(n -> n.getStatus() == NoticeStatus.REQUESTED)
            .filter(n -> n.getKind() == NoticeKind.REQUEST)
            .filter(n -> !n.isResend() && n.getLinkId() == null)
            .filter(n -> recipientPartyId.equals(n.getRecipientPartyId()))
            .filter(n -> notices.existsViewedInApp(n.getResponseRequestId(), recipientPartyId))
            .toList();
    if (targets.isEmpty()) {
      return 0;
    }
    Map<String, Outbox> rows =
        outbox
            .lockByDedupeKeys(OutboxKind.SMS, targets.stream().map(n -> key(n.getId())).toList())
            .stream()
            .collect(Collectors.toMap(Outbox::getDedupeKey, Function.identity()));
    int cancelled = 0;
    for (Notice notice : targets) {
      Outbox row = rows.get(key(notice.getId()));
      if (row == null
          || row.getStatus() != OutboxStatus.PENDING
          || !row.noticeId().map(notice.getId()::equals).orElse(false)) {
        continue;
      }
      row.markCancelled();
      notice.markCancelled(at);
      cancelled++;
      log.info("서비스 안 알림으로 본 요청의 미룬 첫 문자를 보내기 전 취소함: notice={}", notice.getId());
    }
    return cancelled;
  }

  private static String key(UUID noticeId) {
    return "sms:" + noticeId;
  }
}
