package com.chilsuitjo.back.notification.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.RequestsShown;
import com.chilsuitjo.back.notification.service.RequestsShownService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 확인 카드 목록을 화면이 그렸다(06 4-1, #471·#678). 조회·미리 읽기로는 부르지 않고 실제로 그린 뒤에만 부른다. 다시 불러도 결과가 같다(이미 열람인 통지는
 * 바뀌지 않음, 회원 문자 링크 열기와 같이 멱등 키를 저장하지 않음).
 */
@RestController
@RequiredArgsConstructor
public class RequestsShownController {

  private final RequestsShownService shown;

  @PostMapping("/api/rooms/{id}/requests/shown")
  public RequestsShown.Result shown(
      @PathVariable UUID id, @LoginMember UUID memberId, @RequestBody RequestsShown body) {
    return shown.shown(id, memberId, body);
  }
}
