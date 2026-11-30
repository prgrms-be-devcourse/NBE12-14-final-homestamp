package com.chilsuitjo.back.member.repository;

import com.chilsuitjo.back.member.entity.Member;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, UUID> {

  /**
   * 대소문자를 가리지 않고 같은 이메일의 회원이 있는지 본다({@code ux_member_email_lower}와 같은 {@code lower(email)},
   * decisions 2026-11-13). 탈퇴한 회원은 이메일이 null이라 걸리지 않는다.
   */
  @Query(
      value = "SELECT EXISTS (SELECT 1 FROM state.member WHERE lower(email) = lower(:email))",
      nativeQuery = true)
  boolean existsByEmailIgnoringCase(@Param("email") String email);

  /**
   * 대소문자를 가리지 않고 이 이메일의 회원을 찾는다(로그인, 06 ACC-2). {@code ux_member_email_lower}라 많아야 하나다. 탈퇴한 회원은
   * 이메일이 null이라 걸리지 않는다.
   *
   * <p>열은 {@link Member}가 매핑하는 것을 이름으로 모두 적는다({@code SELECT *} 금지, #625). 같은 연결에서 몇 번 쓰면 PgJDBC가 서버
   * 준비문으로 바꾸는데, {@code *}이면 Migration이 열을 더한 뒤 결과 모양이 달라져 이미 떠 있는 앱의 로그인이 {@code cached plan must
   * not change result type}으로 한 번 실패한다. 엔티티에 칸을 더하면 여기에도 더한다(빠지면 Hibernate가 읽기에 실패).
   */
  @Query(
      value =
          """
          SELECT id, email, password_hash, display_name, phone, phone_hmac, phone_verified_at,
                 sms_enabled, status, withdrawn_at, created_at, version
          FROM state.member WHERE lower(email) = lower(:email)
          """,
      nativeQuery = true)
  Optional<Member> findByEmailIgnoringCase(@Param("email") String email);

  /**
   * 활동 중인 회원의 지금 비밀번호 해시를 읽고 그 행을 공유 잠금한다({@code FOR SHARE}, 트랜잭션이 끝날 때 풀림). 로그인이 토큰을 주는 트랜잭션에서
   * 부른다(#262). 비밀번호 변경·재설정의 {@code UPDATE}와는 서로 기다리고, 로그인끼리는 기다리지 않는다. 탈퇴했거나 없으면 비어 있다.
   */
  @Query(
      value =
          "SELECT password_hash FROM state.member WHERE id = :id AND status = 'ACTIVE' FOR SHARE",
      nativeQuery = true)
  Optional<String> lockPasswordHashForShare(@Param("id") UUID id);

  /**
   * 활동 중인 회원이면 그 행을 공유 잠금하고 ID를 돌려준다({@code FOR SHARE}). 탈퇴의 쓰기 잠금과 서로 기다린다. 탈퇴했거나 없으면 비어 있다(#424,
   * #432와 같은 이름·모양·SQL).
   */
  @Query(
      value = "SELECT id FROM state.member WHERE id = :id AND status = 'ACTIVE' FOR SHARE",
      nativeQuery = true)
  Optional<UUID> lockActiveForShare(@Param("id") UUID id);

  /**
   * 회원 행을 쓰기 잠금하고 읽는다({@code FOR UPDATE}, 트랜잭션이 끝날 때 풀림). 같은 회원의 약관 다시 확인이 동시에 와도 확인 기록이 두 줄이 되지 않게
   * 다시 확인 트랜잭션에서 부른다(CONS-4). 탈퇴 확인 기록 삭제 함수({@code record.purge_member_acknowledgements})도 같은 행을
   * 잠근다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT m FROM Member m WHERE m.id = :id")
  Optional<Member> lockById(@Param("id") UUID id);

  /**
   * 활동 중인 회원의 알린 처리방침 판이 {@code version}과 다를 때만 그 판으로 바꾼다(CONS-4c, #332). 1줄이면 이 트랜잭션이 알릴 차례다. 같은
   * 회원의 요청이 동시에 와도 뒤의 요청은 행 잠금을 기다린 뒤 조건에서 걸려 0줄이다. 이 칸은 엔티티에 두지 않아 다른 업무의 UPDATE가 되돌리지 않는다({@code
   * version}도 올리지 않음).
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          UPDATE state.member SET privacy_policy_notified_version = :version
          WHERE id = :id AND status = 'ACTIVE' AND privacy_policy_notified_version IS DISTINCT FROM :version
          """,
      nativeQuery = true)
  int markPrivacyPolicyNotified(@Param("id") UUID id, @Param("version") String version);

  /** 가입한 회원의 알린 처리방침 판을 지금 판으로 적는다. 가입 화면이 지금 처리방침을 보여 주므로 따로 알리지 않는다(CONS-4c). */
  @Modifying(flushAutomatically = true)
  @Query(
      value = "UPDATE state.member SET privacy_policy_notified_version = :version WHERE id = :id",
      nativeQuery = true)
  int recordPrivacyPolicySeenAtSignup(@Param("id") UUID id, @Param("version") String version);

  /**
   * 탈퇴한 회원의 약관·처리 안내·14세 확인 기록을 지우고 지운 개수를 돌려준다(06 KEEP-4f, 05 0장 "탈퇴 전용 삭제 경로"). V1 함수 {@code
   * record.purge_member_acknowledgements}가 회원 행을 잠그고 {@code WITHDRAWN}을 확인한 뒤 확인 기록마다 삭제 기록과 {@code
   * AUDIT_WRITE} 아웃박스를 남긴다. 회원 가림을 {@code flush}한 같은 트랜잭션에서 부른다(실패하면 탈퇴 전체가 되돌아감).
   *
   * @param at 삭제 기록 시각(부르는 서비스의 {@code Clock})
   */
  @Query(value = "SELECT record.purge_member_acknowledgements(:id, :at)", nativeQuery = true)
  int purgeAcknowledgements(@Param("id") UUID id, @Param("at") Instant at);

  /** 이 번호를 인증한 회원({@code ux_member_phone}이라 많아야 하나). */
  Optional<Member> findByPhone(String phone);

  /** 번호는 있는데 번호 HMAC이 비어 있는 회원 행(#462 채우기). {@code afterId}보다 큰 ID부터 ID 순으로 {@code limit}개. */
  @Query(
      value =
          """
          SELECT id, phone FROM state.member
          WHERE phone IS NOT NULL AND phone_hmac IS NULL AND id > :afterId
          ORDER BY id LIMIT :limit
          """,
      nativeQuery = true)
  List<PhoneRow> findPhonesWithoutHmac(@Param("afterId") UUID afterId, @Param("limit") int limit);

  /** 채울 행의 ID와 그때 읽은 번호(네이티브 쿼리 결과 모양. 밖으로는 {@code member/dto}의 {@code PhoneToFill}로 낸다). */
  interface PhoneRow {
    UUID getId();

    String getPhone();
  }

  /**
   * 그 행의 번호가 읽은 때와 같고 HMAC이 아직 비어 있을 때만 채운다(#462). 그사이 번호가 바뀌었거나(해제·탈퇴) 누가 먼저 채웠으면 0줄이다. {@code
   * version}은 올리지 않는다: 채우기 전에 이 행을 읽은 트랜잭션이 행 전체를 다시 쓰면 HMAC이 다시 비지만, 다음 채우기가 다시 채운다(사용자 요청이 버전 충돌로
   * 실패하지 않게).
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          UPDATE state.member SET phone_hmac = :phoneHmac
          WHERE id = :id AND phone = :phone AND phone_hmac IS NULL
          """,
      nativeQuery = true)
  int fillPhoneHmac(
      @Param("id") UUID id, @Param("phone") String phone, @Param("phoneHmac") String phoneHmac);

  /** 이 번호 HMAC으로 인증한 활동 회원이 있는가(#83 Q2). 탈퇴하면 번호와 HMAC을 지우므로 걸리지 않는다. */
  @Query(
      value =
          """
          SELECT EXISTS (SELECT 1 FROM state.member
                         WHERE phone_hmac = :phoneHmac AND status = 'ACTIVE')
          """,
      nativeQuery = true)
  boolean existsActiveByPhoneHmac(@Param("phoneHmac") String phoneHmac);

  /** 번호는 있는데 번호 HMAC이 아직 비어 있는 행이 있는가(#462, 채우기 전·이전 앱이 쓴 행). */
  @Query(
      value =
          "SELECT EXISTS (SELECT 1 FROM state.member WHERE phone IS NOT NULL AND phone_hmac IS NULL)",
      nativeQuery = true)
  boolean existsPhoneWithoutHmac();
}
