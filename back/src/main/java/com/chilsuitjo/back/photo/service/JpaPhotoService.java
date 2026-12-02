package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionPhotos;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox;
import com.chilsuitjo.back.photo.dto.ErasedPhoto;
import com.chilsuitjo.back.photo.dto.LinkPhoto;
import com.chilsuitjo.back.photo.dto.PhotoAttachCommand;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.dto.PhotoQuota;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.entity.Photo;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.repository.PhotoCountRepository;
import com.chilsuitjo.back.photo.repository.PhotoObjectStore;
import com.chilsuitjo.back.photo.repository.PhotoObjectStore.ObjectChangedException;
import com.chilsuitjo.back.photo.repository.PhotoObjectStore.ObjectHead;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import com.chilsuitjo.back.photo.repository.PhotoTargetRepository;
import com.chilsuitjo.back.photo.repository.PhotoUrlSigner;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository;
import com.chilsuitjo.back.photo.rule.PhotoContentRules;
import com.chilsuitjo.back.photo.rule.PhotoPresentation;
import com.chilsuitjo.back.photo.rule.PhotoSight;
import com.chilsuitjo.back.photo.rule.PhotoUploadFileRules;
import com.chilsuitjo.back.photo.rule.PhotoUrlRules;
import com.chilsuitjo.back.photo.rule.PhotoUrlRules.UrlPlan;
import com.chilsuitjo.back.photo.rule.PhotoVisibilityTransitions;
import com.chilsuitjo.back.room.dto.RoomAccess;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 사진 창구의 실제 구현(#112). {@code attach}는 04 5-1 "제출 처리" 순서를 따른다.
 *
 * <pre>
 * [트랜잭션 전, 잠금 없음] prepare: 표 검사 → 파일 검사(동시) → 확인 줄 커밋 → 조건부 복사(동시) → 결과를 이 요청에 적어 둠
 * [pipeline 트랜잭션 안] attach: 한도 → 적어 둔 거절이면 던짐 · 이미 붙은 표 다시 확인 → 저장(카드 + 확인 줄 삭제) → 커밋 뒤 pending/ 삭제
 * </pre>
 *
 * <p>S3 검사·복사는 부르는 쪽 서비스가 pipeline의 트랜잭션 전 준비로 넘긴 {@link #prepare}에서 한다(#275). 그래서 S3를 부르는 동안 호실
 * 잠금과 DB 연결을 쥐지 않고, 확인 줄도 바깥 트랜잭션 없이 연결 하나로 커밋한다. 검사를 모두 끝낸 뒤 복사하며, 두 단계 각각에서 사진마다 가상 스레드를 쓴다.
 *
 * <p>준비가 없으면(부르는 쪽이 빠뜨림, 요청 밖 호출) {@code attach}가 트랜잭션 안에서 예전처럼 준비한다. 결과는 같지만 잠금을 쥔 채 S3를 부르므로, 지표
 * {@value #PREPARED_IN_TRANSACTION}으로 드러나게 했다.
 *
 * <p>{@code photo.service=jpa}일 때만 뜬다(prod 설정은 #681).
 */
@Service
@ConditionalOnProperty(name = "photo.service", havingValue = "jpa")
public class JpaPhotoService implements PhotoService {

  private static final Logger log = LoggerFactory.getLogger(JpaPhotoService.class);
  private static final String PENDING = "pending/";
  private static final String PHOTOS = "photos/";
  private static final String JPEG = "image/jpeg";

  /**
   * 같은 대상 안의 표시 순서. {@code FakePhotoService}와 같다. 같은 {@code sortOrder}끼리는 ID로 정하는데, Postgres의 uuid
   * 비교(바이트 순)와 Java {@code UUID.compareTo}(부호 있는 long)가 달라서 SQL이 아니라 여기서 정렬한다.
   */
  private static final Comparator<Photo> PHOTO_ORDER =
      Comparator.comparingInt(Photo::getSortOrder).thenComparing(Photo::getId);

  private final PhotoUploadTicketSigner tickets;
  private final PhotoObjectStore files;
  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final PhotoCountRepository counts;
  private final PhotoTargetRepository targetPhotos;
  private final PhotoUrlSigner urlSigner;
  private final OrphanCheckOutbox orphanChecks;
  private final ActionReader actions;
  private final RoomGateReader gates;
  private final PhotoVisibilityTransitions visibilityRules;
  private final Clock clock;
  private final Duration checkAfter;
  private final Duration linkUrlTtl;
  private final PreparedPhotoFiles prepared;
  private final Counter preparedInTransaction;
  private final Map<String, Counter> rejections;

  /**
   * 사진 검사에서 거절한 파일 수(04 11장 "장애 알림" ② 사진 거절 급증, 06 PHO-1a). 태그 {@code reason} 하나, 키·ID 없음: {@code
   * file}(없음·크기·형식·체크섬이 표와 다름), {@code content}(JPEG가 아니거나 위치 정보가 있음. 브라우저 다시 그리기가 고장 난 신호), {@code
   * changed}(검사·복사 사이에 파일이 바뀜). 사진 한 장의 원본·썸네일 가운데 먼저 걸린 하나만 센다.
   */
  static final String CHECK_REJECTED = "homestamp.photo.check.rejected";

  /**
   * {@link #CHECK_REJECTED}의 {@code reason} 값 전부. 켜질 때 0으로 만들어 첫 거절도 {@code increase}에 잡히게 한다(#808
   * 리뷰).
   */
  static final List<String> REJECT_REASONS = List.of("file", "content", "changed");

  /** 트랜잭션 전 준비 없이 잠금을 쥔 채 S3를 부른 붙이기 수(#275). 0이 아니면 준비를 빠뜨린 부르는 쪽이 있다. */
  static final String PREPARED_IN_TRANSACTION = "homestamp.photo.attach.prepared.in.transaction";

  JpaPhotoService(
      PhotoUploadTicketSigner tickets,
      PhotoObjectStore files,
      PhotoRepository photos,
      PhotoVisibilityRepository visibilities,
      PhotoCountRepository counts,
      PhotoTargetRepository targetPhotos,
      PhotoUrlSigner urlSigner,
      OrphanCheckOutbox orphanChecks,
      ActionReader actions,
      RoomGateReader gates,
      PhotoVisibilityTransitions visibilityRules,
      Clock clock,
      @Value("${orphan.check-after}") Duration checkAfter,
      @Value("${photo.url.short}") Duration linkUrlTtl,
      PreparedPhotoFiles prepared,
      MeterRegistry meters) {
    this.tickets = tickets;
    this.files = files;
    this.photos = photos;
    this.visibilities = visibilities;
    this.counts = counts;
    this.targetPhotos = targetPhotos;
    this.urlSigner = urlSigner;
    this.orphanChecks = orphanChecks;
    this.actions = actions;
    this.gates = gates;
    this.visibilityRules = visibilityRules;
    this.clock = clock;
    this.checkAfter = checkAfter;
    this.linkUrlTtl = linkUrlTtl;
    this.prepared = prepared;
    this.rejections =
        REJECT_REASONS.stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    r -> r,
                    r ->
                        Counter.builder(CHECK_REJECTED)
                            .tag("reason", r)
                            .description("사진 검사에서 거절한 파일 수(이유별)")
                            .register(meters)));
    this.preparedInTransaction =
        Counter.builder(PREPARED_IN_TRANSACTION)
            .description("트랜잭션 전 준비 없이 잠금을 쥔 채 S3를 부른 사진 붙이기 수(#275)")
            .register(meters);
  }

  /** 표에서 꺼낸 사진 한 장. {@code index}는 업로드 표 목록의 위치(0부터, {@code photoIndex}). */
  record Pending(int index, PhotoUploadTicketSigner.Claims claims, UUID attemptId) {

    String photosOriginal() {
      return destination(claims.originalKey());
    }

    String photosThumb() {
      return destination(claims.thumbKey());
    }

    private String destination(String key) {
      String path = key.substring(PENDING.length());
      if (attemptId == null) {
        // 잠금 안에서 준비하는 기존 호출은 이미 같은 호실의 복사가 직렬화된다.
        return PHOTOS + path;
      }
      int name = path.lastIndexOf('/') + 1;
      return PHOTOS + path.substring(0, name) + "attempt-" + attemptId + "/" + path.substring(name);
    }
  }

  /** 두 파일 검사를 통과한 사진. ETag는 조건부 복사에, 체크섬은 지문값에 쓴다. */
  record Checked(Pending pending, ObjectHead original, ObjectHead thumb) {}

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public List<PhotoDigest> attach(PhotoAttachCommand command) {
    int size = command.uploadTickets().size();
    if (size < 1 || size > PhotoUploadFileRules.MAX_BATCH) {
      // 요청 DTO의 @Size가 먼저 막는다(06 4-5 VALIDATION_FAILED). 여기까지 왔으면 부르는 쪽 버그다
      throw new IllegalArgumentException("업로드 표는 1~10개여야 해요: " + size);
    }
    checkQuota(command);
    RoomAccess uploader = command.uploader();
    List<Checked> checked =
        preparedHere()
            .flatMap(prepared -> prepared.take(command.uploadTickets()))
            .map(result -> afterPrepared(uploader, result))
            .orElseGet(() -> {
              // 트랜잭션 전 준비가 없었다(부르는 쪽이 빠뜨림, 요청 밖 호출 등): 예전처럼 잠금을 쥔 채 S3를 부른다
              preparedInTransaction.increment();
              return prepareFiles(
                  uploader.roomRecordId(), uploader.memberId(), command.uploadTickets(), null);
            });
    return save(command, checked);
  }

  /**
   * 트랜잭션 전에 파일 검사·확인 줄·복사를 미리 한다(#275). 거절하지 않고 결과만 이 요청에 적어 둔다: 호실 단위 거절({@code SETTLED} 등)이 사진
   * 오류보다 먼저인 순서와, 같은 키로 다시 온 요청이 처음 결과를 받는 동작({@code save}를 부르지 않음)을 지금처럼 두려고.
   *
   * <p>요청 밖(작업자·직접 호출)이거나 붙일 표가 없으면 아무것도 하지 않는다. 잠금 없는 복사는 시도마다 다른 키에 써서 앞선 요청이 등록하거나 삭제한 파일을 덮지
   * 않는다. 저장하지 못한 시도의 파일은 그 시도의 확인 줄로 정리한다.
   */
  @Override
  public void prepare(UUID roomRecordId, UUID memberId, List<String> uploadTickets) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("사진 준비는 트랜잭션 밖에서 해요(#275). pipeline의 트랜잭션 전 준비로 넘겨 주세요");
    }
    Optional<PreparedPhotoFiles> here = preparedHere();
    if (here.isEmpty()
        || uploadTickets == null
        || uploadTickets.isEmpty()
        || uploadTickets.size() > PhotoUploadFileRules.MAX_BATCH) {
      return;
    }
    PreparedPhotoFiles.Result result;
    try {
      result =
          new PreparedPhotoFiles.Ready(
              prepareFiles(roomRecordId, memberId, uploadTickets, Uuids.v7()));
    } catch (RuntimeException failure) {
      result = new PreparedPhotoFiles.Failed(failure);
    }
    here.get().remember(uploadTickets, result);
  }

  /** 요청 안에서만 준비 결과를 쓴다. 요청 밖이면 {@code @RequestScope} 빈을 부를 수 없다. */
  private Optional<PreparedPhotoFiles> preparedHere() {
    return RequestContextHolder.getRequestAttributes() == null
        ? Optional.empty()
        : Optional.of(prepared);
  }

  /**
   * 준비 결과를 잠금 안에서 마무리한다. 적어 둔 거절은 이제 던진다. 통과한 사진은 그사이 다른 요청이 같은 표로 붙였는지 다시 본다: 준비는 잠금 없이 돌아서 같은 표의
   * 두 요청이 둘 다 통과할 수 있다. 표는 호실에 묶여 있으니 호실 잠금 뒤에는 먼저 커밋한 쪽의 카드가 보인다.
   */
  private List<Checked> afterPrepared(RoomAccess uploader, PreparedPhotoFiles.Result result) {
    return switch (result) {
      case PreparedPhotoFiles.Failed(RuntimeException cause) -> throw cause;
      case PreparedPhotoFiles.Ready(List<Checked> photos) -> {
        for (Checked photo : photos) {
          var claims = photo.pending().claims();
          if (!claims.memberId().equals(uploader.memberId())
              || !claims.roomRecordId().equals(uploader.roomRecordId())) {
            // 같은 요청의 회원·호실로 준비했다. 다르면 부르는 쪽 버그다
            throw new IllegalStateException("준비한 사진의 회원·호실이 붙이는 쪽과 달라요");
          }
          if (this.photos.existsByUploadOriginalKey(claims.originalKey())) {
            throw new BusinessException(ErrorCode.UPLOAD_TICKET_INVALID, photo.pending().index());
          }
        }
        yield photos;
      }
    };
  }

  /** 대상 한도(decisions 2026-11-26 {@code PHOTO_LIMIT}). 사진 번호 없이, 준비 중 파일 오류보다 먼저 거절한다. */
  private void checkQuota(PhotoAttachCommand command) {
    PhotoQuota quota = command.quota();
    RoomAccess uploader = command.uploader();
    int visible =
        counts.countVisible(
            uploader.roomRecordId(),
            uploader.side(),
            uploader.counterpartCutoff(),
            quota.countedTargets());
    if ((long) visible + command.uploadTickets().size() > quota.max()) {
      throw new BusinessException(ErrorCode.PHOTO_LIMIT);
    }
  }

  // ---- 준비: 표 → 파일 검사 → 확인 줄 → 복사 ----

  /**
   * 실패하면 목록에서 가장 앞의 사진 번호로 거절한다(06 4-10). 표 검사는 로컬이라 먼저 하지만, 표가 틀린 사진(k번)보다 앞의 사진은 파일 검사까지 해야 그중 더
   * 앞의 실패를 찾는다. 그래서 파일 검사는 k번 앞의 사진에만 하고, 다 통과하면 k번을 알린다.
   */
  private List<Checked> prepareFiles(
      UUID roomRecordId, UUID memberId, List<String> uploadTickets, UUID attemptId) {
    List<Pending> pending = new ArrayList<>();
    BusinessException ticketRejection = null;
    Set<String> seen = new HashSet<>();
    Instant now = clock.instant();
    for (int i = 0; i < uploadTickets.size(); i++) {
      TicketCheck result =
          checkTicket(roomRecordId, memberId, uploadTickets.get(i), i, now, seen, attemptId);
      if (result.problem() != null) {
        ticketRejection = new BusinessException(result.problem(), i);
        break;
      }
      pending.add(result.pending());
    }

    List<Checked> checked = atOnce(pending, this::inspect);
    if (ticketRejection != null) {
      throw ticketRejection;
    }

    // 복사보다 먼저 커밋한다(05 불변식 17): 복사와 카드 저장 사이에 멈추면 이 줄이 남은 파일을 지운다
    orphanChecks.schedule(
        checked.stream()
            .map(c ->
                new OrphanCheckOutbox.PhotoFiles(
                    c.pending().photosOriginal(), c.pending().photosThumb()))
            .toList(),
        now,
        now.plus(checkAfter));
    // 모든 사진이 검사를 통과한 뒤에야 복사한다(04 5-1 "모든 사진 검사 → 모두 조건부 복사")
    atOnce(
        checked,
        photo -> {
          copy(photo);
          return photo;
        });
    return checked;
  }

  /**
   * 사진마다 가상 스레드 하나로 동시에 한다(04 5-1). 모두 끝날 때까지 기다린 뒤, 실패가 있으면 <b>목록에서 가장 앞</b> 사진의 실패를 던진다(06 4-10).
   * 먼저 끝난 실패가 아니다: 결과를 목록 순서로 읽으니 처음 만난 실패가 가장 앞 사진의 것이다.
   *
   * <p>작업은 S3만 부른다. 가상 스레드는 부르는 쪽 트랜잭션·영속성 컨텍스트(스레드에 묶임)를 넘겨받지 않으므로, 여기서 DB를 쓰면 안 된다.
   */
  private static <T, R> List<R> atOnce(List<T> photos, Function<T, R> work) {
    List<R> results = new ArrayList<>(photos.size());
    RuntimeException first = null;
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<R>> running =
          photos.stream().map(photo -> executor.submit(() -> work.apply(photo))).toList();
      for (Future<R> result : running) {
        try {
          results.add(result.get());
        } catch (ExecutionException e) {
          if (first == null) {
            first = unwrap(e);
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("사진 검사·복사를 기다리다 끊겼어요", e);
    }
    if (first != null) {
      throw first;
    }
    return results;
  }

  /** 작업이 던진 예외를 그대로 꺼낸다. {@code Error}는 감싸지 않고 다시 던진다. */
  private static RuntimeException unwrap(ExecutionException e) {
    return switch (e.getCause()) {
      case RuntimeException runtime -> runtime;
      case Error error -> throw error;
      default -> new IllegalStateException(e.getCause());
    };
  }

  /** 표 한 장의 결과. 문제가 있으면 {@code problem}, 없으면 {@code pending}. */
  private record TicketCheck(ErrorCode problem, Pending pending) {}

  /** 서명·주인·호실·만료, 같은 요청 안의 중복, 이미 붙은 표. {@code seen}에는 통과한 표의 원본 키를 넣는다. */
  private TicketCheck checkTicket(
      UUID roomRecordId,
      UUID memberId,
      String ticket,
      int index,
      Instant now,
      Set<String> seen,
      UUID attemptId) {
    var claims = tickets.verify(ticket).orElse(null);
    if (claims == null
        || !claims.memberId().equals(memberId)
        || !claims.roomRecordId().equals(roomRecordId)
        || !inRoom(claims.originalKey(), roomRecordId)
        || !inRoom(claims.thumbKey(), roomRecordId)) {
      return new TicketCheck(ErrorCode.UPLOAD_TICKET_INVALID, null);
    }
    if (!claims.expiresAt().isAfter(now)) {
      return new TicketCheck(ErrorCode.UPLOAD_TICKET_EXPIRED, null);
    }
    // 같은 표는 한 번만 확정한다. S3보다 먼저 본다: 이미 붙은 표는 pending/이 지워져 있다.
    if (!seen.add(claims.originalKey()) || photos.existsByUploadOriginalKey(claims.originalKey())) {
      return new TicketCheck(ErrorCode.UPLOAD_TICKET_INVALID, null);
    }
    return new TicketCheck(null, new Pending(index, claims, attemptId));
  }

  private static boolean inRoom(String key, UUID roomRecordId) {
    String prefix = PENDING + roomRecordId + "/";
    return key.startsWith(prefix) && key.length() > prefix.length();
  }

  /** 원본·썸네일 모두: 있는지, 형식·체크섬이 표와 같은지, 앞 64KB가 위치 정보 없는 JPEG인지(06 PHO-1a). */
  private Checked inspect(Pending photo) {
    ObjectHead original =
        inspectFile(photo, photo.claims().originalKey(), photo.claims().originalSha256());
    ObjectHead thumb = inspectFile(photo, photo.claims().thumbKey(), photo.claims().thumbSha256());
    return new Checked(photo, original, thumb);
  }

  private ObjectHead inspectFile(Pending photo, String key, String expectedSha256) {
    ObjectHead head = files.head(key).orElse(null);
    if (head == null
        || head.sizeBytes() <= 0
        || !JPEG.equals(head.contentType())
        || !expectedSha256.equals(head.sha256Base64())) {
      throw rejectFiles(photo, "file");
    }
    byte[] start;
    try {
      start = files.readStart(key, head.eTag(), PhotoContentRules.CHECK_BYTES);
    } catch (ObjectChangedException e) {
      throw rejectFiles(photo, "changed");
    }
    if (!PhotoContentRules.isJpegWithoutLocation(start)) {
      throw rejectFiles(photo, "content");
    }
    return head;
  }

  /** {@code x-amz-copy-source-if-match}: 검사 뒤 바꿔치기하면 S3가 412로 거절한다(04 5-1). */
  private void copy(Checked photo) {
    try {
      files.copy(
          photo.pending().claims().originalKey(),
          photo.pending().photosOriginal(),
          photo.original().eTag());
      files.copy(
          photo.pending().claims().thumbKey(), photo.pending().photosThumb(), photo.thumb().eTag());
    } catch (ObjectChangedException e) {
      throw rejectFiles(photo.pending(), "changed");
    }
  }

  /** 두 파일을 지우고 그 사진 번호로 거절한다("다시 올려 주세요"). 이미 복사한 정식 파일은 확인 줄이 지운다. */
  private BusinessException rejectFiles(Pending photo, String reason) {
    rejected(reason);
    deleteQuietly(List.of(photo.claims().originalKey(), photo.claims().thumbKey()));
    return new BusinessException(ErrorCode.PHOTO_CHECK_FAILED, photo.index());
  }

  private void rejected(String reason) {
    try {
      rejections.get(reason).increment();
    } catch (RuntimeException e) {
      log.warn("사진 거절 지표를 남기지 못함: reason={}, error={}", reason, e.getClass().getSimpleName());
    }
  }

  // ---- 저장: 카드 + 확인 줄 삭제, 커밋 뒤 pending/ 삭제 ----

  private List<PhotoDigest> save(PhotoAttachCommand command, List<Checked> checked) {
    RoomAccess uploader = command.uploader();
    int order = firstSortOrder(command);
    List<PhotoDigest> digests = new ArrayList<>(checked.size());
    List<String> pendingKeys = new ArrayList<>();
    for (Checked photo : checked) {
      Photo card = photos.save(card(command, photo, order));
      visibilities.save(
          new PhotoVisibility(
              card.getId(),
              uploader.roomRecordId(),
              command.at(),
              command.released() ? command.at() : null));
      digests.add(new PhotoDigest(card.getId(), card.getOriginalSha256(), order));
      order++;
      pendingKeys.add(photo.pending().claims().originalKey());
      pendingKeys.add(photo.pending().claims().thumbKey());
    }
    orphanChecks.clear(checked.stream().map(c -> c.pending().photosOriginal()).toList());
    afterCommit(() -> deleteQuietly(pendingKeys));
    return List.copyOf(digests);
  }

  /**
   * 보통 사진은 대상의 맨 뒤, 가린 사본은 원본의 순서(06 PHO-5d "같은 자리"). 같은 순서끼리는 ID 순이라 v7 ID인 사본은 지운 흔적 바로 뒤에
   * 선다({@link #PHOTO_ORDER}). 원본이 다른 호실·다른 대상이면 지우기 StateStore가 이미 검사한 값과 어긋난 것이라 부르는 쪽 버그다.
   */
  private int firstSortOrder(PhotoAttachCommand command) {
    UUID roomRecordId = command.uploader().roomRecordId();
    UUID originalId = command.redactedFromPhotoId();
    if (originalId == null) {
      return counts.nextSortOrder(roomRecordId, command.target());
    }
    return photos
        .findByIdAndRoomRecordId(originalId, roomRecordId)
        .filter(original -> original.target().equals(command.target()))
        .map(Photo::getSortOrder)
        .orElseThrow(
            () -> new IllegalArgumentException("가린 사본은 같은 호실·같은 대상의 원본에 붙여요: " + originalId));
  }

  private static Photo card(PhotoAttachCommand command, Checked photo, int sortOrder) {
    RoomAccess uploader = command.uploader();
    Pending pending = photo.pending();
    return switch (command.target()) {
      case PhotoTarget.Ref ref ->
          Photo.forTarget(
              uploader.roomRecordId(),
              ref.type(),
              ref.id(),
              command.redactedFromPhotoId(),
              command.stage(),
              uploader.side(),
              pending.claims().deviceTakenAt(),
              pending.photosOriginal(),
              pending.photosThumb(),
              hex(photo.original().sha256Base64()),
              hex(photo.thumb().sha256Base64()),
              photo.original().sizeBytes(),
              sortOrder,
              command.at());
      case PhotoTarget.InspectionPart part ->
          Photo.forInspection(
              uploader.roomRecordId(),
              part.inspectionId(),
              part.roomPartId(),
              command.redactedFromPhotoId(),
              command.stage(),
              uploader.side(),
              pending.claims().deviceTakenAt(),
              pending.photosOriginal(),
              pending.photosThumb(),
              hex(photo.original().sha256Base64()),
              hex(photo.thumb().sha256Base64()),
              photo.original().sizeBytes(),
              sortOrder,
              command.at());
    };
  }

  /** S3 체크섬(base64)을 64자 소문자 hex로(04 5-1 "지문값"). */
  private static String hex(String sha256Base64) {
    return HexFormat.of().formatHex(Base64.getDecoder().decode(sha256Base64));
  }

  /** 커밋된 뒤에만 지운다. 롤백되면 pending/은 그대로 두어 같은 표로 다시 붙일 수 있다. */
  private static void afterCommit(Runnable task) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            task.run();
          }
        });
  }

  /** 지우지 못해도 요청은 성공이다. 남은 pending/ 파일은 하루 뒤 정리된다(06 PHO-1e). */
  private void deleteQuietly(Collection<String> keys) {
    for (String key : keys) {
      try {
        files.delete(key);
      } catch (RuntimeException e) {
        log.warn("사진 임시 파일을 지우지 못했어요: {}", key, e);
      }
    }
  }

  /** 작성 중에 붙여 아직 상대에게 보이지 않은 사진을 행동 시각부터 보이게 한다(#295). 부르는 쪽 행동의 트랜잭션 안에서만 부른다. */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void release(UUID roomRecordId, Collection<PhotoTarget> targets, Instant at) {
    targetPhotos.releaseByTargets(roomRecordId, targets, at);
  }

  // ---- 읽기: 회원 카드·링크 사진 ----
  //
  // 두 메서드는 같은 틀이다: 사진과 공개 상태를 한 번씩 읽고(read) → 보는 사람에 맞게 거르고 → 대상별로 묶는다(byTarget).
  // 다른 것은 거르는 조건과 한 장을 무엇으로 바꾸는지뿐이다.
  //   cards       회원. PhotoSight로 거르고, 링크에서 숨긴 사진도 남긴다. 주소 없음(화면이 view-urls로 받음)
  //   linkPhotos  링크 열람자. 아직 안 보인 사진과 링크에서 숨긴 사진을 빼고, 남은 사진에 5분 주소를 붙인다

  /**
   * 회원 화면 카드. 보이는 범위는 {@link PhotoSight}로 Java에서 거른다. view-urls와 같은 함수라 같은 규칙을 SQL에 또 적지 않는다.
   *
   * <p>상대의 작성 중 점검 사진은 {@code released_at}이 비어 있어 부르는 쪽이 그 대상을 넘겨도 빠진다(#295). 그 밖에 대상이 가려졌는지는 보지
   * 않으므로 부르는 쪽이 보는 사람에게 보이는 대상만 넘긴다({@code InspectionQueryService}는 {@code InspectionSight}로 항목을 거른
   * 뒤 부른다).
   *
   * <p>{@code availableActions}는 PHO-3·9의 변경 요청과 같은 규칙으로 계산한다. 기준 시각({@code
   * RoomAccess.counterpartCutoff})이 있으면 이미 보던 상대 사진의 상태도 그 시각으로 고정한다(03 6-6 9번). 상대가 탈퇴했으면 탈퇴자 자신의
   * 공유 중단 시각까지의 표시다(decisions 2026-11-30 (라), 경과에서 그 뒤 탈퇴자의 행동이 빠지는 것과 같음).
   */
  @Override
  @Transactional(readOnly = true)
  public Map<PhotoTarget, List<PhotoCard>> cards(
      RoomAccess viewer, Collection<PhotoTarget> targets) {
    Set<PhotoTarget> keys = new LinkedHashSet<>(targets);
    List<Stored> visible =
        read(viewer.roomRecordId(), keys).stream()
            .filter(stored ->
                PhotoSight.visibleTo(
                    stored.photo().getUploadedBySide(),
                    stored.state().getReleasedAt(),
                    viewer.side(),
                    viewer.counterpartCutoff()))
            .toList();
    Map<UUID, PhotoPresentation> asOf = counterpartPresentations(viewer, visible);
    RoomGate gate =
        visible.stream()
                .anyMatch(stored ->
                    stored.photo().getUploadedBySide() == viewer.side()
                        && stored.state().getErasedAt() == null)
            ? gates.read(viewer.roomRecordId(), Actor.member(viewer.memberId()))
            : null;
    return byTarget(keys, visible, stored -> card(stored, asOf, gate));
  }

  /** 상대 사진의 표시 해제도 기준 시각에 맞게 복원할 수 있도록 행동을 한 번에 읽는다. */
  private Map<UUID, PhotoPresentation> counterpartPresentations(
      RoomAccess viewer, List<Stored> visible) {
    Instant cutoff = viewer.counterpartCutoff();
    if (cutoff == null) {
      return Map.of();
    }
    Map<UUID, PhotoPresentation> result = new HashMap<>();
    List<ActionTarget> targets =
        visible.stream()
            .filter(stored -> stored.photo().getUploadedBySide() != viewer.side())
            .map(stored -> ActionTarget.photo(stored.photo().getId()))
            .toList();
    if (targets.isEmpty()) {
      return result;
    }
    targets.forEach(target -> result.put(target.id(), PhotoPresentation.INITIAL));
    for (var action : actions.findByTargets(viewer.roomRecordId(), targets)) {
      if (ActionPhotos.changesPresentation(action.type()) && !action.createdAt().isAfter(cutoff)) {
        result.computeIfPresent(action.target().id(), (id, current) -> current.apply(action));
      }
    }
    return result;
  }

  /**
   * 링크 열람 화면 사진. 링크에서 숨긴 사진과 아직 상대에게 보이지 않은 사진(작성 중 점검, 03 3-1 링크 열람자 ✕, #295)은 빼고, 남은 사진은 썸네일·원본
   * 모두 요청마다 새로 서명한 {@code photo.url.short} 주소에 {@code no-store}다({@link PhotoUrlRules#forLink}). 한
   * 번 부를 때의 주소는 모두 같은 서명 시각·만료다.
   *
   * <p>{@link PhotoSight}로 거르지 않는다: 공유를 그만두면 링크가 닫혀서(03 B "공유 그만두기") 링크 열람자에게 공유 중단 뒤의 사진이 갈 일이 없다.
   * 링크가 유효한지, 대상이 링크가 가리키는 기록의 것인지는 부르는 쪽(link)이 본다.
   *
   * <p><b>알려진 한계</b>: view-urls와 같다. 서명한 자격 증명이 10분 안에 끝나면 {@code IllegalStateException}(500)이다.
   */
  @Override
  @Transactional(readOnly = true)
  public Map<PhotoTarget, List<LinkPhoto>> linkPhotos(
      UUID roomRecordId, Collection<PhotoTarget> targets) {
    Set<PhotoTarget> keys = new LinkedHashSet<>(targets);
    List<Stored> shown =
        read(roomRecordId, keys).stream()
            .filter(stored ->
                stored.state().getReleasedAt() != null && !stored.state().isHiddenOnLink())
            // read가 정한 순서를 같은 묶음 안에서 유지하며 표시가 붙은 사진만 뒤로 보낸다.
            .sorted(
                Comparator.comparing(stored ->
                    stored.state().getErasedAt() == null
                        && stored.state().getMarkedWrongAt() != null))
            .toList();
    // 지운 사진만 있으면 서명할 것이 없어 자격 증명도 읽지 않는다(PhotoViewService.needsUrl과 같음)
    UrlPlan plan =
        shown.stream().anyMatch(stored -> stored.erased() == null)
            ? PhotoUrlRules.forLink(
                clock.instant(), linkUrlTtl, urlSigner.credentialsExpireAt().orElse(null))
            : null;
    return byTarget(keys, shown, stored -> linkPhoto(stored, plan));
  }

  /** 읽은 사진 한 장과 그 공개 상태. 둘은 같은 트랜잭션에서 함께 만들어서({@link #save}) 늘 짝이 있다. */
  private record Stored(Photo photo, PhotoVisibility state) {

    /** 지운 사진이면 흔적(불변식 16), 아니면 null. {@code THIRD_PARTY}면 측은 {@link ErasedPhoto}가 지운다. */
    ErasedPhoto erased() {
      return state.getErasedAt() == null
          ? null
          : new ErasedPhoto(photo.getUploadedBySide(), state.getErasedAt(), state.getEraseReason());
    }
  }

  /**
   * 이 호실 기록에서 대상들에 붙은 사진과 공개 상태. 쿼리는 사진·공개 상태 한 번씩이다. 지운 사진·숨긴 사진·안 보이는 사진도 모두 담고, 거르는 것은 부르는 쪽이다.
   * {@link #PHOTO_ORDER} 순서다.
   */
  private List<Stored> read(UUID roomRecordId, Set<PhotoTarget> targets) {
    List<Photo> found = targetPhotos.findByTargets(roomRecordId, targets);
    if (found.isEmpty()) {
      return List.of();
    }
    Map<UUID, PhotoVisibility> states =
        visibilities.findAllById(found.stream().map(Photo::getId).toList()).stream()
            .collect(Collectors.toMap(PhotoVisibility::getPhotoId, Function.identity()));
    return found.stream()
        .sorted(PHOTO_ORDER)
        .map(photo -> {
          PhotoVisibility state = states.get(photo.getId());
          if (state == null) {
            // 사진 카드와 공개 상태는 같은 트랜잭션에서 함께 만든다(save). 없으면 만드는 쪽 버그다
            throw new IllegalStateException("사진 공개 상태가 없어요: " + photo.getId());
          }
          return new Stored(photo, state);
        })
        .toList();
  }

  /** 넘긴 대상마다 키를 두고(사진이 없으면 빈 목록), 받은 사진 순서대로 각 대상의 목록에 넣는다. */
  private static <T> Map<PhotoTarget, List<T>> byTarget(
      Set<PhotoTarget> targets, List<Stored> stored, Function<Stored, T> item) {
    Map<PhotoTarget, List<T>> result = new LinkedHashMap<>();
    for (PhotoTarget target : targets) {
      result.put(target, new ArrayList<>());
    }
    for (Stored one : stored) {
      List<T> items = result.get(one.photo().target());
      if (items == null) {
        // 쿼리 조건(PhotoTargetSql)과 Photo.target()이 어긋났다는 뜻이다
        throw new IllegalStateException("넘기지 않은 대상의 사진을 읽었어요: " + one.photo().getId());
      }
      items.add(item.apply(one));
    }
    result.replaceAll((target, items) -> List.copyOf(items));
    return Map.copyOf(result);
  }

  private PhotoCard card(Stored stored, Map<UUID, PhotoPresentation> asOf, RoomGate gate) {
    Photo photo = stored.photo();
    PhotoVisibility state = stored.state();
    PhotoPresentation presentation = asOf.getOrDefault(photo.getId(), state.presentation());
    List<String> available =
        gate == null
            ? List.of()
            : visibilityRules.available(
                photo.getUploadedBySide(), state.getErasedAt() != null, presentation, gate);
    return new PhotoCard(
        photo.getId(),
        photo.target(),
        photo.getStage(),
        photo.getUploadedBySide(),
        photo.getSortOrder(),
        photo.getCreatedAt(),
        photo.getDeviceTakenAt(),
        presentation.hiddenOnLink(),
        presentation.markedWrongAt(),
        photo.getRedactedFromPhotoId(),
        stored.erased(),
        available);
  }

  /** 지운 사진은 파일이 없어 어떤 주소도 만들지 않는다(불변식 16). 그때 {@code plan}은 쓰지 않는다. */
  private LinkPhoto linkPhoto(Stored stored, UrlPlan plan) {
    Photo photo = stored.photo();
    ErasedPhoto erased = stored.erased();
    if (erased != null) {
      return new LinkPhoto(
          photo.getId(), photo.target(), photo.getSortOrder(), null, null, null, erased, null);
    }
    return new LinkPhoto(
        photo.getId(),
        photo.target(),
        photo.getSortOrder(),
        sign(photo.getThumbKey(), plan),
        sign(photo.getOriginalKey(), plan),
        plan.expiresAt(),
        null,
        stored.state().getMarkedWrongAt());
  }

  private String sign(String key, UrlPlan plan) {
    return urlSigner.presignGet(key, plan.signedAt(), plan.expiresAt(), plan.cacheControl());
  }
}
