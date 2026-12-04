package com.chilsuitjo.back.repair.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * 하자 등록 요청(06 4-6 {@code POST /api/rooms/{id}/repair-cases}, REP-1d). 부위·제목·사진은 필수, 설명은 선택이다.
 * 부위·제목이 빠지거나 길면 {@code VALIDATION_FAILED}(400). 제목·설명에 주민등록번호 형태가 있으면 서비스가 {@code
 * RESIDENT_ID_BLOCKED}로 막는다.
 *
 * <p>검사 전에 값을 다듬는다: 제목은 앞뒤 공백을 자르고, 설명은 비었거나 공백뿐이면 없는 것(NULL)으로 본다. 설명 안의 공백·줄바꿈은 그대로 둔다. 사진이 없으면 빈
 * 목록으로 보고, 서비스가 {@code PHOTO_REQUIRED}로 막는다(400 {@code VALIDATION_FAILED}와 문구가 달라서 검증 표시로 막지 않음).
 *
 * <p>알리기(응답 요청·문자)는 아직 받지 않는다(알리기 PR).
 *
 * @param roomPartId 그 호실의 부위. 남의 부위·없는 부위는 {@code NOT_FOUND}, 숨긴 부위는 {@code VALIDATION_FAILED}
 * @param title 제목(V1 {@code repair_content.title} 100자)
 * @param description 설명. 없어도 된다. 최대 2,000자(06 4-6)
 * @param uploadTickets 올린 사진의 업로드 표 1~10개(06 4-0 업로드). 목록 위치(0부터)가 사진 번호({@code photoIndex})다. 10개를
 *     넘으면 {@code VALIDATION_FAILED}
 * @param previousCaseId 재발이면 이전 수리 건(06 REP-5d, 03 상태표 "재발"). 없으면 일반 하자 등록이다. 같은 호실에서 보는 사람에게 보이는
 *     건이 아니면 {@code NOT_FOUND}, 처리 완료(양측)가 아니면 {@code INVALID_STATE}, 부위가 이전 건과 다르면 {@code
 *     VALIDATION_FAILED}(다른 곳은 일반 하자 등록, #918)
 */
public record RegisterRepairRequest(
    @NotNull UUID roomPartId,
    @NotBlank @Size(max = 100) String title,
    @Size(max = 2000) String description,
    @Size(max = 10) List<@NotBlank String> uploadTickets,
    UUID previousCaseId) {

  public RegisterRepairRequest {
    title = title == null ? null : title.strip();
    description = description == null || description.isBlank() ? null : description;
    // List.copyOf는 null 요소에서 검증 전에 터지므로(500) 그대로 두고 @NotBlank가 400으로 막게 한다
    uploadTickets = uploadTickets == null ? List.of() : uploadTickets;
  }
}
