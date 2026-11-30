package com.chilsuitjo.back.notification.controller;

import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.notification.dto.SentRequestView;
import com.chilsuitjo.back.notification.service.SentRequestService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 보낸 쪽 통지 상태(06 4-9, NOTI-4). */
@RestController
@RequiredArgsConstructor
public class SentRequestController {

  private final SentRequestService sentRequests;

  @GetMapping("/api/rooms/{id}/sent-requests")
  public List<SentRequestView> list(@PathVariable UUID id, @LoginMember UUID memberId) {
    return sentRequests.list(id, memberId);
  }
}
