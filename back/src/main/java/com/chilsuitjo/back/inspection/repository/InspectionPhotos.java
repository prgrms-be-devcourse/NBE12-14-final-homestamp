package com.chilsuitjo.back.inspection.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.PhotoDigest;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.inspection.rule.InspectionKind;
import com.chilsuitjo.back.photo.dto.PhotoAttachCommand;
import com.chilsuitjo.back.photo.dto.PhotoQuota;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoStage;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 점검 항목에 사진을 붙이고, 확인 요청 때 작성 중에 붙인 사진을 상대에게 보이게 한다({@code PhotoService.attach}·{@code release}, 09
 * 2장 "inspection → photo"). 항목 더하기·확인 요청의 {@code StateStore.save} 안에서, 그 행동과 같은 트랜잭션으로 부른다.
 *
 * <p>단계는 점검 종류를 따른다(입주 {@code MOVE_IN}, 퇴거 {@code MOVE_OUT}). 한도는 점검 하나 전체 {@code
 * photo.max.inspection}(06 0-1)이고, 그 점검의 항목 사진과 부위 사진({@code /part-photos})을 함께 센다. 부위 사진의 부위는 그
 * 점검의 부위 사진 행동({@code ADD_PART_PHOTO}) payload {@link #ROOM_PART_ID}에서 찾는다.
 */
@Component
public class InspectionPhotos {

  private final PhotoService photos;
  private final RoomAccessService access;
  private final ActionRequestContext requestContext;

  /** 부위 사진 행동({@code ADD_PART_PHOTO}) payload의 부위 키. */
  public static final String ROOM_PART_ID = "roomPartId";

  private final InspectionItemRepository items;
  private final ActionReader actions;
  private final int maxInspection;

  public InspectionPhotos(
      PhotoService photos,
      RoomAccessService access,
      ActionRequestContext requestContext,
      InspectionItemRepository items,
      ActionReader actions,
      @Value("${photo.max.inspection:40}") int maxInspection) {
    this.photos = Objects.requireNonNull(photos, "photos");
    this.access = Objects.requireNonNull(access, "access");
    this.requestContext = Objects.requireNonNull(requestContext, "requestContext");
    this.items = Objects.requireNonNull(items, "items");
    this.actions = Objects.requireNonNull(actions, "actions");
    this.maxInspection = maxInspection;
  }

  /**
   * 업로드 표를 항목 사진으로 붙인다. 표가 없으면 아무것도 하지 않는다. 실패하면 사진 번호와 함께 거절하고 그 행동 전체가 되돌려진다.
   *
   * @param released 붙이는 순간 상대에게 보이나. 기준 측이 작성 중 점검에 더하는 항목이면 false이고, 확인 요청 때 {@link #release}로 보이게
   *     한다(03 3-1 "작성 중 점검", #295)
   * @return 붙인 사진의 지문. {@code SavedState.withPhotos}로 넘긴다
   */
  List<PhotoDigest> attach(
      ActionCommand command,
      UUID inspectionId,
      InspectionKind kind,
      UUID itemId,
      List<String> uploadTickets,
      boolean released) {
    if (uploadTickets.isEmpty()) {
      return List.of();
    }
    return photos.attach(
        new PhotoAttachCommand(
            access.require(command.roomRecordId(), command.actor().memberId()),
            new PhotoTarget.Ref(PhotoTargetType.INSPECTION_ITEM, itemId),
            kind == InspectionKind.MOVE_IN ? PhotoStage.MOVE_IN : PhotoStage.MOVE_OUT,
            uploadTickets,
            new PhotoQuota(maxInspection, targets(inspectionId, null)),
            requestContext.at(),
            released));
  }

  /**
   * 업로드 표를 부위 사진으로 붙인다(06 4-7 {@code part-photos}, 05 2-8 {@code photo.inspection_id}+{@code
   * room_part_id}). 한도는 항목 사진과 같은 점검 전체 한도다. 실패하면 사진 번호와 함께 거절하고 그 행동 전체가 되돌려진다.
   *
   * @param released 붙이는 순간 상대에게 보이나. 기준 측이 작성 중 점검에 남기면 false이고 확인 요청 때 {@link #release}로 보이게
   *     한다(항목과 같음, 03 3-1 "작성 중 점검")
   */
  List<PhotoDigest> attachPart(
      ActionCommand command,
      UUID inspectionId,
      InspectionKind kind,
      UUID roomPartId,
      List<String> uploadTickets,
      boolean released) {
    return photos.attach(
        new PhotoAttachCommand(
            access.require(command.roomRecordId(), command.actor().memberId()),
            new PhotoTarget.InspectionPart(inspectionId, roomPartId),
            kind == InspectionKind.MOVE_IN ? PhotoStage.MOVE_IN : PhotoStage.MOVE_OUT,
            uploadTickets,
            new PhotoQuota(maxInspection, targets(inspectionId, roomPartId)),
            requestContext.at(),
            released));
  }

  /** 그 점검에서 부위 사진을 남긴 부위(처음 남긴 순서). 상세의 {@code partPhotos}가 이 순서로 모은다. */
  public List<UUID> partsWithPhotos(UUID inspectionId) {
    LinkedHashSet<UUID> parts = new LinkedHashSet<>();
    for (var entry : actions.findByTarget(ActionTarget.inspection(inspectionId))) {
      Object part = entry.payload().get(ROOM_PART_ID);
      if (entry.type() == ActionType.ADD_PART_PHOTO && part != null) {
        parts.add(UUID.fromString(part.toString()));
      }
    }
    return List.copyOf(parts);
  }

  /**
   * 작성 중에 붙여 아직 상대에게 보이지 않은 그 점검의 사진을 {@code at}부터 보이게 한다(#295). 확인 요청({@code
   * REQUEST_INSPECTION_CONFIRM})의 {@code StateStore.save} 안에서 부른다. 항목 사진과 부위 사진을 함께 보이게 한다.
   */
  void release(UUID roomRecordId, UUID inspectionId, Instant at) {
    photos.release(roomRecordId, targets(inspectionId, null), at);
  }

  /**
   * 그 점검의 모든 항목(방금 만든 항목 포함)과 부위 사진을 남긴 부위. 한도를 셀 대상이자 확인 요청 때 보이게 할 대상이다.
   *
   * @param adding 지금 부위 사진을 붙이는 부위. 이 행동이 아직 기록 전이어도 대상에 넣는다. 없으면 null
   */
  private List<PhotoTarget> targets(UUID inspectionId, UUID adding) {
    List<PhotoTarget> targets = new ArrayList<>();
    items
        .findByInspectionIdOrderByIdAsc(inspectionId)
        .forEach(item ->
            targets.add(new PhotoTarget.Ref(PhotoTargetType.INSPECTION_ITEM, item.getId())));
    LinkedHashSet<UUID> parts = new LinkedHashSet<>(partsWithPhotos(inspectionId));
    if (adding != null) {
      parts.add(adding);
    }
    parts.forEach(part -> targets.add(new PhotoTarget.InspectionPart(inspectionId, part)));
    return List.copyOf(targets);
  }
}
