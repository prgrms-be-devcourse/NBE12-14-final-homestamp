package com.chilsuitjo.back.respond.service;

import com.chilsuitjo.back.notification.dto.InAppNotificationView;
import com.chilsuitjo.back.notification.service.InAppNotificationService;
import com.chilsuitjo.back.room.dto.MemberRoom;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림 목록(06 4-2 {@code GET /api/me/notifications}, NOTI-7)에 상위 기록({@code parent})을 채운다(#801). 알림 줄은
 * {@code notification}이 주고, 상위 기록은 홈 "내가 답할 것"과 같은 {@link RequestParents}로 정한다. 그래서 같은 요청을 홈에서 눌러도
 * 알림에서 눌러도 같은 수리 상세로 간다.
 *
 * <p>상위 기록은 지금 내가 당사자인 호실이고 공유 중단 제한이 없는 호실에서만 찾는다. 홈과 달리 정산 완료·합류 전 기록 호실도 찾는다: 홈은 답할 것만 담아 그 호실을
 * 빼지만, 알림은 만료 전까지 남고 그 수리 상세는 읽기 전용으로 열린다. 제한이 살아 있으면(누가 그만뒀든) 비워 두어 지금처럼 경과로 간다(홈은 그 호실 요청을 거주 종료
 * 요청만 담음). 대상이 지워졌으면 비어 있다. 읽음·열람·응답은 바꾸지 않는다(읽기만 함).
 */
@Service
@RequiredArgsConstructor
public class NotificationListService {

  private final InAppNotificationService notifications;
  private final RoomQueryService roomQuery;
  private final RequestParents parents;

  // 호실 목록과 상위 기록을 한 시점으로 읽는다(홈과 같음). 호실을 읽은 뒤 탈퇴가 커밋돼도 repair의 당사자 확인이 NOT_FOUND로 목록 전체를
  // 실패시키지 않게 한다
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<InAppNotificationView> list(UUID memberId) {
    List<InAppNotificationView> lines = notifications.list(memberId);
    if (lines.stream().noneMatch(NotificationListService::needsParent)) {
      return lines;
    }
    Map<UUID, MemberRoom> rooms =
        roomQuery.roomsOf(memberId).stream()
            .collect(Collectors.toMap(MemberRoom::roomRecordId, Function.identity()));
    return lines.stream()
        .map(line ->
            needsParent(line) ? withParent(line, rooms.get(line.roomRecordId()), memberId) : line)
        .toList();
  }

  private static boolean needsParent(InAppNotificationView line) {
    return line.roomRecordId() != null && RequestParents.applies(line.target());
  }

  private InAppNotificationView withParent(
      InAppNotificationView line, MemberRoom room, UUID memberId) {
    if (room == null || room.sharingStopped()) {
      return line;
    }
    return line.withParent(parents.of(room.roomRecordId(), memberId, line.target()));
  }
}
