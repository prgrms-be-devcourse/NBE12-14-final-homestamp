package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.AwaitingConfirm;
import java.util.List;
import java.util.UUID;

/**
 * 호실에서 상대의 확인을 기다리는 점검을 읽는 포트(#370 A-7, #317, #459). notification이 두고 inspection(A)이 구현한다.
 * notification은 다른 도메인을 부르지 않아서 이렇게 받는다({@link CounterpartReader}와 같은 방식).
 *
 * <p>호실 기록 행을 잠근 뒤 같은 트랜잭션에서 부른다. 확인 요청 상태인 점검과, 상대 없음으로 혼자 잠근 점검(잠금 이유 {@code SOLO}, 혼자 진행 이유
 * {@code NO_COUNTERPART})을 준다. 혼자 잠근 점검은 상대가 나중에 오면 확인받지 못한 항목에 새 확인 요청을 연다(03 1-1 "상대가 나중에 오면",
 * #392). 잠금과 판은 그대로다. 그 밖의 점검(작성 중·항목 응답으로 잠김·탈퇴나 공유 중단으로 혼자 잠김·답을 받은 점검 등)은 주지 않는다. 답을 받은 점검을 주면 그
 * 요청은 이미 닫혀 있어 새 확인 요청이 하나 더 열린다. 없으면 빈 목록이고, 읽지 못하면 예외를 그대로 올린다(빈 목록으로 바꾸지 않음). 초대 거절({@code
 * INVITE_REJECTED})로 혼자 잠근 점검은 그 혼자 진행 이유가 생긴 뒤 더한다(#436).
 */
public interface InspectionsAwaitingConfirm {

  List<AwaitingConfirm> of(UUID roomRecordId);
}
