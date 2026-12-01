package com.chilsuitjo.back.room.controller;

import com.chilsuitjo.back.global.response.CursorPage;
import com.chilsuitjo.back.global.security.LoginMember;
import com.chilsuitjo.back.room.dto.SharingHistory;
import com.chilsuitjo.back.room.service.RoomViewService;
import com.chilsuitjo.back.room.service.SharingHistoryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 설정 공유 내역(06 4-2 {@code GET /api/me/sharing}, S-18, CONS-2·3). 읽기 전용이다(#747). */
@RestController
@RequiredArgsConstructor
public class SharingHistoryController {

  private final SharingHistoryService history;

  /** 내가 공유 동의를 남긴 호실과 내 동의·그만두기·다시 공유 이력. 커서 방식, 새 호실부터(06 4-0 "목록"). */
  @GetMapping("/api/me/sharing")
  public CursorPage<SharingHistory> list(
      @LoginMember UUID memberId,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "" + RoomViewService.DEFAULT_SIZE) int size) {
    return history.list(memberId, cursor, size);
  }
}
