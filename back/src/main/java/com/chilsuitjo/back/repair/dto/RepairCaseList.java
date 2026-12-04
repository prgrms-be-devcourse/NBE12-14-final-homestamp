package com.chilsuitjo.back.repair.dto;

import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.repair.rule.ClosedBy;
import com.chilsuitjo.back.repair.rule.MoneyStatus;
import com.chilsuitjo.back.repair.rule.RepairStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 호실의 수리 건 목록({@code GET /api/rooms/{id}/repair-cases}, 06 4-6, S-06 수리 탭). 칸 이름과 값은 상세({@link
 * RepairCaseDetail})와 같다.
 *
 * @param asOf 공유를 그만둬 보이는 범위를 고정한 시각(03 6-6 9번). 고정되지 않았으면 null. 모든 줄에 같다
 * @param mySide 보는 사람의 측. 줄의 {@code waiting.answeringSide}와 비교해 "내 차례"를 정한다
 * @param items 새것부터(등록 시각, 같으면 ID)
 * @param nextCursor 다음 쪽 커서(이번 쪽 마지막 수리 건 ID). 더 없으면 null
 */
public record RepairCaseList(Instant asOf, PartySide mySide, List<Item> items, String nextCursor) {

  /**
   * 수리 건 한 줄. {@code availableActions}·사진 카드·진행 상황·원인 설명은 상세에서 주고, 목록에는 대표 사진 ID만 있다(06 4-6).
   *
   * @param lastActionAt 보는 사람이 볼 수 있는 이 건의 마지막 당사자 행동 시각(화면의 "N일째"·홈의 오래 멈춘 건, 03 G "멈춘 기간", 6-6
   *     9번). 이 건의 행동은 수리 건·그 건의 진행 상황·원인 설명·고친 내용이 대상인 행동이다. 등록도 행동이라 비지 않는다
   * @param waiting 이 건(과 그 건의 진행 상황)에 열린 응답 요청(06 4-6, {@code WaitQuery}, #339). 두 측의 요청이 모두 들어 있고,
   *     금액 확인은 뺀다. 공유를 그만둔 뒤({@code asOf})에는 빈 목록이다. 없으면 빈 목록
   * @param coverPhotoId 목록 썸네일로 쓸 대표 사진(06 4-6). 상세 {@code photos}와 같은 사진 중 지우지 않은 첫 장(표시 순서). 보이는
   *     사진이 없거나 모두 지웠으면 null. 화면은 이 ID로 {@code POST /api/photos/view-urls}에서 썸네일 주소를 받는다
   */
  public record Item(
      UUID id,
      PartySide registeredBy,
      Instant createdAt,
      Content content,
      RepairStatus status,
      Instant lastActionAt,
      PartySide closeRequestedBy,
      ClosedBy closedBy,
      Defect defect,
      Money money,
      List<Waiting> waiting,
      UUID coverPhotoId) {

    /** 대표 사진만 바꾼 줄. */
    public Item withCoverPhotoId(UUID photoId) {
      return new Item(
          id,
          registeredBy,
          createdAt,
          content,
          status,
          lastActionAt,
          closeRequestedBy,
          closedBy,
          defect,
          money,
          waiting,
          photoId);
    }
  }

  /**
   * 보이는 판의 요약.
   *
   * @param no 판 번호
   * @param roomPartId 보이는 판의 부위(상세 {@code content.roomPartId}와 같은 값). 화면이 부위 목록의 구역과 잇는다(#916)
   * @param partName 부위 이름(지금 이름)
   */
  public record Content(int no, UUID roomPartId, String partName, String title) {}

  /** 하자 인정. */
  public record Defect(AckState ack) {}

  /** 수리비 부담. */
  public record Money(MoneyStatus status) {}

  /**
   * 열린 응답 요청 하나({@code WAITING}·{@code UNCONFIRMED}, 06 4-6).
   *
   * @param answeringSide 답할 측. 보는 사람의 측이면 "내 차례"
   * @param dueAt 미확인 기한. 아직 정해지지 않았으면 null
   * @param soloReason 확인 없음의 이유({@code response_request.solo_reason}, 상세 {@code closeRequest}와 같은
   *     값). 없으면 null
   */
  public record Waiting(
      RequestKind kind,
      PartySide answeringSide,
      RequestStatus status,
      Instant dueAt,
      SoloReason soloReason) {}
}
