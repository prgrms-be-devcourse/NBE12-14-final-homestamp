package com.chilsuitjo.back.action.dto;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;

/**
 * 상세 응답에 보이는 보충 한 번(06 4-6·4-7 {@code supplements}, #728). 점검 항목·하자·지불이 같은 모양을 쓴다.
 *
 * @param side 보충한 측(= 기록한 측)
 * @param description 덧붙인 설명. 사진만 보충했으면 null. 사진은 대상의 {@code photos}에 붙는다
 * @param createdAt 보충한 시각(보충 행동 시각과 같음)
 */
public record SupplementView(PartySide side, String description, Instant createdAt) {}
