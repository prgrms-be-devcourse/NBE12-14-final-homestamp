package com.chilsuitjo.back.notification.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.NoticeOpened;
import com.chilsuitjo.back.notification.service.MemberNoticeOpenService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 회원 문자 링크 열기(06 4-1, NOTI-3c, #533). 다시 불러도 같은 답이라 멱등 키를 받지 않는다(알림 읽음과 같음). */
@RestController
@RequiredArgsConstructor
public class MeNoticeController {

  private final MemberNoticeOpenService opens;

  @PostMapping("/api/me/notices/{id}/open")
  public NoticeOpened open(@PathVariable UUID id, @LoginMember UUID memberId) {
    return opens.open(memberId, id);
  }
}
