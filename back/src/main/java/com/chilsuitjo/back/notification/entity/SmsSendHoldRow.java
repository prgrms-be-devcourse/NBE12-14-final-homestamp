package com.chilsuitjo.back.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * 전체 신규 문자 보류 한 번({@code state.sms_send_hold}, V33). 쓰기는 {@code SmsSendHoldRepository}의 네이티브 쿼리로만
 * 한다. 풀리지 않은 줄({@code released_at} NULL)은 한 줄까지다.
 */
@Entity
@Immutable
@Table(schema = "state", name = "sms_send_hold")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SmsSendHoldRow {

  @Id
  @Column(name = "id", updatable = false)
  private UUID id;

  @Column(name = "reason", nullable = false, updatable = false)
  private String reason;

  @Column(name = "started_at", nullable = false, updatable = false)
  private Instant startedAt;

  @Column(name = "released_at")
  private Instant releasedAt;
}
