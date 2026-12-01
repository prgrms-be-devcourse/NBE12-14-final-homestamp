package com.chilsuitjo.back.action.service;

import com.chilsuitjo.back.action.dto.DigestInput;
import com.chilsuitjo.back.action.rule.ActionType;
import java.util.Optional;
import java.util.UUID;

/**
 * 저장된 판에서 행동의 내용 지문 재료를 다시 만드는 포트(#749, 05 2-3 "실제 내용을 확인할 때는 본문으로 다시 계산"). 체인 검증({@link
 * ActionChainVerifier})이 부르고, 판의 주인 도메인이 구현한다({@code action}은 도메인을 모르므로, 09 3장). 지금은 수리 내용({@code
 * repair_content})만 있다.
 *
 * <p>어느 행동이 어느 판을 지문으로 넣었는지는 그 행동을 쓰는 도메인이 안다(안내서 3-3: 새 판을 만드는 행동은 그 새 판, 본 판에 대고 하는 행동은 {@code
 * seen_version_no}의 판). 그래서 다룰지({@link #handles})도 구현이 행동 종류로 정확히 가른다. 같은 대상이라도 다른 판(보충·진행 상황·원인
 * 설명)을 지문으로 넣은 행동은 다루지 않는다.
 *
 * <p>SELECT만 하고, 부르는 쪽(검증)의 읽기 전용 트랜잭션 안에서 돈다.
 */
public interface ContentDigestSource {

  /** 이 구현이 이 행동의 지문 판을 아는가. 아니면 검증은 "확인 안 함"으로 센다(실패가 아님). */
  boolean handles(Ref action);

  /**
   * 그 행동이 본 판의 지문 재료. {@link #handles}가 참인 행동만 부른다. 판이 없으면(지워졌거나 번호가 틀림) 빈 값이고, 검증은 내용이 다르다고 본다.
   */
  Optional<DigestInput> rebuild(Ref action);

  /**
   * 지문을 다시 만들 때 쓰는 행동의 칸. 저장된 {@code content_digest}가 있는 행동만 온다.
   *
   * @param targetColumn 채운 대상 칸 이름({@code ActionHash.TARGET_COLUMNS}). 호실 자체 대상이면 null
   */
  record Ref(
      UUID roomRecordId,
      long roomSeq,
      ActionType type,
      String targetColumn,
      UUID targetId,
      Integer seenVersionNo) {}
}
