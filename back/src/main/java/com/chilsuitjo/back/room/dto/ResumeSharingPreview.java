package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.room.rule.ResumePreview;
import java.time.Instant;

/**
 * 다시 공유 미리보기(03 B "다시 공유하기"·6-2 "다시 공유할 때", 06 CONS-3h). 화면 문구는 화면이 만든다("그만둔 동안 남긴 새 하자 1건, 진행 상황
 * 2건, 사진 3장이 보여요", 정산 완료 뒤면 "기록을 서로 볼 수만 있어요…"). 세는 법은 {@link ResumePreview}.
 *
 * @param since 내가 공유를 그만둔 시각
 * @param newRepairCases 그만둔 동안 등록한 새 하자
 * @param progressNotes 그만둔 동안 남긴 진행 상황
 * @param photos 그만둔 동안 붙인 사진 가운데 지금 지워지지 않은 것
 * @param recordCount 다시 공유 요청에 그대로 돌려보내는 값. 다르면 {@code VERSION_CONFLICT}이고 미리보기를 다시 보여 준다
 * @param settled 정산 완료 뒤인지(다시 공유해도 보기만 함, CONS-3i)
 */
public record ResumeSharingPreview(
    Instant since,
    int newRepairCases,
    int progressNotes,
    int photos,
    int recordCount,
    boolean settled) {

  public static ResumeSharingPreview of(ResumePreview counts, boolean settled) {
    return new ResumeSharingPreview(
        counts.since(),
        counts.newRepairCases(),
        counts.progressNotes(),
        counts.photos(),
        counts.recordCount(),
        settled);
  }
}
