package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.global.error.BusinessException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/**
 * 이 HTTP 요청 안에서 트랜잭션 전에 준비한 사진 파일(#275). {@link PhotoService#prepare}가 적고, 같은 요청의 {@code
 * StateStore.save} 안에서 {@link PhotoService#attach}가 꺼낸다. 요청이 끝나면 Spring이 버리므로, 행동이 거절돼 꺼내지 않은 결과가
 * 다음 요청에 남지 않는다.
 *
 * <p>업로드 표 목록을 그대로 열쇠로 쓴다. {@code attach}는 같은 목록으로 부르므로 같은 결과를 찾는다.
 */
@Component
@RequestScope
class PreparedPhotoFiles {

  /** 준비 결과. 통과했거나, 거절할 예외를 적어 뒀거나. 거절은 {@code attach}가 지금과 같은 순서로 던진다. */
  sealed interface Result {}

  /** 검사·확인 줄·복사를 마친 사진들(업로드 표 순서). */
  record Ready(List<JpaPhotoService.Checked> photos) implements Result {}

  /** 준비하다 거절된 것. 표 오류·파일 검사 실패 등 목록에서 가장 앞 사진의 거절이다. */
  record Rejected(BusinessException rejection) implements Result {}

  private final Map<List<String>, Result> byTickets = new HashMap<>();

  void remember(List<String> uploadTickets, Result result) {
    byTickets.put(List.copyOf(uploadTickets), result);
  }

  /** 꺼내고 지운다. 같은 표 목록은 한 번만 붙인다. */
  Optional<Result> take(List<String> uploadTickets) {
    return Optional.ofNullable(byTickets.remove(uploadTickets));
  }
}
