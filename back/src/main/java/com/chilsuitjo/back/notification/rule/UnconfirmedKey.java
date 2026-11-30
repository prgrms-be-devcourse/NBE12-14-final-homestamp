package com.chilsuitjo.back.notification.rule;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * 미확인 처리 행동({@code MARK_UNCONFIRMED})의 멱등 키(K-11). 기회는 요청 + 그 미확인 기한이다(#370 A-10 "{@code
 * unconfirmed:<요청>:<기한>}"). 그대로 쓰면 64자({@code ActionBatch.MAX_KEY_LENGTH})를 넘어 재통지 키({@link
 * RenotifyKey})처럼 줄인다: {@code uc:} + base64url(요청 16바이트) + {@code :} + base64url(기한 epoch 마이크로초
 * 8바이트) = 37자. 기한을 다시 정하면(고친 내용 확인의 {@code rewait} 등) 새 기회라 키도 바뀐다.
 */
public final class UnconfirmedKey {

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private UnconfirmedKey() {}

  public static String of(UUID requestId, Instant unconfirmedDueAt) {
    Objects.requireNonNull(requestId, "requestId");
    Objects.requireNonNull(unconfirmedDueAt, "unconfirmedDueAt");
    long micros = ChronoUnit.MICROS.between(Instant.EPOCH, unconfirmedDueAt);
    return "uc:"
        + ENCODER.encodeToString(
            ByteBuffer.allocate(16)
                .putLong(requestId.getMostSignificantBits())
                .putLong(requestId.getLeastSignificantBits())
                .array())
        + ":"
        + ENCODER.encodeToString(ByteBuffer.allocate(8).putLong(micros).array());
  }
}
