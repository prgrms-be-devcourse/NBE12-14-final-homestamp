package com.chilsuitjo.back.respond.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.respond.dto.HomeView;
import com.chilsuitjo.back.respond.service.HomeService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 홈 API(06 4-2 {@code GET /api/me/home}, S-03). */
@RestController
@RequiredArgsConstructor
public class HomeController {

  private final HomeService home;

  /** 내가 답할 것·오래 멈춘 건·내 호실 첫 쪽. 회원 토큰이 필요하다. */
  @GetMapping("/api/me/home")
  public HomeView home(@LoginMember UUID memberId) {
    return home.home(memberId);
  }
}
