package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.entity.Outbox;
import com.chilsuitjo.back.notification.repository.OutboxRepository;
import com.chilsuitjo.back.notification.rule.OutboxKind;
import com.chilsuitjo.back.notification.rule.OutboxStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 고아 사진 파일 확인 줄({@code outbox} ORPHAN_CHECK, 05 불변식 17, 04 5-1 "고아 파일 확인"). 사진을 {@code photos/}로
 * 복사하기 전에 파일마다 한 줄을 커밋하고, 카드를 저장하는 트랜잭션에서 지운다. 남은 줄만 확인 작업({@link OrphanCheckWorker}와 photo의 {@link
 * OrphanPhotoFiles} 구현, OPS-2, #554)이 {@link #lockDue}·{@link #claim}·{@link #markDone}으로 돌며, 지우기
 * 직전에 카드가 정말 없는지 다시 보고 파일을 지운다.
 *
 * <p>상태: 대기({@code PENDING}) → 카드가 있으면 바로 끝남({@code DONE}), 없으면 지우는 중({@code SENDING}, {@link
 * #claim})을 커밋하고 그 뒤 파일을 지운 다음 끝남. 지우는 중에는 카드 저장({@link #clear})도 같은 사진의 재등록({@link #schedule})도
 * 거절한다(#541 A 리뷰: 같은 업로드 표로 다시 시도하면 키가 같다). 끝남은 지우기가 끝난 뒤에만 생기므로 재등록이 대기로 되살려도 된다.
 *
 * <p>중복 방지 키는 {@code orphan-check:<photos/ 원본 키>}다. payload에는 지울 두 키만 둔다.
 */
@Service
public class OrphanCheckOutbox {

  private static final Logger log = LoggerFactory.getLogger(OrphanCheckOutbox.class);
  private static final String KEY_PREFIX = "orphan-check:";
  private static final JsonMapper JSON = new JsonMapper();

  private final OutboxRepository outbox;
  private final Duration staleAfter;

  OrphanCheckOutbox(
      OutboxRepository outbox,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter) {
    this.outbox = outbox;
    if (staleAfter == null || staleAfter.compareTo(Duration.ofMinutes(1)) < 0) {
      throw new IllegalArgumentException("app.outbox.recovery.stale-after는 1분 이상이어야 해요");
    }
    this.staleAfter = staleAfter;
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
   * 시각을 새로 정하고, 확인 작업이 그 줄을 잡고 있으면 끝날 때까지 기다린다. 그 줄이 지우는 중({@code SENDING})이면 같은 키로 복사한 파일을 지울 수 있어
   * {@code PHOTO_CHECK_FAILED}로 거절한다(새로 올리면 새 키). 순번은 {@code files}에서 그 파일의 자리다.
   *
   * @param checkAt 확인 작업이 돌 시각({@code orphan.check-after} 뒤)
   * @throws BusinessException {@code PHOTO_CHECK_FAILED}(사진 순번 포함). 이 트랜잭션의 줄은 모두 되돌아간다
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void schedule(List<PhotoFiles> files, Instant now, Instant checkAt) {
    for (int i = 0; i < files.size(); i++) {
      PhotoFiles file = files.get(i);
      Map<String, String> payload = new LinkedHashMap<>();
      payload.put("originalKey", file.originalKey());
      payload.put("thumbKey", file.thumbKey());
      int written =
          outbox.upsertOrphanCheck(
              Uuids.v7(),
              dedupeKey(file.originalKey()),
              JSON.writeValueAsString(payload),
              checkAt,
              now);
      if (written != 1) {
        log.warn("고아 파일 확인 줄이 지우는 중이라 같은 사진의 재등록을 거절");
        throw new BusinessException(ErrorCode.PHOTO_CHECK_FAILED, i);
      }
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
   * 확인할 시각이 지난 줄을 잠가 꺼낸 한 건. 그대로 {@link #claim}·{@link #markDone}에 넘긴다.
   *
   * @param checkId 확인 줄 ID
   * @param files 지울 수 있는 파일 한 쌍(카드가 정말 없을 때만)
   * @param checkAt 꺼낼 때의 확인 시각(지우는 중이면 가져간 시각). 그 뒤 같은 사진을 다시 등록하거나 다른 확인 작업이 다시 가져가면 바뀌므로, 가져감·끝냄은
   *     이 값이 그대로일 때만 적는다
   */
  public record DueCheck(UUID checkId, PhotoFiles files, Instant checkAt) {}

  /**
   * 아직 끝나지 않은(대기·지우는 중) 줄 가운데 {@code createdBefore} 전에 생긴 수. 계속 실패해도 줄을 끝내지 않으므로(개인정보 사진이 남으면 안 됨)
   * 이 수가 경고·사람 확인의 근거다({@link OrphanCheckBacklog}). 개인정보 없는 지표용이다.
   */
  @Transactional(readOnly = true)
  public long countOverdue(Instant createdBefore) {
    return outbox.countOpenOrphanChecksCreatedBefore(Objects.requireNonNull(createdBefore));
  }

  /** 지울 키를 몰라 실패로 둔 줄 수(손으로 확인). */
  @Transactional(readOnly = true)
  public long countFailed() {
    return outbox.countFailedOrphanChecks();
  }

  /**
   * 확인할 시각({@code next_attempt_at})이 지난 줄을 {@code limit}개까지 잠가 꺼낸다. {@link OrphanCheckWorker}가 한
   * 줄씩({@code limit} 1, 줄마다 시각을 새로 읽음) 부른다. 순서(#541 A 리뷰, #554 C 7298590886):
   *
   * <ol>
   *   <li>이 트랜잭션: 꺼낸 값으로 {@link #claim}해 지우는 중을 커밋한다
   *   <li>커밋 뒤 트랜잭션 밖에서 {@link OrphanPhotoFiles#sweep}이 카드를 다시 보고 두 파일을 지운다(카드가 있으면 지우지 않음, 다시 지워도
   *       같다)
   *   <li>새 트랜잭션에서 {@link #claim}이 준 값으로 {@link #markDone}
   * </ol>
   *
   * <p>지우기가 실패하거나 멈추거나 그 사이 앱이 멈추면 줄은 지우는 중 그대로 남고, 가져간 지 {@code app.outbox.recovery.stale-after}가
   * 지나면 이 메서드가 다시 꺼낸다(대기로 되돌리지 않음: 반쯤 지운 파일을 카드가 가리키지 않게). 지우는 중에는 카드 저장이 거절되므로 다시 꺼낸 줄에는 카드가 없다.
   * 같은 사진의 재등록은 지우는 중인 줄이 있으면 복사 전에 거절된다({@code PHOTO_CHECK_FAILED}, #370 Q8, #715). 다른 확인 작업이 잡은
   * 줄은 건너뛴다. 끝낸 줄({@code DONE})은 다시 꺼내지 않는다. payload가 망가졌거나 원본 키가 중복 방지 키와 어긋난 줄은 꺼내지 않고 {@code
   * FAILED}로 둔다(지울 키를 모르면 지우지 않음).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<DueCheck> lockDue(Instant now, int limit) {
    Objects.requireNonNull(now, "now");
    if (limit < 1) {
      throw new IllegalArgumentException("limit은 1 이상이어야 해요");
    }
    List<DueCheck> due = new ArrayList<>();
    for (Outbox row : outbox.lockDueOrphanChecks(now, now.minus(staleAfter), limit)) {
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
   * 카드가 없어 파일을 지우겠다고 적는다(지우는 중, {@code SENDING}). {@link #lockDue}와 같은 트랜잭션에서 꺼낸 값 그대로 부르고, 이 트랜잭션을
   * 커밋한 <b>뒤에</b> 파일을 지운다. 줄을 잠가 다시 읽어 대기이거나 오래된 지우는 중이고 시각·파일이 꺼낼 때와 같을 때만 바꾼다. 돌려준 값을 지운 뒤 {@link
   * #markDone}에 넘긴다. 그 사이 다시 등록됐거나 끝났거나 지워졌으면 비어 있고, 그러면 파일을 지우지 않는다.
   *
   * @param takenAt 가져간 시각. 이 시각부터 {@code app.outbox.recovery.stale-after}가 지나면 멈춘 것으로 보고 다시 꺼낸다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<DueCheck> claim(DueCheck check, Instant takenAt) {
    // DB는 마이크로초까지 둔다. 자르지 않으면 다시 읽은 값과 같지 않아 markDone이 늘 false다
    Instant at = Objects.requireNonNull(takenAt, "takenAt").truncatedTo(ChronoUnit.MICROS);
    Optional<Outbox> row = locked(check, OutboxStatus.PENDING, OutboxStatus.SENDING);
    row.ifPresent(o -> o.markSending(at));
    return row.map(o -> new DueCheck(o.getId(), check.files(), at));
  }

  /**
   * 확인을 끝냈다고 적는다. {@link #claim}이 준 값으로 새 트랜잭션에서 부른다: 파일을 다 지웠거나 카드가 있어 지우지 않았다({@link
   * OrphanPhotoFiles.Swept}). 줄을 잠가 다시 읽고 시각·파일이 그 값과 같을 때만 {@code DONE}으로 바꾼다. 그 사이 같은 사진이 다시
   * 등록됐거나 다른 확인 작업이 다시 가져갔으면(시각이 바뀜) 바꾸지 않고 false다. 줄이 지워졌거나(그 사이 카드를 저장) 이미 끝냈어도 false다. 같은 사진을 뒤에
   * 다시 등록하면 {@link #schedule}이 줄을 다시 대기로 돌린다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markDone(DueCheck check) {
    Optional<Outbox> row = locked(check, OutboxStatus.PENDING, OutboxStatus.SENDING);
    row.ifPresent(Outbox::markDone);
    return row.isPresent();
  }

  /** 꺼낸 값과 같은 줄(종류·상태·시각·파일)을 잠가 다시 읽는다. */
  private Optional<Outbox> locked(DueCheck check, OutboxStatus... statuses) {
    Objects.requireNonNull(check, "check");
    List<OutboxStatus> allowed = List.of(statuses);
    return outbox
        .lockById(check.checkId())
        .filter(o -> o.getKind() == OutboxKind.ORPHAN_CHECK)
        .filter(o -> allowed.contains(o.getStatus()))
        .filter(o -> o.getNextAttemptAt().equals(check.checkAt()))
        .filter(o -> files(o).filter(check.files()::equals).isPresent());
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
