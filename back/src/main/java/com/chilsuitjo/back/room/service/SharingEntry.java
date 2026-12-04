package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.room.rule.PartyStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 공유 그만두기·다시 공유 입구 스위치({@code app.sharing.entry.enabled}, #314 A 7333286107·D 7333479951). 기본값과
 * prod는 꺼짐, local·test는 켜짐이다. prod에서 켜는 것은 #314 활성화 조건(D 7316791941 다섯 단계)이 모두 끝난 뒤 별도 승인으로 한다.
 *
 * <p>꺼져 있으면 <b>새 그만두기만</b> 막는다: 버튼({@code stop-sharing})을 주지 않고 API는 없는 것처럼 {@code NOT_FOUND}다. 지금
 * {@code SHARING_STOPPED}인 자리의 미리보기·다시 공유는 열어 둔다(켠 뒤 급히 꺼도 이미 그만둔 사람이 되돌아갈 길). 그만둔 자리가 아니면 다시 공유 쪽도
 * {@code NOT_FOUND}다. 버튼({@code availableActions})과 API 거절은 같은 {@link #allows} 하나로 정한다.
 */
@Component
public class SharingEntry {

  private final boolean enabled;

  public SharingEntry(@Value("${app.sharing.entry.enabled:false}") boolean enabled) {
    this.enabled = enabled;
  }

  /**
   * 이 입구가 지금 열려 있나.
   *
   * @param type {@code STOP_SHARING} 또는 {@code RESUME_SHARING}(미리보기 포함)
   * @param myStatus 행동하는 회원의 지금 자리 상태(그만두기는 보지 않으므로 null이어도 됨)
   */
  public static boolean allows(boolean enabled, ActionType type, PartyStatus myStatus) {
    if (enabled) {
      return true;
    }
    return type == ActionType.RESUME_SHARING && myStatus == PartyStatus.SHARING_STOPPED;
  }

  public boolean opens(ActionType type, PartyStatus myStatus) {
    return allows(enabled, type, myStatus);
  }

  /** 닫혀 있으면 입구가 없는 것처럼 {@code NOT_FOUND}. */
  public void require(ActionType type, PartyStatus myStatus) {
    if (!opens(type, myStatus)) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }
}
