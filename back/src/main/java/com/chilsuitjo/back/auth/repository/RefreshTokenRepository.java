package com.chilsuitjo.back.auth.repository;

import com.chilsuitjo.back.auth.entity.RefreshToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

  /**
   * 묶음 잠금: 트랜잭션이 끝날 때 풀린다. 재발급·재사용 폐기·로그아웃은 이 잠금을 먼저 잡고 토큰 행을 잠근다(묶음 → 행). 그래서 묶음을 폐기하는 UPDATE는 같은
   * 묶음에서 진행 중인 재발급이 커밋한 뒤에 시작해 새로 만든 토큰까지 본다.
   */
  @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(:key)", nativeQuery = true)
  Integer lockFamily(@Param("key") long key);

  /** 묶음 잠금을 잡기 전에 묶음 ID만 읽는다. 행은 잠그지 않는다. */
  @Query("SELECT t.familyId FROM RefreshToken t WHERE t.tokenHash = :hash")
  Optional<UUID> findFamilyIdByTokenHash(@Param("hash") String hash);

  /**
   * 해시로 찾고 그 행을 잠근다({@code SELECT … FOR UPDATE}). 묶음 잠금({@link #lockFamily}) 뒤에 부른다. 먼저 온 요청만 교체하고
   * 뒤의 요청은 교체된 뒤의 행을 본다(06 ACC-2b).
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT t FROM RefreshToken t WHERE t.tokenHash = :hash")
  Optional<RefreshToken> findByTokenHashForUpdate(@Param("hash") String hash);

  /** 그 회원의 아직 폐기되지 않은 토큰이 있는 묶음들(ID 순). 행은 잠그지 않는다. 폐기는 묶음마다 잠금을 잡고 {@link #revokeFamily}로 한다. */
  @Query(
      "SELECT DISTINCT t.familyId FROM RefreshToken t"
          + " WHERE t.memberId = :memberId AND t.revokedAt IS NULL ORDER BY t.familyId")
  List<UUID> findActiveFamilyIds(@Param("memberId") UUID memberId);

  /** 그 회원의 한 묶음에서 아직 폐기되지 않은 토큰을 모두 폐기한다. 바꾼 줄 수를 돌려준다. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "UPDATE RefreshToken t SET t.revokedAt = :now, t.version = t.version + 1"
          + " WHERE t.memberId = :memberId AND t.familyId = :familyId AND t.revokedAt IS NULL")
  int revokeFamily(
      @Param("memberId") UUID memberId,
      @Param("familyId") UUID familyId,
      @Param("now") Instant now);

  /**
   * 지울 토큰 행을 만료가 이른 것부터 {@code limit}줄까지 잠그고 ID를 돌려준다(정리, 05 {@code refresh_token}). 다른 작업자나 같은
   * 토큰으로 온 재발급이 잠근 줄은 건너뛴다({@code SKIP LOCKED}). 지울 행: 만료된 행, 그리고 탈퇴한 회원의 행(만료 전이어도). 탈퇴는 그 회원의 행을
   * 바로 지우지만(#775), 그 전 판에 탈퇴했거나 배포 전환 중 이전 판 앱이 처리한 탈퇴는 폐기만 해서 남으므로 여기서 따라잡는다. 그 밖에 폐기만 되고 만료 전인 행은
   * 재사용 감지가 읽으므로 고르지 않는다.
   */
  @Query(
      value =
          """
          SELECT t.id FROM state.refresh_token t
          WHERE t.expires_at <= :now
             OR EXISTS (SELECT 1 FROM state.member m WHERE m.id = t.member_id AND m.status = 'WITHDRAWN')
          ORDER BY t.expires_at, t.id
          LIMIT :limit
          FOR UPDATE SKIP LOCKED
          """,
      nativeQuery = true)
  List<UUID> lockExpired(@Param("now") Instant now, @Param("limit") int limit);

  /**
   * 이 행들을 {@code replaced_by_id}로 가리키는 행의 {@code [id, replaced_by_id]}. 가리키는 행이 남아 있으면 FK 때문에 가리켜지는
   * 행을 지울 수 없다.
   */
  @Query(
      value = "SELECT id, replaced_by_id FROM state.refresh_token WHERE replaced_by_id IN (:ids)",
      nativeQuery = true)
  List<Object[]> findReferrers(@Param("ids") Collection<UUID> ids);

  /**
   * 그 회원의 모든 묶음(폐기된 것 포함, ID 순). 행은 잠그지 않는다. 탈퇴 삭제({@link #deleteAllOfMember}) 전에 묶음 잠금을 잡는 데 쓴다.
   */
  @Query(
      "SELECT DISTINCT t.familyId FROM RefreshToken t WHERE t.memberId = :memberId"
          + " ORDER BY t.familyId")
  List<UUID> findFamilyIds(@Param("memberId") UUID memberId);

  /**
   * 그 회원의 리프레시 토큰 행을 모두 지운다(탈퇴, #775). 한 문장이라 같은 회원 안의 {@code replaced_by_id} 자기 참조는 문장 끝에 함께 맞는다.
   * 지운 줄 수.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(value = "DELETE FROM state.refresh_token WHERE member_id = :memberId", nativeQuery = true)
  int deleteAllOfMember(@Param("memberId") UUID memberId);

  /** 이 ID의 행을 지운다. 지운 줄 수. */
  @Modifying
  @Query(value = "DELETE FROM state.refresh_token WHERE id IN (:ids)", nativeQuery = true)
  int deleteByIds(@Param("ids") Collection<UUID> ids);
}
