package com.chilsuitjo.back.settlement.repository;

import com.chilsuitjo.back.settlement.entity.SettlementItem;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SettlementItemRepository extends JpaRepository<SettlementItem, UUID> {

  /** 그 정산의 항목(넣은 순서). */
  List<SettlementItem> findBySettlementIdOrderByCreatedAtAscIdAsc(UUID settlementId);

  /** 그 호실에서 그 수리 건에서 온 항목(넣은 순서, 제외된 항목 포함). */
  List<SettlementItem> findByRoomRecordIdAndRepairCaseIdOrderByCreatedAtAscIdAsc(
      UUID roomRecordId, UUID repairCaseId);

  /** 잠그기 전에 호실을 찾는다(항목은 호실이 바뀌지 않음). 없는 항목이면 비어 있다. */
  @Query("select i.roomRecordId from SettlementItem i where i.id = :id")
  Optional<UUID> findRoomRecordIdById(@Param("id") UUID id);
}
