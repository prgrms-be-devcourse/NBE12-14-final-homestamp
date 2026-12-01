package com.chilsuitjo.back.correction.dto;

import com.chilsuitjo.back.action.dto.DigestInput;
import java.util.UUID;

/** 새로 만든 판. {@code digest}는 그 판의 지문 재료라 행동 기록({@code content_digest})에 그대로 넘긴다. */
public record AppliedVersion(UUID versionId, int no, DigestInput digest) {

  /** 지불 고치기 행동에 남기는 결과 판 번호. 사용자가 본 판 번호와 구별한다. */
  public static final String APPLIED_VERSION_NO = "appliedVersionNo";
}
