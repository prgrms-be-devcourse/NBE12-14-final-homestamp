package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.dto.IssuedTokens;
import com.chilsuitjo.back.auth.dto.LoginRequest;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.global.security.ConditionalOnLoginTokenKeys;
import com.chilsuitjo.back.member.dto.LoginCheck;
import com.chilsuitjo.back.member.service.MemberLoginService;
import com.chilsuitjo.back.member.service.PrivacyPolicyNotices;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 이메일·비밀번호 로그인(06 ACC-2, 4-1 {@code POST /api/auth/login}). 회원 확인은 member가, 토큰 발급은 {@link
 * AuthTokenService#issue}가 한다. 로그인할 때마다 새 묶음(기기 하나)이 생긴다.
 *
 * <p>해시 확인은 member가 회원을 짧게 읽은 뒤 트랜잭션·커넥션 없이 끝내고(#833), 토큰을 주는 쓰기 트랜잭션에서 비밀번호가 그대로인지 회원 행을 공유 잠금해 다시
 * 본다({@link MemberLoginService#confirmUnchanged}). 확인과 발급 사이에 비밀번호가 바뀌면 옛 비밀번호로 새 기기가 생기지
 * 않는다(#262). 요청 횟수 제한({@code RATE_LIMITED})은 nginx {@code limit_req}가 맡는다(04 3-2 "요청 제한").
 */
@Service
@ConditionalOnLoginTokenKeys
@RequiredArgsConstructor
public class LoginService {

  private final MemberLoginService members;
  private final AuthTokenService tokens;
  private final TransactionTemplate transaction;
  private final PrivacyPolicyNotices privacyPolicyNotices;
  private final LoginGate gate;

  /**
   * 맞는 회원이면 새 묶음의 토큰을 준다(ACC-2a). 토큰을 준 트랜잭션이 커밋된 뒤 처리방침 변경 알림을 확인한다(CONS-4c, 실패해도 로그인은 성공).
   *
   * <p>비밀번호 확인은 동시 처리 제한({@link LoginGate}) 안에서 한다. 자리를 기다리는 동안과 확인하는 동안 DB 커넥션을 쥐지 않는다(#833).
   *
   * @throws BusinessException {@code LOGIN_FAILED}(없는 이메일·틀린 비밀번호·탈퇴한 회원, 확인 뒤 비밀번호가 바뀜 모두 같음,
   *     ACC-2d), {@code SERVER_BUSY}(로그인이 몰려 기다리지 않고 거절, 503 + {@code Retry-After})
   */
  public IssuedTokens login(LoginRequest request) {
    LoginCheck check =
        gate.run(() -> members.authenticate(request.email(), request.password()))
            .orElseThrow(() -> new BusinessException(ErrorCode.LOGIN_FAILED));
    IssuedTokens issued = issue(check);
    privacyPolicyNotices.notifyIfChanged(check.memberId());
    return issued;
  }

  /**
   * 로그인의 둘째 단계: 비밀번호가 확인한 그대로인지 본 뒤 토큰을 준다. {@link #login}이 부르고, 테스트가 두 단계 사이에 비밀번호 변경을 끼워 볼 때도
   * 부른다.
   *
   * @throws BusinessException {@code LOGIN_FAILED}(확인 뒤 비밀번호가 바뀌었거나 탈퇴함)
   */
  public IssuedTokens issue(LoginCheck check) {
    return transaction.execute(status -> {
      members.confirmUnchanged(check);
      return tokens.issue(check.memberId());
    });
  }
}
