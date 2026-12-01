package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.OutboxKind;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 지운 사진 파일을 S3에서 지울 줄({@code outbox} S3_DELETE, 06 PHO-5b, 05 2-9). 사진 지우기({@code ERASE_PHOTO})의
 * {@code StateStore.save} 안에서 {@link #schedule}을 부르고, 행동과 함께 커밋되거나 함께 롤백된다. 줄을 꺼내 실제로 지우는 것은 {@link
 * S3DeleteWorker}다.
 *
 * <p>고아 확인 줄({@link OrphanCheckOutbox})과 달리 새 트랜잭션을 열지 않는다. 지우기가 롤백되면(가린 사본 검사 실패 등, PHO-5d) 파일도
 * 남아야 하기 때문이다.
 *
 * <p>상태: 대기({@code PENDING}) → 지우는 중({@code SENDING}, {@link #claim}을 커밋한 뒤 파일을 지움) → 끝남({@code
 * DONE}, 두 키를 다 지운 뒤에만). 지우기가 실패하면 대기로 되돌려 다시 시도한다({@link #retryLater}). 개인정보 파일이라 실패를 끝남이나 포기로 바꾸지
 * 않는다. 지우는 중에 앱이 멈추면 가져간 지 {@code app.outbox.recovery.stale-after}가 지난 뒤 {@link #lockDue}가 다시
 * 꺼낸다(S3 삭제는 없는 키도 성공이라 다시 지워도 같다). 지울 키를 알 수 없는 줄만 {@code FAILED}로 두고 지표({@code
 * homestamp.photo.erase.failed})로 남긴다.
 *
 * <p>같은 키가 다른 파일을 가리킬 일은 없다: 키는 업로드 표마다 새로 생기고 {@code photo.original_key}가 UNIQUE이며, 지운 사진의 카드는
 * 남는다. 사진 버킷은 버전 관리를 끄므로(04 8장, {@code infra/terraform/s3.tf}) 지우면 이전 버전도 남지 않는다.
 */
@Service
public class S3DeleteOutbox {

  private static final Logger log = LoggerFactory.getLogger(S3DeleteOutbox.class);
  private static final String KEY_PREFIX = "s3-delete:";
  private static final String PHOTOS = "photos/";
  private static final JsonMapper JSON = new JsonMapper();

  private final OutboxRepository outbox;
  private final Duration staleAfter;

  S3DeleteOutbox(
      OutboxRepository outbox,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter) {
    this.outbox = outbox;
    if (staleAfter == null || staleAfter.compareTo(Duration.ofMinutes(1)) < 0) {
      throw new IllegalArgumentException("app.outbox.recovery.stale-after는 1분 이상이어야 해요");
    }
    this.staleAfter = staleAfter;
  }

  /**
   * @param originalKey {@code photos/…/original.jpg}
   * @param thumbKey {@code photos/…/thumb.jpg}
   * @param now 행동 시각. 작업자가 바로 꺼낼 수 있게 다음 시도 시각도 이 값이다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void schedule(String originalKey, String thumbKey, Instant now) {
    outbox.save(Outbox.s3Delete(originalKey, thumbKey, now));
  }

  /**
   * 꺼낸 한 건.
   *
   * @param deleteId 줄 ID
   * @param originalKey 지울 원본 키
   * @param thumbKey 지울 썸네일 키
   * @param at 꺼낼 때의 다음 시도 시각(가져간 뒤에는 가져간 시각). 가져감·끝냄·다시 시도는 이 값이 그대로일 때만 적는다
   * @param attempts 가져간 횟수(가져간 뒤에는 이번 시도 포함)
   */
  public record DueDelete(
      UUID deleteId, String originalKey, String thumbKey, Instant at, int attempts) {}

  /**
   * 시각이 된 대기 줄과 오래된 지우는 중 줄을 {@code limit}개까지 잠가 꺼낸다({@code SKIP LOCKED}라 작업자 둘이 같은 줄을 꺼내지 않음). 같은
   * 트랜잭션에서 {@link #claim}을 부르고 커밋한 뒤 파일을 지운다. 지울 키를 알 수 없는 줄은 꺼내지 않고 {@code FAILED}로 둔다(모르는 키를 지우지
   * 않고, 남겨 두면 매번 {@code limit}을 먹음). 그 줄 하나 때문에 이번 판이 끝나지 않게 {@code limit}개를 채우거나 꺼낼 줄이 없을 때까지 다음
   * 줄을 더 잠근다(실패로 둔 줄은 상태가 바뀌어 다시 잡히지 않음).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<DueDelete> lockDue(Instant now, int limit) {
    Objects.requireNonNull(now, "now");
    if (limit < 1) {
      throw new IllegalArgumentException("limit은 1 이상이어야 해요");
    }
    List<DueDelete> due = new ArrayList<>();
    // 같은 트랜잭션에서 다시 잠그면 이미 잡은 줄도 다시 나온다(SKIP LOCKED는 남의 잠금만 건너뜀). 담은 줄은 건너뛰고 그만큼 더 꺼낸다
    Set<UUID> taken = new HashSet<>();
    boolean progressed = true;
    while (due.size() < limit && progressed) {
      progressed = false;
      List<Outbox> rows = outbox.lockDueS3Deletes(now, now.minus(staleAfter), limit + taken.size());
      for (Outbox row : rows) {
        if (due.size() >= limit) {
          break;
        }
        if (!taken.add(row.getId())) {
          continue;
        }
        progressed = true;
        Optional<DueDelete> keys = keys(row);
        if (keys.isEmpty()) {
          row.markFailed();
          // 다음 잠금 쿼리 전에 실패를 적어 같은 줄을 다시 잡지 않게 한다
          outbox.flush();
          log.error("사진 파일 삭제 줄의 지울 키를 알 수 없어 실패로 둠(손으로 확인): outbox={}", row.getId());
          continue;
        }
        due.add(keys.get());
      }
    }
    return due;
  }

  /**
   * 지우는 중으로 적는다. {@link #lockDue}와 같은 트랜잭션에서 꺼낸 값 그대로 부르고, 커밋한 <b>뒤에</b> 파일을 지운다. 그 사이 줄이 바뀌었으면 비어
   * 있고, 그러면 지우지 않는다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<DueDelete> claim(DueDelete due, Instant takenAt) {
    // DB는 마이크로초까지 둔다. 자르지 않으면 다시 읽은 값과 같지 않아 끝냄이 늘 거짓이다
    Instant at = Objects.requireNonNull(takenAt, "takenAt").truncatedTo(ChronoUnit.MICROS);
    Optional<Outbox> row = locked(due, OutboxStatus.PENDING, OutboxStatus.SENDING);
    row.ifPresent(o -> o.markSending(at));
    return row.map(
        o -> new DueDelete(o.getId(), due.originalKey(), due.thumbKey(), at, o.getAttempts()));
  }

  /** 두 키를 다 지웠다. {@link #claim}이 준 값으로 새 트랜잭션에서 부른다. 다른 작업자가 다시 가져갔거나 줄이 바뀌었으면 거짓이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markDone(DueDelete claimed) {
    Optional<Outbox> row = locked(claimed, OutboxStatus.SENDING);
    row.ifPresent(Outbox::markDone);
    return row.isPresent();
  }

  /**
   * 지우기가 실패했다(한 키만 지웠을 수도 있다). 대기로 되돌려 {@code nextAttemptAt}에 다시 꺼내게 한다. 시도 횟수는 그대로 남아 다음 간격에 쓰인다.
   * 줄이 바뀌었으면 거짓이다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean retryLater(DueDelete claimed, Instant nextAttemptAt) {
    Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
    Optional<Outbox> row = locked(claimed, OutboxStatus.SENDING);
    row.ifPresent(o -> o.retryAt(nextAttemptAt.truncatedTo(ChronoUnit.MICROS)));
    return row.isPresent();
  }

  /** 아직 끝나지 않은(대기·지우는 중) 줄 가운데 {@code createdBefore} 전에 생긴 수. 개인정보 없는 지표용이다. */
  @Transactional(readOnly = true)
  public long countOverdue(Instant createdBefore) {
    return outbox.countOpenS3DeletesCreatedBefore(Objects.requireNonNull(createdBefore));
  }

  /** 지울 키를 몰라 실패로 둔 줄 수. */
  @Transactional(readOnly = true)
  public long countFailed() {
    return outbox.countFailedS3Deletes();
  }

  private Optional<Outbox> locked(DueDelete due, OutboxStatus... statuses) {
    Objects.requireNonNull(due, "due");
    List<OutboxStatus> allowed = List.of(statuses);
    return outbox
        .lockById(due.deleteId())
        .filter(o -> o.getKind() == OutboxKind.S3_DELETE)
        .filter(o -> allowed.contains(o.getStatus()))
        .filter(o -> o.getNextAttemptAt().equals(due.at()))
        .filter(o ->
            keys(o)
                .filter(k -> k.originalKey().equals(due.originalKey()))
                .filter(k -> k.thumbKey().equals(due.thumbKey()))
                .isPresent());
  }

  /** payload의 두 키. 원본 키가 중복 방지 키와 맞고, 둘 다 {@code photos/} 아래의 서로 다른 파일일 때만 있다. */
  private static Optional<DueDelete> keys(Outbox row) {
    try {
      JsonNode object = JSON.readTree(row.getPayload());
      JsonNode original = object == null ? null : object.get("originalKey");
      JsonNode thumb = object == null ? null : object.get("thumbKey");
      if (original == null || thumb == null || !original.isString() || !thumb.isString()) {
        return Optional.empty();
      }
      String originalKey = original.asString();
      String thumbKey = thumb.asString();
      if (!(KEY_PREFIX + originalKey).equals(row.getDedupeKey())
          || !photoFile(originalKey)
          || !photoFile(thumbKey)
          || originalKey.equals(thumbKey)) {
        return Optional.empty();
      }
      return Optional.of(
          new DueDelete(
              row.getId(), originalKey, thumbKey, row.getNextAttemptAt(), row.getAttempts()));
    } catch (JacksonException e) {
      return Optional.empty();
    }
  }

  private static boolean photoFile(String key) {
    return key.startsWith(PHOTOS) && key.length() > PHOTOS.length() && !key.endsWith("/");
  }
}
