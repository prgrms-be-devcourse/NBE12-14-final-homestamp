package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.DeliveryPollSchedule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 멈춘 문자 줄 맞추기(OPS-1, 04 4-2 "업체 호출과 결과 저장 사이에 앱이 멈추는 경우", 05 {@code outbox} SENDING). 작업자는 업체를 부르기
 * 전에 줄을 {@code SENDING}으로 커밋한다. 그 뒤 앱이 멈추면 줄이 남는데, 업체가 받았는지 모르므로 <b>다시 보내지 않는다</b>("자동으로 두 번 보내지
 * 않는다").
 *
 * <p>결과 모름(작업자의 {@code UNKNOWN})과 같은 끝으로 맞춘다: 통지를 "보냄"으로 두고 지금 시각부터 전달 확인 기한({@code
 * delivery.unknown-after})까지 묶음 ID로 전달 결과를 묻는다(전달 결과 조회 작업자). 기한까지 결과가 없으면 그 작업자가 최종 실패로 두고, 사람이
 * [다시 보내기]를 누른다. 이 복구는 전달·열람 증거를 만들지 않으므로 기다림은 시작되지 않는다(03 1-4).
 *
 * <ul>
 *   <li>멈춘 줄: 가져간 지 {@code app.outbox.recovery.stale-after}가 지난 {@code SENDING}. 업체 호출은 연결·응답 제한 안에
 *       끝나므로(#467) 살아 있는 작업자의 줄이 아니다
 *   <li>통지가 이미 보낸 뒤 상태면(늦게 온 결과 등) 줄만 끝낸다. 상태는 앞으로만 간다
 *   <li>통지가 없으면(호실 삭제로 함께 지워짐) 줄만 끝낸다
 *   <li>한도로 센 횟수는 되돌리지 않는다(보냈을 수 있음, decisions 2026-11-18과 같은 원칙)
 * </ul>
 *
 * <p>업체에 통지 ID로 찾아 보는 일(사용자 정의 칸 검색)은 업체 구현(#467)과 확인이 끝나야 해서 여기서는 하지 않고, 그 뒤 전달 결과 조회가 묶음 ID로 묻는다.
 */
@Service
public class SendingRecovery {

  private static final Logger log = LoggerFactory.getLogger(SendingRecovery.class);

  private final OutboxRepository outbox;
  private final NoticeRepository notices;
  private final DeliveryPollSchedule deliveryPollSchedule;
  private final Clock clock;
  private final TransactionTemplate transaction;
  private final Duration staleAfter;
  private final Duration giveUpAfter;

  public SendingRecovery(
      OutboxRepository outbox,
      NoticeRepository notices,
      DeliveryPollSchedule deliveryPollSchedule,
      Clock clock,
      PlatformTransactionManager transactionManager,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter,
      @Value("${app.delivery.unknown-after:3d}") Duration giveUpAfter) {
    if (staleAfter == null || staleAfter.compareTo(Duration.ofMinutes(1)) < 0) {
      // 업체 호출 제한(수 초)보다 충분히 길어야 살아 있는 작업자의 줄을 가로채지 않는다
      throw new IllegalArgumentException("app.outbox.recovery.stale-after는 1분 이상이어야 해요");
    }
    this.outbox = outbox;
    this.notices = notices;
    this.deliveryPollSchedule = deliveryPollSchedule;
    this.clock = clock;
    this.transaction = new TransactionTemplate(transactionManager);
    this.staleAfter = staleAfter;
    this.giveUpAfter = giveUpAfter;
  }

  /** 멈춘 줄을 최대 {@code limit}개 맞춘다. 맞춘 줄 수. */
  public int runOnce(int limit) {
    Integer done =
        transaction.execute(status -> {
          Instant now = clock.instant();
          List<Outbox> rows = outbox.lockStaleSending(now.minus(staleAfter), limit);
          for (Outbox row : rows) {
            settle(row, now);
          }
          return rows.size();
        });
    int count = done == null ? 0 : done;
    if (count > 0) {
      log.warn("멈춘 문자 줄을 결과 모름으로 맞춤(다시 보내지 않음): count={}", count);
    }
    return count;
  }

  private void settle(Outbox row, Instant now) {
    Optional<UUID> noticeId = row.noticeId();
    if (noticeId.isEmpty() || !("sms:" + noticeId.get()).equals(row.getDedupeKey())) {
      // 작업자도 보내지 않는 모양이다(업체를 부르기 전에 실패로 끝냄)
      row.markFailed();
      log.error("멈춘 문자 줄의 payload 또는 중복 방지 키가 올바르지 않음: outbox={}", row.getId());
      return;
    }
    Notice notice = notices.findForUpdate(noticeId.get()).orElse(null);
    if (notice != null) {
      Instant due = DeliveryPollSchedule.deadline(now, giveUpAfter);
      // REQUESTED일 때만 바뀐다. 이미 보냄·전달·실패·취소면 그대로 둔다
      notice.markSent(null, now, deliveryPollSchedule.first(now, due), due);
    }
    row.markDone();
  }
}
