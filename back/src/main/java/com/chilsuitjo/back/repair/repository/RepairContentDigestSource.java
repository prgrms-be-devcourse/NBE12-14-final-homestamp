package com.chilsuitjo.back.repair.repository;

import com.chilsuitjo.back.action.dto.DigestInput;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ContentDigestSource;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 수리 내용 판({@code record.repair_content})의 지문을 다시 만든다(#749, 체인 검증 2차). 운영 명령이 JPA를 띄우지 않아 JDBC로 판 한
 * 줄을 읽고, 지문 모양은 저장할 때와 같은 {@link RepairStateStore#digest}를 쓴다.
 *
 * <p>다루는 행동(대상이 수리 건이고 지문이 수리 내용 판인 것만, 안내서 3-3):
 *
 * <ul>
 *   <li>{@code REGISTER}: 만든 첫 판(판 번호 1)
 *   <li>{@code RESPOND_DEFECT}: 본 판({@code seen_version_no}, {@code RepairStateStore#seenContent}와
 *       같음)
 * </ul>
 *
 * <p>같은 수리 건 대상이라도 {@code SUPPLEMENT}(보충 행)·{@code NOTE_PROGRESS}(진행 상황)는 다른 판이라 다루지 않는다. 고친 내용이 만든
 * 수리 판({@code CORRECT}·{@code RESPOND_CORRECTION} 등)은 대상이 고친 내용 요청이라 여기서 다루지 않는다(마감 뒤).
 */
public final class RepairContentDigestSource implements ContentDigestSource {

  private final JdbcTemplate jdbc;

  public RepairContentDigestSource(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public boolean handles(Ref action) {
    if (!"repair_case_id".equals(action.targetColumn())) {
      return false;
    }
    return action.type() == ActionType.REGISTER
        || (action.type() == ActionType.RESPOND_DEFECT && action.seenVersionNo() != null);
  }

  @Override
  public Optional<DigestInput> rebuild(Ref action) {
    int no = action.type() == ActionType.REGISTER ? 1 : action.seenVersionNo();
    return jdbc
        .query(
            """
            SELECT id, no, room_part_id, title, description FROM record.repair_content
            WHERE repair_case_id = ? AND room_record_id = ? AND no = ?
            """,
            (rs, i) ->
                RepairStateStore.digest(
                    rs.getObject("id", UUID.class),
                    rs.getInt("no"),
                    rs.getObject("room_part_id", UUID.class),
                    rs.getString("title"),
                    rs.getString("description")),
            action.targetId(),
            action.roomRecordId(),
            no)
        .stream()
        .findFirst();
  }
}
