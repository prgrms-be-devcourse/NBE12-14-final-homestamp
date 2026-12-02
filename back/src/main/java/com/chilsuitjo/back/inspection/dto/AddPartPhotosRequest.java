package com.chilsuitjo.back.inspection.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * 점검 부위 사진 더하기 요청(06 4-7 {@code POST /api/inspections/{id}/part-photos}). 하자가 아니어도 그 부위의 모습을 남기는
 * 사진이다(03 H "부위 사진"). 하자 주장이 없어 상대 확인을 묻지 않고, 퇴거 나란히 보기에 쓰인다.
 *
 * <p>메모는 앞뒤 공백을 자르고, 비었으면 없는 것으로 본다. 메모에 주민등록번호 형태가 있으면 서비스가 {@code RESIDENT_ID_BLOCKED}로 막는다.
 *
 * @param roomPartId 그 호실의 부위. 남의 부위·없는 부위는 {@code NOT_FOUND}, 숨긴 부위·꺼 둔 설비·가전은 {@code
 *     VALIDATION_FAILED}
 * @param description 사진 메모(선택, 최대 2,000자). 행동 payload {@code description}에만 남는다
 * @param uploadTickets 올린 사진의 업로드 표 1~10개(06 4-0 업로드). 목록 위치(0부터)가 사진 번호({@code photoIndex})다
 */
public record AddPartPhotosRequest(
    @NotNull UUID roomPartId,
    @Size(max = 2000) String description,
    @NotEmpty @Size(max = 10) List<@NotBlank String> uploadTickets) {

  public AddPartPhotosRequest {
    description = description == null || description.isBlank() ? null : description.strip();
  }
}
