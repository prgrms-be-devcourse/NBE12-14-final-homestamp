package com.chilsuitjo.back.room.rule;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.Transitions;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import org.springframework.stereotype.Component;

/**
 * 상대 자리 상태 전이(03 B "당사자 연결", 06 ROOM-4·5, #163). 공유 동의({@code SHARE_CONSENT})는 상태 칸이 없는 행동이라 여기서
 * 다루지 않는다(09 3-1, {@code ActionBatch.record}). 정산 완료·합류 전 기록·공유 중단은 pipeline이 먼저 막는다({@code
 * RoomGate}).
 *
 * <ul>
 *   <li>{@code INVITE}: 호실을 만든 측이, 거주 중에, 비어 있음·번호만 자리에 → 초대됨. 그 밖이면 {@code INVALID_STATE}, 내 인증
 *       번호면 {@code SELF_INVITE}, 수신 거부 목록에 있는 번호면 {@code PHONE_OPTED_OUT}(06 4-3, #163 1-3. 내 번호인지를
 *       먼저 본다)
 *   <li>{@code CHANGE_INVITE_PHONE}(번호 고쳐 다시 초대, 06 4-3 {@code counterpart-phone}, #437): 호실을 만든
 *       측이, 거주 중에, 초대됨·거절됨 자리에 → 새 번호로 초대됨. 그 밖이면 {@code INVALID_STATE}, 내 인증 번호면 {@code
 *       SELF_INVITE}, 수신 거부 목록에 있는 번호면 {@code PHONE_OPTED_OUT}(초대와 같은 순서). 지금 초대 번호와 같은 번호면 입력 오류라
 *       {@code PartyStateStore}가 잠근 뒤 {@code VALIDATION_FAILED}로 먼저 막는다
 *   <li>{@code CONNECT}: 초대됨 자리에 초대 번호와 같은 번호로 인증한 회원이 → 연결됨. 초대됨이 아니면 {@code INVALID_STATE}, 번호가
 *       다르면 {@code PHONE_MISMATCH}, 이 호실의 다른 자리에 이미 있는 회원이면 {@code INVALID_STATE}(한 호실에 한 회원은 한 자리,
 *       불변식 13. 초대한 사람이 나중에 번호를 바꿔 초대 번호와 같아진 경우 등), 보낸 초대 회차가 지금 회차와 다르면 {@code INVALID_STATE}(X →
 *       Y → X로 다시 초대했을 때 예전 초대 화면의 늦은 요청, #437·#370 ①. 자리 상태 다음, 번호보다 먼저 본다). 거주 종료는 보지 않는다: 거주 종료
 *       전에 초대받은 상대는 정산 완료 전까지 연결할 수 있다(정산 완료는 pipeline이 {@code SETTLED}로 막음, decisions 2026-12-02,
 *       #163 3-1). 받은 초대 목록({@code InvitationQueryService})도 같은 기준이다
 *   <li>{@code REJECT_INVITE}("제 집이 아니에요"): 초대됨 자리에 초대받은 사람이 → 거절됨. 03 3장 "제 집이 아니에요"는 초대받은
 *       사람만이라(권한 표 "△ 초대받은 사람") 연결과 같이 번호가 다르면 {@code PHONE_MISMATCH}, 초대됨이 아니거나 이 호실의 다른 자리에 이미 있는
 *       회원이면 {@code INVALID_STATE}다(06 4-3 {@code reject} 오류 칸, #252·#265 리뷰. 호실을 만든 사람의 번호가 나중에 초대
 *       번호와 같아져도 상대 자리를 거절하지 못하게)
 *   <li>{@code STOP_SHARING}(공유 그만두기, 03 B, 06 CONS-3): <b>행동하는 회원 자신의 자리</b>가 연결됨 → 공유 중단. 그 밖이면
 *       {@code INVALID_STATE}. 이미 그만둔 사람은 pipeline이 {@code SHARING_STOPPED}로 먼저 막고, 상대가 탈퇴해 제한이 풀린
 *       뒤(CONS-3p)에는 여기서 {@code INVALID_STATE}다. <b>상대 자리</b>가 보여 줄 상대가 있는 자리(연결됨·공유 중단·초대됨, {@link
 *       #stoppable})일 때만 된다. 초대됨이면 초대할 때 준 동의를 연결 전에 거두고 그 초대 링크는 저장이 닫는다(06 LINK-4a). 비어
 *       있음·번호만·거절됨·탈퇴는 {@code INVALID_STATE}다: 보여 줄 상대가 없어 거둘 동의가 없고, 그만둔 상태는 초대만 막아(03 B) 다시 공유해야
 *       풀리는 뜻 없는 상태가 된다(#698 D 리뷰 6124485747 2번, B 리뷰 6123632099)
 *   <li>{@code RESUME_SHARING}(다시 공유하기, 03 B, 06 CONS-3c·3d): <b>행동하는 회원 자신의 자리</b>가 공유 중단 → 연결됨. 그
 *       밖이면 {@code INVALID_STATE}다. 그래서 상대가 그만뒀고 나는 연결됨인 사람이 부르면 {@code INVALID_STATE}다(CONS-3d).
 *       정산 완료 뒤·내가 그만둔 상태에서도 pipeline이 막지 않는다({@code ActionType}의 {@code AFTER_SETTLED}·{@code
 *       WHILE_SHARING_STOPPED}, CONS-3i). 상대가 탈퇴했어도 {@code INVALID_STATE}다: 함께 볼 상대가 없어 제한이 이미
 *       풀렸고(03 B, CONS-3p), 공유할 상대가 없는 동의({@code SHARE_CONSENT})를 남기지 않는다. 탈퇴한 상대가 있으면 보이는 범위는 내 공유
 *       중단 시각을 보지 않으므로({@code RoomSeats.counterpartCutoffFor}) 막아도 잃는 것이 없다. 위를 지난 뒤 미리보기에서 본 내 기록
 *       수가 지금과 다르면 {@code VERSION_CONFLICT}다(CONS-3h, 다시 미리보기를 보여 줌. 세는 법은 {@link ResumePreview})
 * </ul>
 */
@Component
public class PartyTransitions implements Transitions<PartyState> {

  /** 비어 있음. 요청할 때만 아는 값은 비워 둔다({@link PartyState}: 다시 계산할 때는 검사하지 않음). */
  @Override
  public PartyState initial() {
    return new PartyState(PartyStatus.EMPTY, null, null, null, null);
  }

  @Override
  public PartyState apply(PartyState now, ActionEntry action) {
    return switch (action.type()) {
      case INVITE -> invite(now, invitable(now.status()));
      case CHANGE_INVITE_PHONE -> invite(now, reinvitable(now.status()));
      case CONNECT -> {
        requireInvitee(now);
        yield withStatus(now, PartyStatus.CONNECTED);
      }
      case REJECT_INVITE -> {
        requireInvitee(now);
        yield withStatus(now, PartyStatus.REJECTED);
      }
      case STOP_SHARING -> {
        if (!stoppable(now)) {
          throw invalidState();
        }
        yield withStatus(now, PartyStatus.SHARING_STOPPED);
      }
      case RESUME_SHARING -> {
        if (!resumable(now)) {
          throw invalidState();
        }
        if (Boolean.TRUE.equals(now.previewOutdated())) {
          throw new BusinessException(ErrorCode.VERSION_CONFLICT);
        }
        yield withStatus(now, PartyStatus.CONNECTED);
      }
      default -> throw invalidState();
    };
  }

  /**
   * 다시 공유할 수 있는 자리인가: 내 자리가 공유 중단이고 상대가 탈퇴하지 않았다. 다시 공유 미리보기({@code SharingService.preview})와 실제 다시
   * 공유({@link #apply}), 호실 상세 {@code availableActions}의 {@code resume-sharing}이 이 함수 하나를 쓴다(06 4-0
   * "버튼과 실제 요청은 서버의 같은 함수"). 미리보기 뒤 기록 비교는 따로 본다.
   */
  public static boolean resumable(PartyState now) {
    return now.status() == PartyStatus.SHARING_STOPPED
        && now.counterpartStatus() != PartyStatus.WITHDRAWN;
  }

  /**
   * 공유를 그만둘 수 있나: 내 자리가 연결됨이고, 상대 자리가 보여 줄 상대가 있는 자리(연결됨·공유 중단·초대됨)다. 다시 계산(상대 자리 상태를 모름)이면 상대 자리는
   * 보지 않는다. 실제 그만두기({@link #apply})와 호실 상세 {@code availableActions}의 {@code stop-sharing}이 이 함수 하나를
   * 쓴다.
   */
  public static boolean stoppable(PartyState now) {
    PartyStatus counterpart = now.counterpartStatus();
    return now.status() == PartyStatus.CONNECTED
        && (counterpart == null
            || counterpart == PartyStatus.CONNECTED
            || counterpart == PartyStatus.SHARING_STOPPED
            || counterpart == PartyStatus.INVITED);
  }

  /** 초대와 번호 고쳐 다시 초대: 만든 측·거주 중·대상 자리 → 내 번호 → 수신 거부 순서로 본다. */
  private static PartyState invite(PartyState now, boolean targetSeat) {
    if (Boolean.FALSE.equals(now.byCreatorSide())
        || Boolean.FALSE.equals(now.living())
        || !targetSeat) {
      throw invalidState();
    }
    if (Boolean.TRUE.equals(now.selfInvite())) {
      throw new BusinessException(ErrorCode.SELF_INVITE);
    }
    if (Boolean.TRUE.equals(now.optedOut())) {
      throw new BusinessException(ErrorCode.PHONE_OPTED_OUT);
    }
    return withStatus(now, PartyStatus.INVITED);
  }

  /** 03 B "번호 고치기": 초대됨·거절됨 자리에서만(#437). 번호만 자리는 초대가 번호를 덮어쓴다(decisions 2026-11-27). */
  public static boolean reinvitable(PartyStatus status) {
    return status == PartyStatus.INVITED || status == PartyStatus.REJECTED;
  }

  /** 03 B "상대 초대하기": 비어 있음·번호만 자리에서만. */
  public static boolean invitable(PartyStatus status) {
    return status == PartyStatus.EMPTY || status == PartyStatus.NUMBER_ONLY;
  }

  private static void requireInvitee(PartyState now) {
    if (now.status() != PartyStatus.INVITED || Boolean.FALSE.equals(now.currentInvite())) {
      throw invalidState();
    }
    if (Boolean.FALSE.equals(now.phoneMatches())) {
      throw new BusinessException(ErrorCode.PHONE_MISMATCH);
    }
    if (Boolean.TRUE.equals(now.alreadyInRoom())) {
      throw invalidState();
    }
  }

  private static PartyState withStatus(PartyState now, PartyStatus status) {
    return new PartyState(
        status,
        now.byCreatorSide(),
        now.living(),
        now.selfInvite(),
        now.phoneMatches(),
        now.alreadyInRoom(),
        now.optedOut(),
        now.currentInvite(),
        now.counterpartStatus(),
        now.previewOutdated());
  }

  private static BusinessException invalidState() {
    return new BusinessException(ErrorCode.INVALID_STATE);
  }
}
