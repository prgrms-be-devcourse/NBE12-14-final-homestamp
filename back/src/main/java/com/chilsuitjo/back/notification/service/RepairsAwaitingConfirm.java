package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.RepairAwaitingConfirm;
import java.util.List;
import java.util.UUID;

/**
 * 초대할 때 받는 자리에 확인 요청을 열 수리 건을 읽는 포트(#370 SV-05, 03 1-1 "상대가 나중에 오면"·1-4 "연결 전 상대" ①). notification이
 * 두고 repair(B)가 구현한다. {@link InspectionsAwaitingConfirm}과 같은 방식이다.
 *
 * <p>호실 기록 행을 잠근 뒤 같은 트랜잭션에서 부른다. 대상과 제외는 repair가 걸러서 준다(#370 SV-05 B 답):
 *
 * <ul>
 *   <li>상대가 없을 때 등록했고 아직 끝나지 않은 건: 하자 확인
 *   <li>상대 없음으로 혼자 끝낸 건: 종료 확인 하나만(하자 확인은 열지 않음)
 *   <li>빼는 것: 상대 탈퇴로 혼자 끝낸 건, 공유 중단 제한이 살아 있을 때, 그 건에 요청이 한 번이라도 있었던 건
 * </ul>
 *
 * <p>없으면 빈 목록이고, 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음).
 */
public interface RepairsAwaitingConfirm {

  List<RepairAwaitingConfirm> of(UUID roomRecordId);
}
