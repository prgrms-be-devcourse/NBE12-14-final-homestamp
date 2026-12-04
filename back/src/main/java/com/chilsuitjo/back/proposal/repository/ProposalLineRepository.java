package com.chilsuitjo.back.proposal.repository;

import com.chilsuitjo.back.proposal.entity.ProposalLine;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ProposalLineRepository extends JpaRepository<ProposalLine, UUID> {

  /** 이 제안의 줄 금액 합. {@code proposal}에는 합계 칸이 없다(05 2-4). 줄이 없으면(비용 없음 안) 0. */
  @Query("select coalesce(sum(l.amount), 0L) from ProposalLine l where l.proposalId = :proposalId")
  long sumAmount(@Param("proposalId") UUID proposalId);

  /** 이 제안의 줄(만든 순서). 요약({@code ProposalService.brief})에 줄 종류를 싣는다. */
  List<ProposalLine> findByProposalIdOrderByCreatedAtAscIdAsc(UUID proposalId);

  /** 여러 제안의 줄을 한 번에 읽는다. 같은 제안 안에서는 단건 조회와 같은 순서다. */
  List<ProposalLine> findByProposalIdInOrderByCreatedAtAscIdAsc(List<UUID> proposalIds);
}
