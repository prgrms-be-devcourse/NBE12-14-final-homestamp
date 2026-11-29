package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.OutboxKind;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 고아 사진 파일 확인 줄({@code outbox} ORPHAN_CHECK, 05 불변식 17, 04 5-1 "고아 파일 확인"). 사진을 {@code photos/}로
 * 복사하기 전에 파일마다 한 줄을 커밋하고, 카드를 저장하는 트랜잭션에서 지운다. 남은 줄만 확인 작업(OPS-2, photo의 {@code
 * PhotoOrphans.sweep}과 {@code global/scheduler}, #370 Q8)이 {@link #lockDue}·{@link #markDone}으로 돌며,
 * 줄을 잠근 채 카드가 정말 없는지 다시 보고 파일을 지운다.
 *
 * <p>중복 방지 키는 {@code orphan-check:<photos/ 원본 키>}다. payload에는 지울 두 키만 둔다.
 */
@Service
public class OrphanCheckOutbox {

  private static final Logger log = LoggerFactory.getLogger(OrphanCheckOutbox.class);
  private static final String KEY_PREFIX = "orphan-check:";
  private static final JsonMapper JSON = new JsonMapper();

  private final OutboxRepository outbox;

  OrphanCheckOutbox(OutboxRepository outbox) {
    this.outbox = outbox;
  }

  /**
   * 정식 사진 파일 한 쌍.
   *
   * @param originalKey {@code photos/…/original.jpg}
   * @param thumbKey {@code photos/…/thumb.jpg}
   */
  public record PhotoFiles(String originalKey, String thumbKey) {}

  /**
   * 확인 줄을 <b>새 트랜잭션에서 커밋</b>한다. 부르는 쪽이 복사 뒤에 멈추거나 롤백돼도 줄은 남아야 하기 때문이다. 같은 키의 줄이 남아 있으면(앞선 시도가 멈춤)
   * 시각을 새로 정하고, 확인 작업이 그 줄을 잡고 있으면 끝날 때까지 기다린다.
   *
   * @param checkAt 확인 작업이 돌 시각({@code orphan.check-after} 뒤)
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void schedule(List<PhotoFiles> files, Instant now, Instant checkAt) {
    for (PhotoFiles file : files) {
      Map<String, String> payload = new LinkedHashMap<>();
      payload.put("originalKey", file.originalKey());
      payload.put("thumbKey", file.thumbKey());
      outbox.upsertOrphanCheck(
          Uuids.v7(),
          dedupeKey(file.originalKey()),
          JSON.writeValueAsString(payload),
          checkAt,
          now);
    }
  }

  /**
   * 카드를 저장하는 트랜잭션에서 확인 줄을 지운다. 확인 작업이 잡고 있으면 끝날 때까지 기다린다.
   *
   * <p>키마다 대기({@code PENDING}) 줄이 있어야 한다. 복사 전에 늘 줄을 커밋하므로({@link #schedule}) 정상 흐름에서는 있다. 줄이 없거나
   * 이미 끝났으면({@code DONE}: 카드 저장이 확인 시각보다 늦어 확인 작업이 카드가 없다고 보고 파일을 지웠을 수 있음) {@code
   * PHOTO_CHECK_FAILED}로 거절해 카드 저장 전체를 되돌린다. 지운 파일을 가리키는 카드를 남기지 않기 위해서다(#541 A 리뷰 6103942863). 순번은
   * {@code originalKeys}에서 그 키의 자리다.
   *
   * @throws BusinessException {@code PHOTO_CHECK_FAILED}(사진 순번 포함)
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void clear(List<String> originalKeys) {
    if (originalKeys.isEmpty()) {
      return;
    }
    List<String> keys = originalKeys.stream().map(OrphanCheckOutbox::dedupeKey).toList();
    Map<String, String> states = new HashMap<>();
    for (OutboxRepository.OrphanCheckState state : outbox.lockOrphanChecks(keys)) {
      states.put(state.getDedupeKey(), state.getStatus());
    }
    for (int i = 0; i < keys.size(); i++) {
      if (!OutboxStatus.PENDING.name().equals(states.get(keys.get(i)))) {
        log.warn("고아 파일 확인 줄이 대기가 아니어서 카드 저장을 거절: 상태={}", states.get(keys.get(i)));
        throw new BusinessException(ErrorCode.PHOTO_CHECK_FAILED, i);
      }
    }
    outbox.deleteByKindAndDedupeKeys(OutboxKind.ORPHAN_CHECK, keys);
  }

  /**
   * 확인할 시각이 지난 줄을 잠가 꺼낸 한 건. 그대로 {@link #markDone}에 넘긴다.
   *
   * @param checkId 확인 줄 ID
   * @param files 지울 수 있는 파일 한 쌍(카드가 정말 없을 때만)
   * @param checkAt 꺼낼 때의 확인 시각. 그 뒤 같은 사진을 다시 등록하면 바뀌므로, 끝냄은 이 값이 그대로일 때만 적는다
   */
  public record DueCheck(UUID checkId, PhotoFiles files, Instant checkAt) {}

  /**
   * 확인할 시각({@code next_attempt_at})이 지난 줄을 {@code limit}개까지 잠가 꺼낸다(#370 Q8, C 7257288679: photo의
   * {@code PhotoOrphans.sweep}이 부른다). 부르는 트랜잭션이 끝날 때까지 잠금이 이어지므로, 그 안에서 카드가 정말 없는지 보고 {@link
   * #markDone}을 부른다. <b>파일은 그 커밋 뒤에 지운다</b>: 커밋 전에 지웠다가 커밋이 실패하면 줄이 대기로 돌아가, 기다리던 카드 저장의 {@link
   * #clear}가 지운 파일을 가리키는 카드를 남긴다. 커밋 뒤 지우기가 실패하면 {@link #schedule}로 줄을 다시 대기로 돌려 다음에 다시 본다(남은 파일은
   * 되살릴 수 없는 손실이 아니다). 같은 사진의 재등록은 그동안 기다린다(04 5-1). 다른 확인 작업이 잡은 줄은 건너뛴다. 끝낸 줄({@code DONE})은 다시
   * 꺼내지 않는다. payload가 망가졌거나 원본 키가 중복 방지 키와 어긋난 줄은 꺼내지 않고 {@code FAILED}로 둔다(지울 키를 모르면 지우지 않음).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<DueCheck> lockDue(Instant now, int limit) {
    Objects.requireNonNull(now, "now");
    if (limit < 1) {
      throw new IllegalArgumentException("limit은 1 이상이어야 해요");
    }
    List<DueCheck> due = new ArrayList<>();
    for (Outbox row : outbox.lockDueOrphanChecks(now, limit)) {
      Optional<PhotoFiles> files = files(row);
      if (files.isEmpty()) {
        // 지울 키를 모르면 지우지 않는다. FAILED로 돌려 다시 꺼내지 않게 한다(남겨 두면 매번 LIMIT을 먹어 정상 줄이 밀림). 같은 사진을 다시 등록하면
        // schedule이 대기로 되돌린다
        row.markFailed();
        log.error("고아 파일 확인 줄의 payload가 올바르지 않아 실패로 둠: outbox={}", row.getId());
        continue;
      }
      due.add(new DueCheck(row.getId(), files.get(), row.getNextAttemptAt()));
    }
    return due;
  }

  /**
   * 확인을 끝냈다고 적는다(파일을 지웠거나, 카드가 있어 지우지 않았거나). {@link #lockDue}와 같은 트랜잭션에서 꺼낸 값 그대로 부른다. 줄을 잠가 다시 읽고,
   * 아직 대기({@code PENDING})이며 확인 시각·파일이 꺼낼 때와 같을 때만 {@code DONE}으로 바꾼다. 다른 트랜잭션에서 불려 그 사이 같은 사진이 다시
   * 등록됐으면(시각이 바뀜) 바꾸지 않고 false다. 줄이 지워졌거나(그 사이 카드를 저장) 이미 끝냈어도 false다. 같은 사진을 뒤에 다시 등록하면 {@link
   * #schedule}이 줄을 다시 대기로 돌린다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markDone(DueCheck check) {
    Objects.requireNonNull(check, "check");
    Optional<Outbox> row =
        outbox
            .lockById(check.checkId())
            .filter(o -> o.getKind() == OutboxKind.ORPHAN_CHECK)
            .filter(o -> o.getStatus() == OutboxStatus.PENDING)
            .filter(o -> o.getNextAttemptAt().equals(check.checkAt()))
            .filter(o -> files(o).filter(check.files()::equals).isPresent());
    row.ifPresent(Outbox::markDone);
    return row.isPresent();
  }

  private static Optional<PhotoFiles> files(Outbox row) {
    try {
      JsonNode object = JSON.readTree(row.getPayload());
      JsonNode original = object == null ? null : object.get("originalKey");
      JsonNode thumb = object == null ? null : object.get("thumbKey");
      if (original == null || thumb == null || !original.isString() || !thumb.isString()) {
        return Optional.empty();
      }
      String originalKey = original.asString();
      if (!row.getDedupeKey().equals(dedupeKey(originalKey))) {
        return Optional.empty(); // 키가 어긋나면 다른 파일을 지울 수 있다
      }
      return Optional.of(new PhotoFiles(originalKey, thumb.asString()));
    } catch (JacksonException e) {
      return Optional.empty();
    }
  }

  private static String dedupeKey(String originalKey) {
    return KEY_PREFIX + originalKey;
  }
}
