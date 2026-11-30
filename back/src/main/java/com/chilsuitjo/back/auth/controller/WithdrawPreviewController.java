package com.chilsuitjo.back.auth.controller;

import com.chilsuitjo.back.auth.dto.WithdrawPreview;
import com.chilsuitjo.back.auth.service.WithdrawPreviewService;
import com.chilsuitjo.back.global.security.LoginMember;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 탈퇴 전 안내 API(06 4-1 {@code GET /api/me/withdraw-preview}, KEEP-4e). 로그인한 회원만 부른다. */
@RestController
@RequiredArgsConstructor
public class WithdrawPreviewController {

  private final WithdrawPreviewService previews;

  /** 200과 영향받는 호실 수. 로그인하지 않았거나 탈퇴한 회원이면 {@code LOGIN_REQUIRED}(401). */
  @GetMapping("/api/me/withdraw-preview")
  public WithdrawPreview preview(@LoginMember UUID memberId) {
    return previews.preview(memberId);
  }
}
