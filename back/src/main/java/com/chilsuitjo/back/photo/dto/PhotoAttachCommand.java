package com.chilsuitjo.back.photo.dto;

import com.chilsuitjo.back.photo.rule.PhotoStage;
import com.chilsuitjo.back.room.dto.RoomAccess;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 사진 붙이기({@code PhotoService.attach}). 부르는 쪽 행동의 {@code StateStore.save} 안에서, 그 행동과 같은 트랜잭션으로 넘긴다.
 *
 * @param uploader 표 주인 확인, 올린 측, 한도를 셀 때의 보이는 범위
 * @param target 무엇에 붙나
 * @param stage 부르는 도메인이 행동·대상으로 정한다(05 2-8 "서버가 정함", 화면이 보내지 않음)
 * @param uploadTickets 1~10장. 0부터 시작하는 목록 위치가 사진 번호({@code photoIndex})다
 * @param quota 부르는 도메인이 정하는 대상 한도. 없으면 {@link PhotoQuota#none()}
 * @param at 행동 시각({@code ActionRequestContext.at()}). {@code photo.created_at}이 된다(불변식 10)
 * @param released 붙이는 순간 상대에게 보이나({@code photo_visibility.released_at = at}). 기준 측이 작성 중 점검에 붙이는
 *     사진만 false이고, 확인 요청 때 {@code PhotoService.release}로 보이게 한다(#295, 03 3-1 "작성 중 점검")
 * @param redactedFromPhotoId 가린 사본이면 지운 원본 사진(06 PHO-5d). 보통 사진은 null. 사본은 한 장이고, 원본과 같은 대상·같은
 *     {@code sortOrder}에 붙으며 공개 상태({@code released})는 원본을 따른다
 */
public record PhotoAttachCommand(
    RoomAccess uploader,
    PhotoTarget target,
    PhotoStage stage,
    List<String> uploadTickets,
    PhotoQuota quota,
    Instant at,
    boolean released,
    UUID redactedFromPhotoId) {

  public PhotoAttachCommand {
    if (redactedFromPhotoId != null && uploadTickets.size() != 1) {
      throw new IllegalArgumentException("가린 사본은 한 장이에요");
    }
  }

  /** 붙이는 순간 상대에게 보이는 보통 사진. */
  public PhotoAttachCommand(
      RoomAccess uploader,
      PhotoTarget target,
      PhotoStage stage,
      List<String> uploadTickets,
      PhotoQuota quota,
      Instant at) {
    this(uploader, target, stage, uploadTickets, quota, at, true, null);
  }

  /** 보이기 시작하는 때를 정하는 보통 사진(작성 중 점검이면 {@code released = false}). */
  public PhotoAttachCommand(
      RoomAccess uploader,
      PhotoTarget target,
      PhotoStage stage,
      List<String> uploadTickets,
      PhotoQuota quota,
      Instant at,
      boolean released) {
    this(uploader, target, stage, uploadTickets, quota, at, released, null);
  }

  /**
   * 지운 원본 자리에 붙일 가린 사본(06 PHO-5d). 원본의 대상·단계를 그대로 쓰고 한도는 세지 않는다. 원본 한 장을 갈아 끼우는 것이라 한도에 막히면 지우기 자체를
   * 못 하기 때문이다.
   *
   * @param released 원본이 이미 상대에게 보였나. 공개 전 원본(작성 중 점검 사진)의 사본은 확인 요청 때 {@code PhotoService.release}가
   *     같은 대상으로 함께 보이게 한다
   */
  public static PhotoAttachCommand redactedCopy(
      RoomAccess uploader,
      PhotoTarget target,
      PhotoStage stage,
      String uploadTicket,
      Instant at,
      boolean released,
      UUID originalPhotoId) {
    return new PhotoAttachCommand(
        uploader,
        target,
        stage,
        List.of(uploadTicket),
        PhotoQuota.none(),
        at,
        released,
        Objects.requireNonNull(originalPhotoId, "originalPhotoId"));
  }
}
