package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.global.common.PartySide;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 호실 정보 고치기 요청(06 4-3 {@code POST /api/rooms/{id}/info}, ROOM-1c, #752). 세 칸 모두 보내고, 검증은 호실
 * 만들기({@link CreateRoomRequest})와 같다. 입주일과 상대 번호는 이 요청으로 고치지 않는다.
 *
 * @param side 이 호실에서 내 쪽(임차인 / 임대인)
 * @param regionCode 법정동 코드 10자리. 코드표에 없거나 고를 수 없는 코드는 서비스가 {@code VALIDATION_FAILED}로 막는다
 * @param alias 호실 별칭
 */
public record EditRoomInfoRequest(
    @NotNull PartySide side,
    @NotNull @Pattern(regexp = "[0-9]{10}") String regionCode,
    @NotBlank @Size(max = 50) String alias) {}
