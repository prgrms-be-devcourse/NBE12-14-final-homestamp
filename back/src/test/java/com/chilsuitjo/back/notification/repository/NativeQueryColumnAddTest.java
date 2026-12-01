package com.chilsuitjo.back.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 열을 이름으로 적은 작업자 쿼리는 열이 더해져도 이전 앱의 서버 준비 문장이 깨지지 않는다(#624). 공용 테스트 DB에 DDL을 돌리지 않으려고 따로 띄운
 * PostgreSQL에서 본다. 쿼리 글자는 저장소의 {@link Query}에서 그대로 읽는다(고친 쿼리가 다시 {@code SELECT *}가 되면 실패).
 *
 * <p>순서는 #624 재현과 같다: 드라이버가 서버 준비 문장으로 바꿀 만큼 같은 연결에서 돌린 뒤, 다른 연결에서 열을 더하고, 같은 연결에서 다시 돌린다.
 */
class NativeQueryColumnAddTest {

  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse("postgres:18.6"));

  private static final Pattern SELECTED =
      Pattern.compile("(?is)^\\s*SELECT\\s+(.*?)\\s+FROM\\s+state\\.(\\w+)");
  private static final Pattern PARAM = Pattern.compile(":(\\w+)");
  private static final OffsetDateTime NOW =
      OffsetDateTime.of(2001, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

  @BeforeAll
  static void start() {
    POSTGRES.start();
  }

  @AfterAll
  static void stop() {
    POSTGRES.stop();
  }

  @Test
  void 아웃박스_작업자_쿼리는_열이_더해져도_깨지지_않는다() throws Exception {
    for (String method :
        List.of("lockDueSms", "findStaleSending", "lockDueOrphanChecks", "lockDueS3Deletes")) {
      survivesColumnAdd(sql(OutboxRepository.class, method));
    }
  }

  @Test
  void 전달_결과_작업자_쿼리는_열이_더해져도_깨지지_않는다() throws Exception {
    survivesColumnAdd(sql(NoticeRepository.class, "lockDuePolls"));
  }

  @Test
  void 같은_조건의_SELECT_별표는_열이_더해지면_한_번_실패한다() throws Exception {
    // 대조군: 이 검증이 실제로 #624의 실패를 재현하는지 본다
    String explicit = sql(OutboxRepository.class, "lockDueSms");
    String star = SELECTED.matcher(explicit).replaceFirst("SELECT * FROM state.outbox");
    String table = freshTable(explicit);

    try (Connection old = app()) {
      warmUp(old, star, table);
      addColumn(table);
      assertThatThrownBy(() -> run(old, star, table))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("cached plan must not change result type");
    }
  }

  private void survivesColumnAdd(String sql) throws Exception {
    String table = freshTable(sql);
    try (Connection old = app()) {
      warmUp(old, sql, table);
      addColumn(table);
      run(old, sql, table);
      run(old, sql, table);
    }
  }

  /** 쿼리가 고르는 열로 새 표를 만들고, 쿼리가 그 표를 읽게 한 이름을 돌려준다. 표마다 이름이 달라 테스트끼리 겹치지 않는다. */
  private static String freshTable(String sql) throws SQLException {
    Matcher m = SELECTED.matcher(sql);
    assertThat(m.find()).as("열을 이름으로 적은 SELECT여야 해요: %s", sql).isTrue();
    String columns = m.group(1).trim();
    assertThat(columns).as("SELECT *로 돌아가면 안 돼요").doesNotContain("*");
    Set<String> names = new LinkedHashSet<>();
    for (String column : columns.split(",")) {
      names.add(column.trim());
    }
    List<String> definitions = new ArrayList<>();
    for (String name : names) {
      definitions.add(name + " " + type(name));
    }
    String table = m.group(2) + "_" + System.nanoTime();
    try (Connection c = connect();
        Statement s = c.createStatement()) {
      s.execute("CREATE SCHEMA IF NOT EXISTS state");
      s.execute("CREATE TABLE state." + table + " (" + String.join(", ", definitions) + ")");
    }
    return table;
  }

  private static String type(String column) {
    if (column.endsWith("_at") || column.endsWith("_until")) {
      return "timestamptz";
    }
    return switch (column) {
      case "attempts" -> "integer";
      case "version" -> "bigint";
      default -> "text";
    };
  }

  /** 드라이버의 준비 문턱을 넘겨 서버 준비 문장을 만든다. */
  private static void warmUp(Connection connection, String sql, String table) throws SQLException {
    for (int i = 0; i < 3; i++) {
      run(connection, sql, table);
    }
  }

  /** 다른 연결에서(Migration처럼) 열을 더한다. */
  private static void addColumn(String table) throws SQLException {
    try (Connection c = connect();
        Statement s = c.createStatement()) {
      s.execute("ALTER TABLE state." + table + " ADD COLUMN added_later text");
    }
  }

  private static void run(Connection connection, String sql, String table) throws SQLException {
    String bound = sql.replaceFirst("FROM\\s+state\\.\\w+", "FROM state." + table);
    List<String> params = new ArrayList<>();
    Matcher m = PARAM.matcher(bound);
    while (m.find()) {
      params.add(m.group(1));
    }
    try (PreparedStatement statement =
        connection.prepareStatement(PARAM.matcher(bound).replaceAll("?"))) {
      for (int i = 0; i < params.size(); i++) {
        if (params.get(i).equals("limit")) {
          statement.setInt(i + 1, 10);
        } else {
          statement.setObject(i + 1, NOW);
        }
      }
      try (ResultSet ignored = statement.executeQuery()) {
        // 결과 모양만 본다
      }
      connection.commit();
    } catch (SQLException e) {
      connection.rollback();
      throw e;
    }
  }

  /**
   * 앱처럼 트랜잭션 안에서 돌리는 연결(작업자 쿼리는 {@code FOR UPDATE}라 늘 트랜잭션 안). 자동 커밋이면 드라이버가 이 오류를 스스로 다시 준비해 가린다.
   */
  private static Connection app() throws SQLException {
    Connection connection = connect();
    connection.setAutoCommit(false);
    return connection;
  }

  private static Connection connect() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", POSTGRES.getUsername());
    properties.setProperty("password", POSTGRES.getPassword());
    // 문턱 1: 두 번째 실행부터 서버 준비 문장(기본 5와 같은 일을 짧게)
    properties.setProperty("prepareThreshold", "1");
    return DriverManager.getConnection(POSTGRES.getJdbcUrl(), properties);
  }

  private static String sql(Class<?> repository, String method) {
    for (Method m : repository.getMethods()) {
      if (m.getName().equals(method) && m.isAnnotationPresent(Query.class)) {
        return m.getAnnotation(Query.class).value();
      }
    }
    throw new IllegalArgumentException(repository.getSimpleName() + "." + method);
  }
}
