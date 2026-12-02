package com.chilsuitjo.back.settlement.repository;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.settlement.entity.SettlementTransfer;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 정산 송금 머리({@code state.settlement_transfer}). settlement 안에서만 쓴다. */
public interface SettlementTransferRepository extends JpaRepository<SettlementTransfer, UUID> {

  /** 그 호실의 송금. 다른 호실의 ID면 비어 있다(ROOM-2a). */
  Optional<SettlementTransfer> findByIdAndRoomRecordId(UUID id, UUID roomRecordId);

  /** 이 송금에 받은 기록이 이미 묶였나(같은 송금에는 받은 기록 하나만, 06 SET-4e). */
  boolean existsBySameAsTransferId(UUID sameAsTransferId);

  /** 정산의 송금, 기록한 순서대로. */
  List<SettlementTransfer> findBySettlementIdOrderByCreatedAtAscIdAsc(UUID settlementId);

  /**
   * 이 호실에서 이 측이 기록했고 응답이 아직 없는({@code PENDING}) 송금 ID, 기록 순서. 상대가 연결·다시 공유할 때 수령 확인 요청을 열 후보다
   * ({@code TransferAwaitingConfirm}, #471). 기록한 측은 송금 머리에 있고 고쳐도 바뀌지 않는다.
   */
  @Query(
      """
      SELECT t.id FROM SettlementTransfer t
      WHERE t.roomRecordId = :roomRecordId
        AND t.response = com.chilsuitjo.back.settlement.rule.TransferResponse.PENDING
        AND t.recordedBySide = :side
      ORDER BY t.createdAt, t.id
      """)
  List<UUID> findPendingIdsRecordedBy(
      @Param("roomRecordId") UUID roomRecordId, @Param("side") PartySide side);

  /** 송금 ID만 받는 API가 잠글 호실을 찾는다. 호실 기록 칸은 바뀌지 않아 잠금 전에 읽어도 된다. */
  @Query("select t.roomRecordId from SettlementTransfer t where t.id = :id")
  Optional<UUID> findRoomRecordIdById(@Param("id") UUID id);
}
