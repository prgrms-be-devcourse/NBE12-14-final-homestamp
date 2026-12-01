package com.chilsuitjo.back.link.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.link.entity.Link;
import com.chilsuitjo.back.link.repository.LinkRepository;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.notification.service.InvitePhoneOptOuts;
import com.chilsuitjo.back.notification.service.OptOutSeatJobs;
import com.chilsuitjo.back.notification.service.OptOutSeatJobs.Job;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 수신 거부한 번호로 초대된 다른 호실 자리를 비우는 작업자(#754, 아웃박스 {@code OPT_OUT_SEAT}). 링크 그만 받기가 커밋한 줄을 하나씩 꺼내 <b>줄
 * 하나 = 트랜잭션 하나 = 호실 하나</b>로 처리한다(09: 여러 호실을 한 번에 잠그지 않음).
 *
 * <ol>
 *   <li>때가 된 줄을 잠근다({@code SKIP LOCKED}). 모양이 틀린 줄은 실패로 둔다
 *   <li>그 호실을 잠근다. 호실이 없으면(파기 등) 할 일이 없어 끝낸다
 *   <li>링크의 {@code phone_hmac}을 다시 읽고, 그 번호가 아직 수신 거부 목록에 있는지 본다. 링크가 없거나 거부가 풀렸으면(번호 주인 가입·인증) 비우지
 *       않고 끝낸다. 풀린 뒤 같은 번호로 다시 초대된 자리를 옛 줄이 비우지 않게 한다. 거부가 남아 있는 동안은 같은 번호로 새 초대를 만들 수 없다({@code
 *       PHONE_OPTED_OUT})
 *   <li>room 포트로 자리를 다시 확인하고 비운다. 그사이 번호를 고쳤거나 연결됐거나 이미 비웠으면 {@code UNCHANGED}
 *   <li>{@code CLEARED}면 같은 트랜잭션에서 그 호실의 초대한 쪽 회원에게 {@code COUNTERPART_OPTED_OUT}을 남긴다. {@code
 *       CLEARED_QUIET}·{@code UNCHANGED}는 남기지 않는다
 *   <li>줄을 끝낸다
 * </ol>
 *
 * <p>한계: 수신 거부 확인은 번호 잠금 없이 읽는다. 번호 주인 인증이 거부를 푸는 트랜잭션과 겹치면 풀리기 직전에 읽고 비울 수 있다(풀린 뒤라면 그 호실이 다시 초대하면
 * 됨). 같은 링크로 다시 그만 받으면 {@code LinkStopStateStore}가 이미 남긴 {@code OPT_OUT}을 보고 아무것도 하지 않으므로 같은 키의 줄을
 * 다시 만들 일이 없다(다시 그만 받으려면 새로 받은 링크로 누른다).
 *
 * <p>비우기·알림·줄 끝내기는 한 트랜잭션이라 함께 커밋되거나 함께 되돌아간다. 실패하면 그 줄만 새 트랜잭션에서 다음 시도로 미루고(포기하지 않음) 다른 호실 결과는
 * 그대로다. 같은 자리를 다시 처리해도 번호가 이미 비어 {@code UNCHANGED}라 알림은 한 번이다. 알림 문구는 그 호실 링크로 그만 받은 경우와 같아 어느 호실에서
 * 그만 받았는지 드러나지 않는다. 번호·HMAC은 로그에 남기지 않는다.
 */
@Component
public class OptOutSeatWorker {

  private static final Logger log = LoggerFactory.getLogger(OptOutSeatWorker.class);

  private final OptOutSeatJobs jobs;
  private final RoomGateReader rooms;
  private final LinkRepository links;
  private final SmsOptOuts optOuts;
  private final InvitePhoneOptOuts invitePhones;
  private final CounterpartReader counterparts;
  private final InAppNotifier notifier;
  private final TransactionTemplate transaction;
  private final Clock clock;
  private final int batchSize;
  private final Duration retry;
  private final Duration retryMax;

  public OptOutSeatWorker(
      OptOutSeatJobs jobs,
      RoomGateReader rooms,
      LinkRepository links,
      SmsOptOuts optOuts,
      InvitePhoneOptOuts invitePhones,
      CounterpartReader counterparts,
      InAppNotifier notifier,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.opt-out-seat.worker.batch-size:50}") int batchSize,
      @Value("${app.opt-out-seat.worker.retry:1m}") Duration retry,
      @Value("${app.opt-out-seat.worker.retry-max:1h}") Duration retryMax) {
    this.jobs = jobs;
    this.rooms = rooms;
    this.links = links;
    this.optOuts = optOuts;
    this.invitePhones = invitePhones;
    this.counterparts = counterparts;
    this.notifier = notifier;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.batchSize = batchSize;
    this.retry = retry;
    this.retryMax = retryMax;
  }

  /** 한 판의 결과. */
  public record Result(int cleared, int skipped, int retried) {}

  /** 때가 된 줄을 {@code batch-size}개까지 처리한다. 실패한 줄은 미루고 다음 줄로 간다. */
  public Result runOnce() {
    int cleared = 0;
    int skipped = 0;
    int retried = 0;
    for (int i = 0; i < batchSize; i++) {
      AtomicReference<Job> taken = new AtomicReference<>();
      Optional<Outcome> outcome;
      try {
        outcome = Optional.ofNullable(transaction.execute(status -> handleNext(taken)));
      } catch (RuntimeException e) {
        Job job = taken.get();
        if (job == null) {
          log.error("다른 호실 자리 비우기 줄을 꺼내지 못했어요: {}", e.getClass().getSimpleName());
          break;
        }
        log.warn(
            "다른 호실 자리 비우기를 미뤄요 outbox={} attempts={}: {}",
            job.id(),
            job.attempts() + 1,
            e.getClass().getSimpleName());
        try {
          jobs.retryLater(job.id(), clock.instant().plus(delay(job.attempts())));
        } catch (RuntimeException retryFailure) {
          // 줄은 대기 그대로라 다음 판에 다시 꺼낸다. 같은 줄을 이 판에 다시 잡지 않게 멈춘다
          log.error(
              "다른 호실 자리 비우기를 미루지 못했어요 outbox={}: {}",
              job.id(),
              retryFailure.getClass().getSimpleName());
          break;
        }
        retried++;
        continue;
      }
      if (outcome.isEmpty()) {
        break;
      }
      if (outcome.get() == Outcome.CLEARED) {
        cleared++;
      } else {
        skipped++;
      }
    }
    return new Result(cleared, skipped, retried);
  }

  enum Outcome {
    CLEARED,
    SKIPPED
  }

  /** 한 트랜잭션: 줄 하나·호실 하나. 꺼낼 줄이 없으면 {@code null}. */
  private Outcome handleNext(AtomicReference<Job> taken) {
    Optional<Job> next = jobs.lockNextDue(clock.instant());
    if (next.isEmpty()) {
      return null;
    }
    Job job = next.get();
    taken.set(job);
    if (!job.valid()) {
      log.error("다른 호실 자리 비우기 줄의 모양이 틀려 실패로 둬요 outbox={}", job.id());
      jobs.markFailed(job.id());
      return Outcome.SKIPPED;
    }
    try {
      rooms.lockAndRead(job.roomRecordId(), Actor.server());
    } catch (BusinessException e) {
      if (e.errorCode() != ErrorCode.NOT_FOUND) {
        throw e;
      }
      jobs.markDone(job.id());
      return Outcome.SKIPPED;
    }
    Optional<String> phoneHmac = links.findById(job.linkId()).map(Link::getPhoneHmac);
    if (phoneHmac.isEmpty()) {
      // 링크가 먼저 지워졌으면(링크 호실 탈퇴 파기 등) 번호를 알 수 없어 #754 Q3 (a)와 같은 결과다. 운영에서 셀 수 있게 warn
      log.warn("링크가 없거나 번호 HMAC이 없어 다른 호실 자리를 비우지 않아요 outbox={}", job.id());
      jobs.markDone(job.id());
      return Outcome.SKIPPED;
    }
    if (!optOuts.isOptedOutHmac(phoneHmac.get())) {
      jobs.markDone(job.id());
      return Outcome.SKIPPED;
    }
    InvitePhoneClearResult result =
        invitePhones.clearInvitePhoneForOptOut(job.roomRecordId(), job.partyId(), phoneHmac.get());
    if (result == InvitePhoneClearResult.CLEARED) {
      inviter(job.roomRecordId(), job.partyId())
          .ifPresent(member ->
              notifier.notify(
                  InfoCommand.room(member, job.roomRecordId(), InAppTopic.COUNTERPART_OPTED_OUT)));
    }
    jobs.markDone(job.id());
    return result == InvitePhoneClearResult.CLEARED ? Outcome.CLEARED : Outcome.SKIPPED;
  }

  /**
   * 그 자리를 초대한 쪽(반대쪽 자리) 회원. 링크 자리의 알림이 링크 발급자에게 가는 것과 같은 사람이다(MVP에는 자리 교체가 없어 반대쪽 자리 회원이 곧 초대한 회원,
   * 03 B). 반대쪽 탈퇴는 room 포트가 {@code CLEARED_QUIET}으로 이미 걸렀다.
   */
  private Optional<UUID> inviter(UUID roomRecordId, UUID partyId) {
    RoomParties parties = counterparts.read(roomRecordId, PartySide.TENANT);
    if (partyId.equals(parties.mine().partyId())) {
      return Optional.ofNullable(parties.counterpart().memberId());
    }
    if (partyId.equals(parties.counterpart().partyId())) {
      return Optional.ofNullable(parties.mine().memberId());
    }
    return Optional.empty();
  }

  /** 다시 시도 간격: 처음 {@code retry}, 그 뒤 두 배씩 {@code retry-max}까지. */
  Duration delay(int attempts) {
    Duration next = retry;
    for (int i = 0; i < attempts && next.compareTo(retryMax) < 0; i++) {
      next = next.multipliedBy(2);
    }
    return next.compareTo(retryMax) > 0 ? retryMax : next;
  }
}
