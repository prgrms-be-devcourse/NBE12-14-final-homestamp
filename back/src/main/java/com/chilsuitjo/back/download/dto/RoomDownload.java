package com.chilsuitjo.back.download.dto;

import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 내려받기 목록({@code GET /api/rooms/{id}/download}, 06 DL-1·S-19). 화면은 {@code record}를 그대로 {@code
 * 기록.json}으로 저장하고, {@code photoBatches}의 묶음마다 원본 주소를 받아 사진을 {@code 사진/<photoId>.jpg}로 ZIP에 넣는다(03
 * 6-3 "가져가기").
 *
 * @param record {@code 기록.json} 내용
 * @param photoBatches 받을 사진 ID를 50개씩 묶은 것. 지운 사진은 파일이 없어 빠진다. 주소가 끝나면 그 묶음만 다시 받는다(DL-1b)
 * @param photoCount 받을 사진 수({@code photoBatches}를 합친 수). 받기 전 "사진 ○장"에 쓴다
 */
public record RoomDownload(RecordFile record, List<List<UUID>> photoBatches, int photoCount) {

  /**
   * {@code 기록.json}. 행동 번호·이전 해시·해시·내용 지문과 삭제 기록은 넣지 않는다(03 3-1, 불변식 18). 회원 식별값과 멱등 키 같은 서버 내부 값도
   * 넣지 않는다.
   *
   * @param format 파일 형식 이름과 판
   * @param exportedAt 만든 시각
   * @param notice 화면 문구와 같은 안내(03 6-3 "서비스에 남긴 기록의 사본")
   * @param mySide 내려받은 사람의 측
   * @param roomStatus 내려받을 때의 호실 상태
   * @param actions 내가 볼 수 있는 행동 전체. 시각 순, 같은 시각이면 남긴 순
   * @param photos 그 행동들에 붙은 사진. 행동 순, 같은 행동 안에서는 표시 순서
   * @param pendingCorrections 같이 확인하기 전인 고친 내용(기다림·거절·미확인). 기록은 도장 찍힌 모습이 기준이라 따로 상태와 함께 담는다(03 G
   *     "링크 열람과 내려받기"). 만든 순
   */
  public record RecordFile(
      String format,
      Instant exportedAt,
      String notice,
      PartySide mySide,
      RoomStatus roomStatus,
      List<RecordAction> actions,
      List<RecordPhoto> photos,
      List<PendingCorrection> pendingCorrections) {}

  /**
   * 확인 전 고친 내용 하나. 공유를 그만둔 뒤에는 그 시각까지 고친 것과 내가 고친 것만, 응답도 그 시각까지의 응답과 내 응답 중 마지막으로 담는다(03 6-6 9번,
   * 수리 건 상세와 같은 기준).
   *
   * @param target 고친 기록. 입주일이면(호실 기록 자체) null
   * @param field 고친 칸
   * @param newValue 새 값
   * @param requestedBy 고친 측
   * @param status {@code WAITING}(기다림)·{@code REJECTED}(보류·이견)·{@code UNCONFIRMED}(미확인)
   * @param answer 상대의 응답({@code PENDING}·{@code NEED_MORE}·{@code DISPUTE} 등)
   * @param answerReason 보류·이견의 사유
   * @param answeredAt 마지막 응답 시각. 없으면 null
   */
  public record PendingCorrection(
      UUID id,
      Target target,
      String field,
      Object newValue,
      PartySide requestedBy,
      String reason,
      Instant createdAt,
      CorrectionStatus status,
      AckState answer,
      String answerReason,
      Instant answeredAt) {}

  /**
   * 행동 한 줄.
   *
   * @param id 행동 ID(UUID라 건수가 드러나지 않는다)
   * @param at 서버 시각
   * @param type 행동 종류(05 2-3)
   * @param side 남긴 측. 서버·운영 행동이면 null
   * @param target 대상. 호실 기록 자체가 대상이면 null
   * @param reason 사유
   * @param payload 행동 내용. 사진 지문은 {@code photos}로 옮겨 여기서 뺀다
   * @param photos 이 행동으로 붙인 사진
   */
  public record RecordAction(
      UUID id,
      Instant at,
      ActionType type,
      PartySide side,
      Target target,
      String reason,
      Map<String, Object> payload,
      List<ActionPhoto> photos) {}

  /** 행동·사진의 대상. */
  public record Target(TargetKind kind, UUID id) {}

  /**
   * 행동에 붙은 사진 한 장.
   *
   * @param sha256 올릴 때 저장한 원본 지문값(64자 소문자 hex, {@code shasum -a 256} 결과와 같음, 04 "지문값")
   * @param file ZIP 안의 파일 경로. 지운 사진이면 null
   */
  public record ActionPhoto(UUID photoId, String sha256, String file) {}

  /**
   * 사진 한 장.
   *
   * @param file ZIP 안의 파일 경로. 지운 사진이면 null(파일 대신 지운 사실과 지문값만 남는다, 03 6-1)
   * @param sha256 원본 지문값
   * @param uploadedBy 올린 측
   * @param target 사진을 붙인 행동의 대상
   * @param createdAt 사진을 붙인 행동의 시각
   * @param erased 지운 사진이면 흔적, 아니면 null(불변식 16)
   */
  public record RecordPhoto(
      UUID photoId,
      String file,
      String sha256,
      PartySide uploadedBy,
      Target target,
      Instant createdAt,
      Erased erased) {}

  /**
   * 지운 사진의 흔적(불변식 16). 회원 화면·링크의 {@code ErasedPhoto}와 같은 모양이라 세 곳이 같은 문구를 쓴다(#691).
   *
   * @param side 지운 측. {@code THIRD_PARTY}면 측을 보이지 않으므로 null
   * @param at 지운 시각
   * @param reason 지운 사유
   */
  public record Erased(PartySide side, Instant at, EraseReason reason) {
    public Erased {
      if (reason == EraseReason.THIRD_PARTY) {
        side = null;
      }
    }
  }

  /**
   * 지운 사유. 값은 {@code photo_visibility.erase_reason}(05 2-8)과 같다. {@code 기록.json} 모양이라 사진 창구의 값과 따로
   * 둔다. {@code PRIVACY}·{@code THIRD_PARTY}는 {@code ERASE_PHOTO} 행동 주체로, 행동이 없는 {@code
   * WITHDRAWAL}(탈퇴로 지운 지불 증빙, KEEP-4b)은 사진 창구({@code WithdrawalErasedPhotos})가 준 공개 상태로 정한다.
   */
  public enum EraseReason {
    /** 올린 사람이 개인정보 때문에 지움(06 PHO-5). */
    PRIVACY,
    /** 탈퇴로 지움(05 2-10). */
    WITHDRAWAL,
    /** 사진 속 다른 사람의 요청을 운영 명령으로 처리함(06 PHO-7). */
    THIRD_PARTY
  }
}
