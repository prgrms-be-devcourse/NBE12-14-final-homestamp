package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 문자 통지를 아웃박스에 넣는다(04 4-2 트랜잭셔널 아웃박스, NOTI-1).
 *
 * <p>행동과 "보낼 문자"가 같은 트랜잭션이어야 빠지는 통지가 없다. 그래서 부른 쪽 트랜잭션 안에서만 동작하고(밖에서 부르면 {@code
 * IllegalTransactionStateException}), 커밋되면 {@link OutboxWorker}가 꺼내 보낸다.
 *
 * <p>문자 모으기(03 1-4, 04 4-2, NOTI-1): 모으기 대상(응답 요청에 걸린 요청·재통지 문자, 링크 없음, 정산 끝내기 아님)은 {@code
 * notice.collect}(2분) 뒤를 보낼 시각으로 넣는다. 작업자가 첫 줄을 보낼 때 그 시각 + 2분 안에 때가 될 같은 받는 사람·같은 호실의 줄을 함께 묶는다(첫
 * 줄 기준, 연장 없음). 그 밖(초대·가입 전 상대의 링크 문자·정산 끝내기·알림)은 바로 보낼 줄로 넣는다. 받는 사람이 연결된 회원인지는 작업자가 보낼 때 본다.
 */
@Service
public class NoticeOutbox {

  /** 06 0-1 {@code notice.collect}. 설정이 없을 때와 생성자로 만든 테스트 부품이 쓴다. */
  public static final Duration DEFAULT_COLLECT = Duration.ofMinutes(2);

  private final NoticeRepository notices;
  private final OutboxRepository outbox;
  private final Clock clock;
  private final Duration collect;

  public NoticeOutbox(NoticeRepository notices, OutboxRepository outbox, Clock clock) {
    this(notices, outbox, clock, DEFAULT_COLLECT);
  }

  @Autowired
  public NoticeOutbox(
      NoticeRepository notices,
      OutboxRepository outbox,
      Clock clock,
      @Value("${notice.collect:2m}") Duration collect) {
    if (collect == null || collect.isNegative()) {
      throw new IllegalArgumentException("notice.collect는 0 이상이어야 해요");
    }
    this.notices = notices;
    this.outbox = outbox;
    this.clock = clock;
    this.collect = collect;
  }

  /** 통지와 문자 줄을 함께 저장하고 통지 ID를 돌려준다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID enqueueSms(SmsNoticeCommand command) {
    Instant now = clock.instant();
    Notice notice =
        notices.save(
            new Notice(
                command.roomRecordId(),
                command.responseRequestId(),
                command.linkId(),
                command.recipientPartyId(),
                command.kind(),
                NoticeChannel.SMS,
                now,
                now));
    outbox.save(Outbox.sms(notice.getId(), sendAt(notice, now), now));
    return notice.getId();
  }

  /** 최종 실패한 문자 통지를 다시 보내는 새 통지와 문자 줄을 함께 저장하고 새 통지 ID를 돌려준다(06 NOTI-6b). */
  @Transactional(propagation = Propagation.MANDATORY)
  public UUID enqueueResend(Notice failed) {
    Instant now = clock.instant();
    Notice notice = notices.save(Notice.resendOf(failed, now));
    outbox.save(Outbox.sms(notice.getId(), sendAt(notice, now), now));
    return notice.getId();
  }

  /**
   * 모으기 대상이면 {@code notice.collect} 뒤, 아니면 지금. 대상 판정은 작업자가 묶을 때와 같은 질의다(같은 트랜잭션이라 방금 만든 요청도 보인다).
   */
  private Instant sendAt(Notice notice, Instant now) {
    if (collect.isZero() || notice.getResponseRequestId() == null) {
      return now;
    }
    return outbox.isCollectable(notice.getId()) ? now.plus(collect) : now;
  }
}
