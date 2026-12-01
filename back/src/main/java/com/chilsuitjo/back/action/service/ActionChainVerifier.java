package com.chilsuitjo.back.action.service;

import com.chilsuitjo.back.action.dto.DigestInput;
import com.chilsuitjo.back.action.rule.ActionHash;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.ContentDigest;
import com.chilsuitjo.back.global.common.PartySide;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 호실 하나의 행동 해시 체인을 다시 계산해 맞는지 본다(04 4-0 해시 체인, 05 2-10 「해시 체인」, decisions 2026-11-26). 운영 명령({@link
 * ActionChainVerifyCommand})만 부르고 화면·API에는 열지 않는다(decisions 2026-11-18).
 *
 * <p>번호 1부터 순서대로:
 *
 * <ol>
 *   <li>번호마다 {@code record.action} 또는 {@code log.deletion_log}({@code target_kind = 'ACTION'}) 중
 *       정확히 한 곳에 있어야 한다. 둘 다 없으면 {@link Kind#GAP}, 둘 다 있으면 {@link Kind#DUPLICATE}
 *   <li>남은 행동은 저장된 값으로 {@link ActionHash#compute}를 다시 해 {@code hash}와 같아야 한다({@link
 *       Kind#HASH_MISMATCH}). 지운 행동은 다시 계산할 수 없어 삭제 기록의 해시를 그대로 쓴다
 *   <li>{@code prev_hash}(지웠으면 삭제 기록의 {@code prev_hash})는 바로 앞 번호의 해시와 같아야 한다. 1번은 {@link
 *       ActionHash#start()}({@link Kind#PREV_MISMATCH})
 *   <li>마지막 번호·해시는 체인 머리({@code state.action_chain_head})의 {@code last_seq}·{@code last_hash}와 같아야
 *       한다. 머리보다 기록이 짧으면 끝이 사라진 것이라 {@link Kind#GAP}, 그 밖은 {@link Kind#HEAD_MISMATCH}
 *   <li>모르는 {@code hash_version}은 깨졌다고 하지 않고 {@link Kind#UNSUPPORTED_VERSION}(확인 불가)으로 멈춘다
 *   <li>체인이 맞은 행동 가운데 {@code content_digest}가 있는 것은 판의 주인({@link ContentDigestSource})이 저장된 판에서 지문
 *       재료를 다시 만들어 {@link ContentDigest#compute}가 같아야 한다({@link Kind#CONTENT_MISMATCH}). 다루는 포트가 없는
 *       행동은 실패가 아니라 "확인 안 함"으로 센다({@link Result#contentSkipped})
 * </ol>
 *
 * <p>처음 깨진 곳에서 멈춘다. 행동과 삭제 기록은 {@link #pageSize}개씩 번호 순으로 읽어 한 호실을 통째로 메모리에 올리지 않는다. SELECT만 하고, 한
 * 호실을 같은 스냅숏으로 보려면 부르는 쪽이 {@code REPEATABLE READ} 읽기 전용 트랜잭션으로 감싼다(그 사이 새 행동이 붙어도 머리와 어긋나 보이지 않게).
 *
 * <p>{@code log.deletion_log}를 읽으므로 앱 역할로는 돌릴 수 없다(05 0장 「DB 스키마와 권한」: 앱은 INSERT만). 사람 읽기 역할 또는 삭제
 * 작업 역할로 돌린다.
 *
 * <p>내용 지문은 지금 수리 내용({@code repair_content})만 다시 계산한다. 지불·점검 항목·송금·보충·진행 상황·원인 설명 판은 포트가 없어 확인하지
 * 않는다(마감 뒤, 05 2-3 "행동 체인 검증만으로 본문까지 검증했다고 보지 않는다"). 사진 지문(payload {@code photos})과 파일 비교도 하지 않는다.
 */
public final class ActionChainVerifier {

  /** 깨진 종류. */
  public enum Kind {
    /** 저장된 값으로 다시 계산한 해시가 {@code hash}와 다름(그 행동의 칸이 바뀜). */
    HASH_MISMATCH,
    /** {@code prev_hash}가 앞 번호의 해시와 다름(앞 행동의 해시가 바뀌었거나 순서가 끊김). */
    PREV_MISMATCH,
    /** 그 번호가 행동에도 삭제 기록에도 없음. */
    GAP,
    /** 그 번호가 행동과 삭제 기록 두 곳에 다 있음. */
    DUPLICATE,
    /** 체인 머리와 마지막 번호·해시가 다름, 또는 행동이 있는데 머리가 없음. */
    HEAD_MISMATCH,
    /** 이 판이 모르는 해시 형식 버전이라 확인하지 못함. 깨졌다는 뜻은 아니다. */
    UNSUPPORTED_VERSION,
    /** 행동 체인은 맞는데, 그 행동이 본 판을 지금 다시 계산한 지문이 저장된 {@code content_digest}와 다름(판 내용이 바뀌었거나 판이 없음). */
    CONTENT_MISMATCH
  }

  /**
   * 한 호실의 결과.
   *
   * @param kind 깨진 종류. 모두 맞으면 null
   * @param firstBrokenSeq 처음 깨진 번호. 모두 맞으면 null
   * @param checked 체인 확인을 마친 번호 수(남은 행동 + 지운 행동)
   * @param contentChecked 내용 지문을 다시 계산해 맞은 행동 수
   * @param contentSkipped 내용 지문이 있지만 다루는 포트가 없어 확인하지 않은 행동 수
   */
  public record Result(
      UUID roomRecordId,
      Kind kind,
      Long firstBrokenSeq,
      long checked,
      long contentChecked,
      long contentSkipped) {

    public boolean ok() {
      return kind == null;
    }
  }

  /** 한 호실을 보는 동안 센 수. */
  private static final class Counts {
    private final UUID room;
    private long contentChecked;
    private long contentSkipped;

    Counts(UUID room) {
      this.room = room;
    }

    Result ok(long checked) {
      return new Result(room, null, null, checked, contentChecked, contentSkipped);
    }

    Result broken(Kind kind, long seq, long checked) {
      return new Result(room, kind, seq, checked, contentChecked, contentSkipped);
    }
  }

  /** 기본 쪽 크기. */
  public static final int DEFAULT_PAGE_SIZE = 500;

  /** 저장할 때({@code JpaActionWriter})와 같은 기본 설정. payload를 같은 값으로 다시 읽는다. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String ACTION_COLUMNS =
      "room_seq, prev_hash, hash, content_digest, actor_member_id, actor_side, actor_key, type,"
          + " idempotency_key, seen_version_no, reason, payload::text AS payload_text, "
          + String.join(", ", ActionHash.TARGET_COLUMNS)
          + ", created_at, request_id, hash_version";

  private final JdbcTemplate jdbc;
  private final List<ContentDigestSource> sources;
  private final int pageSize;

  /**
   * @param sources 판의 주인이 구현한 지문 포트. 비어 있으면 내용 지문은 모두 "확인 안 함"이다
   */
  public ActionChainVerifier(JdbcTemplate jdbc, List<ContentDigestSource> sources, int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("쪽 크기는 1 이상이에요: " + pageSize);
    }
    this.jdbc = jdbc;
    this.sources = List.copyOf(sources);
    this.pageSize = pageSize;
  }

  /** {@link #roomsAfter}의 첫 쪽. PostgreSQL에서 가장 작은 uuid다. */
  public static final UUID FIRST = new UUID(0, 0);

  /**
   * 체인을 볼 호실을 {@code after}보다 큰 ID 순으로 {@code limit}개 돌려준다(첫 쪽은 {@link #FIRST}). 머리나 행동이 있는 호실만이다.
   */
  public List<UUID> roomsAfter(UUID after, int limit) {
    // 머리 없이 행동만 있는 호실도 HEAD_MISMATCH로 드러나야 하므로 두 곳을 합친다. 호실을 통째로 지우면 둘 다 없어져 대상이 아니다
    return jdbc.queryForList(
        """
        SELECT room_record_id FROM (
          SELECT room_record_id FROM state.action_chain_head
          UNION
          SELECT DISTINCT room_record_id FROM record.action
        ) rooms
        WHERE room_record_id > ?
        ORDER BY room_record_id
        LIMIT ?
        """,
        UUID.class,
        after,
        limit);
  }

  public Result verify(UUID room) {
    Cursor<Kept> kept =
        new Cursor<>(after ->
            jdbc.query(
                "SELECT "
                    + ACTION_COLUMNS
                    + " FROM record.action WHERE room_record_id = ? AND room_seq > ?"
                    + " ORDER BY room_seq LIMIT ?",
                (rs, i) -> kept(room, rs),
                room,
                after,
                pageSize));
    Cursor<Erased> erased =
        new Cursor<>(after ->
            jdbc.query(
                """
                SELECT room_seq, prev_hash, action_hash FROM log.deletion_log
                WHERE target_kind = 'ACTION' AND chain_room_id = ? AND room_seq > ?
                ORDER BY room_seq LIMIT ?
                """,
                (rs, i) ->
                    new Erased(
                        rs.getLong("room_seq"),
                        rs.getBytes("prev_hash"),
                        rs.getBytes("action_hash")),
                room,
                after,
                pageSize));

    Counts counts = new Counts(room);
    long expected = 1;
    byte[] prev = ActionHash.start();
    while (true) {
      Kept k = kept.peek();
      Erased e = erased.peek();
      if (k == null && e == null) {
        break;
      }
      long seq =
          Math.min(k == null ? Long.MAX_VALUE : k.seq(), e == null ? Long.MAX_VALUE : e.seq());
      long checked = expected - 1;
      if (seq != expected) {
        // 번호는 1부터 빈틈없이 이어진다. 앞에 빈 번호가 있으면 그 번호가 끊긴 곳이다
        return counts.broken(Kind.GAP, expected, checked);
      }
      if (k != null && e != null && k.seq() == e.seq()) {
        return counts.broken(Kind.DUPLICATE, seq, checked);
      }
      if (k != null && k.seq() == seq) {
        kept.next();
        if (k.input() == null) {
          return counts.broken(k.unreadable(), seq, checked);
        }
        if (!Arrays.equals(recompute(k.input()), k.hash())) {
          return counts.broken(Kind.HASH_MISMATCH, seq, checked);
        }
        if (!Arrays.equals(k.input().prevHash(), prev)) {
          return counts.broken(Kind.PREV_MISMATCH, seq, checked);
        }
        if (!contentMatches(k.input(), counts)) {
          return counts.broken(Kind.CONTENT_MISMATCH, seq, checked);
        }
        prev = k.hash();
      } else {
        erased.next();
        if (!Arrays.equals(e.prevHash(), prev)) {
          return counts.broken(Kind.PREV_MISMATCH, seq, checked);
        }
        prev = e.hash();
      }
      expected++;
    }

    long last = expected - 1;
    List<Head> head =
        jdbc.query(
            "SELECT last_seq, last_hash FROM state.action_chain_head WHERE room_record_id = ?",
            (rs, i) -> new Head(rs.getLong("last_seq"), rs.getBytes("last_hash")),
            room);
    if (head.isEmpty()) {
      return last == 0 ? counts.ok(0) : counts.broken(Kind.HEAD_MISMATCH, last, last);
    }
    Head h = head.getFirst();
    if (h.lastSeq() > last) {
      // 머리는 지금까지 쓴 가장 큰 번호다. 그보다 기록이 짧으면 끝 번호가 기록 없이 사라졌다(05 2-10)
      return counts.broken(Kind.GAP, last + 1, last);
    }
    if (h.lastSeq() < last || !Arrays.equals(h.lastHash(), prev)) {
      return counts.broken(Kind.HEAD_MISMATCH, last, last);
    }
    return counts.ok(last);
  }

  /**
   * 내용 지문이 맞는지 본다. 지문이 없는 행동, 다루는 포트가 없는 행동은 맞은 것으로 두고(뒤는 {@code contentSkipped}로 셈), 포트가 다루는데 판이
   * 없거나 다시 계산한 지문이 다르면 거짓.
   */
  private boolean contentMatches(ActionHash.Input in, Counts counts) {
    if (in.contentDigest() == null) {
      return true;
    }
    ActionType type;
    try {
      type = ActionType.valueOf(in.type());
    } catch (IllegalArgumentException unknownToThisBuild) {
      counts.contentSkipped++;
      return true;
    }
    ContentDigestSource.Ref ref =
        new ContentDigestSource.Ref(
            in.roomRecordId(),
            in.roomSeq(),
            type,
            in.targetColumn(),
            in.targetId(),
            in.seenVersionNo());
    for (ContentDigestSource source : sources) {
      if (source.handles(ref)) {
        Optional<DigestInput> rebuilt = source.rebuild(ref);
        if (rebuilt.isEmpty() || !Arrays.equals(digest(rebuilt.get()), in.contentDigest())) {
          return false;
        }
        counts.contentChecked++;
        return true;
      }
    }
    counts.contentSkipped++;
    return true;
  }

  /** 다시 만든 재료로 계산할 수 없으면(형식 밖 값) 다른 것으로 본다. */
  private static byte[] digest(DigestInput input) {
    try {
      return ContentDigest.compute(input);
    } catch (IllegalArgumentException changed) {
      return null;
    }
  }

  /** 계산할 수 없는 입력(소수가 든 payload 등)은 저장할 때도 거절되므로 바뀐 것으로 본다. */
  private static byte[] recompute(ActionHash.Input input) {
    try {
      return ActionHash.compute(input);
    } catch (IllegalArgumentException changed) {
      return null;
    }
  }

  /**
   * 행을 해시 입력으로 되돌린다({@code ActionHashRoundTripTest}의 변환과 같다). 읽을 수 없는 값(모르는 측·JSON·대상 칸 여럿)이면 입력 없이
   * 그 이유만 남긴다.
   */
  private static Kept kept(UUID room, ResultSet rs) throws SQLException {
    long seq = rs.getLong("room_seq");
    byte[] hash = rs.getBytes("hash");
    int version = rs.getInt("hash_version");
    if (version != ActionHash.VERSION) {
      return new Kept(seq, hash, null, Kind.UNSUPPORTED_VERSION);
    }
    String targetColumn = null;
    UUID targetId = null;
    for (String column : ActionHash.TARGET_COLUMNS) {
      UUID value = rs.getObject(column, UUID.class);
      if (value != null) {
        if (targetId != null) {
          return new Kept(seq, hash, null, Kind.HASH_MISMATCH);
        }
        targetColumn = column;
        targetId = value;
      }
    }
    PartySide side;
    Object payload;
    try {
      String sideText = rs.getString("actor_side");
      side = sideText == null ? null : PartySide.valueOf(sideText);
      String payloadText = rs.getString("payload_text");
      payload = payloadText == null ? null : JSON.readValue(payloadText, Object.class);
    } catch (RuntimeException unreadable) {
      return new Kept(seq, hash, null, Kind.HASH_MISMATCH);
    }
    int seen = rs.getInt("seen_version_no");
    Integer seenVersionNo = rs.wasNull() ? null : seen;
    ActionHash.Input input =
        new ActionHash.Input(
            version,
            room,
            seq,
            rs.getBytes("prev_hash"),
            rs.getBytes("content_digest"),
            rs.getObject("actor_member_id", UUID.class),
            side,
            rs.getString("actor_key"),
            rs.getString("type"),
            rs.getString("idempotency_key"),
            seenVersionNo,
            rs.getString("reason"),
            payload,
            targetColumn,
            targetId,
            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            rs.getObject("request_id", UUID.class));
    return new Kept(seq, hash, input, null);
  }

  /** 남은 행동. {@code input}이 null이면 {@code unreadable}이 이유다. */
  private record Kept(long seq, byte[] hash, ActionHash.Input input, Kind unreadable)
      implements Sequenced {}

  /** 지운 행동의 삭제 기록. */
  private record Erased(long seq, byte[] prevHash, byte[] hash) implements Sequenced {}

  private record Head(long lastSeq, byte[] lastHash) {}

  /** 번호 순으로 한 쪽씩 읽는 커서. 다 읽으면 마지막 번호 다음부터 다음 쪽을 읽는다. */
  private interface Page<T> {
    List<T> after(long seq);
  }

  private interface Sequenced {
    long seq();
  }

  private static final class Cursor<T extends Sequenced> {
    private final Page<T> page;
    private List<T> rows = List.of();
    private int index;
    private long lastSeq;
    private boolean done;

    Cursor(Page<T> page) {
      this.page = page;
    }

    T peek() {
      if (index == rows.size() && !done) {
        rows = page.after(lastSeq);
        index = 0;
        done = rows.isEmpty();
      }
      return index < rows.size() ? rows.get(index) : null;
    }

    void next() {
      lastSeq = rows.get(index++).seq();
    }
  }
}
