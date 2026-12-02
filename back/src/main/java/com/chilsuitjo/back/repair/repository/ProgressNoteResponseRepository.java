package com.chilsuitjo.back.repair.repository;

import com.chilsuitjo.back.repair.entity.ProgressNoteResponse;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** 상황 변화 응답({@code state.progress_note_response}, C). 진행 상황 하나에 지금 답 하나. repair 안에서만 쓴다. */
public interface ProgressNoteResponseRepository extends JpaRepository<ProgressNoteResponse, UUID> {

  Optional<ProgressNoteResponse> findByProgressNoteId(UUID progressNoteId);

  /** 여러 진행 상황의 지금 답(수리 건 상세가 한 번에 읽는다, #836). */
  List<ProgressNoteResponse> findByProgressNoteIdIn(Collection<UUID> progressNoteIds);
}
