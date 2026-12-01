package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.auth.dto.IssuedTokens;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.security.ConditionalOnLoginTokenKeys;
import com.chilsuitjo.back.member.service.PrivacyPolicyNotices;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 재발급({@code POST /api/auth/refresh}). 토큰 규칙은 {@link AuthTokenService#refresh}가 원본이다. 재발급 트랜잭션이 커밋된
 * 뒤 처리방침 변경 알림을 확인한다(06 CONS-4c, decisions 2026-11-29). 알림이 실패해도 재발급은 성공하고, 재발급이 실패하면(재사용·만료 등)
 * 확인하지 않는다.
 */
@Service
@ConditionalOnLoginTokenKeys
@RequiredArgsConstructor
public class TokenRefreshService {

  private final AuthTokenService tokens;
  private final PrivacyPolicyNotices privacyPolicyNotices;

  /**
   * @throws BusinessException {@link AuthTokenService#refresh}와 같음
   */
  public IssuedTokens refresh(String refreshToken) {
    IssuedTokens issued = tokens.refresh(refreshToken);
    privacyPolicyNotices.notifyIfChanged(issued.memberId());
    return issued;
  }
}
