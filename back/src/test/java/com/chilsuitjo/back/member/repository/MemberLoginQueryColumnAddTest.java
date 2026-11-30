package com.chilsuitjo.back.member.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.member.entity.Member;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 로그인 쿼리({@link MemberRepository#findByEmailIgnoringCase})는 Migration이 {@code state.member}에 열을 더한
 * 뒤에도 <b>같은 연결</b>에서 다시 성공한다(#625, #624).
 *
 * <p>PgJDBC는 같은 연결에서 같은 문장을 {@code prepareThreshold}(기본 5)번 넘게 쓰면 서버 준비문으로 바꾼다. 그 뒤 열이 늘면 {@code
 * SELECT *} 문장은 트랜잭션 안에서 {@code cached plan must not change result type}으로 실패하고(자동 커밋이면 드라이버가 다시
 * 준비해 재시도한다), 열을 이름으로 적은 문장은 결과 모양이 같아 그대로 성공한다.
 *
 * <ul>
 *   <li>이 테스트 컨텍스트의 접속 풀만 하나로 줄여 저장소가 열 추가 전후 같은 연결을 쓰게 한다(전역 JDBC 설정은 그대로)
 *   <li>열 추가는 이미 떠 있는 앱 밖에서 도는 Migration처럼 다른 연결로 한다
 *   <li>대조로 고치기 전 {@code SELECT *}를 풀 밖의 연결에서 같은 순서로 돌려 실패하는지 본다. 이 오류는 Hikari가 연결을 버리게 해서 풀의 연결로
 *       돌리면 "같은 연결" 조건이 깨진다
 * </ul>
 *
 * <p>테스트 DB는 JVM 안에서 함께 쓰므로 더한 열은 끝나면 지운다. 지운 열은 결과에 나오지 않아 다른 컨텍스트의 준비문 결과 모양도 원래대로 돌아간다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      // 시작할 때 Flyway가 연결을 둘 쓴다. 이 컨텍스트만 따로 띄우고, 시작한 뒤 풀을 하나로 줄인다(singleConnection)
      "spring.datasource.hikari.maximum-pool-size=2",
      "app.outbox.worker.enabled=false"
    })
@ActiveProfiles("test")
class MemberLoginQueryColumnAddTest {

  /** 서버 준비문으로 바뀌기에 넉넉한 횟수(드라이버 기본 {@code prepareThreshold} 5보다 많이). */
  private static final int WARM_UP = 10;

  /** 이 테스트가 더했다 지우는 열. 다른 테스트·Migration과 겹치지 않는 이름. */
  private static final String ADDED_COLUMN = "test_625_added_column";

  /** 고치기 전 로그인 쿼리(대조). */
  private static final String SELECT_STAR =
      "SELECT * FROM state.member WHERE lower(email) = lower(?)";

  @Autowired private MemberRepository members;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager transactionManager;

  @Value("${spring.datasource.url}")
  private String url;

  @Value("${spring.datasource.username}")
  private String username;

  @Value("${spring.datasource.password}")
  private String password;

  private UUID memberId;
  private String email;

  @BeforeEach
  void singleConnection() {
    HikariDataSource pool = (HikariDataSource) dataSource;
    pool.setMaximumPoolSize(1);
    pool.setMinimumIdle(1);
    pool.getHikariPoolMXBean().softEvictConnections();
  }

  @BeforeEach
  void member() {
    memberId = UUID.randomUUID();
    email = "column-add-" + memberId + "@example.com";
    jdbc.update(
        """
        INSERT INTO state.member (id, email, status, created_at, version)
        VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        memberId,
        email);
  }

  @AfterEach
  void cleanUp() throws SQLException {
    migrate("ALTER TABLE state.member DROP COLUMN IF EXISTS " + ADDED_COLUMN);
    jdbc.update("DELETE FROM state.member WHERE id = ?", memberId);
  }

  @Test
  void 같은_연결에서_열을_더한_뒤에도_로그인_쿼리가_성공한다() throws SQLException {
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    try (Connection control = connect();
        PreparedStatement selectStar = control.prepareStatement(SELECT_STAR)) {
      control.setAutoCommit(false);
      selectStar.setString(1, email);

      int backend = backendPid();
      for (int i = 0; i < WARM_UP; i++) {
        assertThat(login(tx, email.toUpperCase())).map(Member::getId).contains(memberId);
        try (ResultSet rows = selectStar.executeQuery()) {
          assertThat(rows.next()).isTrue();
        }
        control.commit();
      }
      assertThat(serverPrepared("FROM state.member WHERE lower(email) = lower($1)"))
          .as("저장소 쿼리가 서버 준비문이 됨")
          .isPositive();

      migrate("ALTER TABLE state.member ADD COLUMN " + ADDED_COLUMN + " text");

      assertThat(login(tx, email)).map(Member::getId).contains(memberId);
      assertThat(backendPid()).as("열 추가 전후 같은 연결").isEqualTo(backend);

      assertThatThrownBy(selectStar::executeQuery)
          .as("대조: 고치기 전 SELECT *는 같은 순서에서 실패")
          .hasMessageContaining("cached plan must not change result type");
      control.rollback();
    }
  }

  /** 로그인처럼 트랜잭션 안에서 이메일로 회원을 찾는다. */
  private Optional<Member> login(TransactionTemplate tx, String email) {
    return tx.execute(status -> members.findByEmailIgnoringCase(email));
  }

  /** 풀의 연결이 붙은 서버 프로세스. 풀이 하나라 저장소도 이 연결을 쓴다. */
  private int backendPid() {
    return jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
  }

  /** 풀의 연결에서 서버 준비문이 된 문장 중 {@code fragment}가 든 것의 수. */
  private int serverPrepared(String fragment) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM pg_prepared_statements WHERE position(? IN statement) > 0",
        Integer.class,
        fragment);
  }

  private Connection connect() throws SQLException {
    return DriverManager.getConnection(url, username, password);
  }

  /** 앱의 접속 풀 밖에서 도는 Migration처럼 다른 연결로 DDL을 실행한다. */
  private void migrate(String ddl) throws SQLException {
    try (Connection c = connect();
        Statement s = c.createStatement()) {
      s.execute(ddl);
    }
  }
}
