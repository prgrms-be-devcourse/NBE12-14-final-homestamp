package com.chilsuitjo.back.photo.dto;

import java.time.Instant;
import java.util.UUID;

/** 사진의 현재 링크 공개 상태와 잘못 올린 사진 표시(06 4-5). */
public record PhotoVisibilityResponse(UUID photoId, boolean hiddenOnLink, Instant markedWrongAt) {}
