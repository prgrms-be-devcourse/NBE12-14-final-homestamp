package com.chilsuitjo.back.notification.rule;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * 운영 버킷에 옮겨 쓸 삭제 기록 한 줄(#775 8번, 04 8장 "삭제 기록과 복구", 05 2-9 {@code deletion_log}). DB 함수 {@code
 * log.deletion_audit_entry}가 돌려준 고정 칸 그대로다.
 *
 * <p>파일 이름과 내용은 이 값만으로 정해진다(처리 시각을 쓰지 않음). 그래서 같은 기록을 몇 번 다시 써도 키와 바이트가 같다.
 *
 * <ul>
 *   <li>키: {@code audit/deletions/<기록 시각의 UTC 날짜>/<기록 ID>.json}
 *   <li>내용: 칸 순서가 고정된 JSON. 해시는 소문자 16진수, 시각은 ISO-8601 UTC. 값이 없는 칸도 {@code null}로 남긴다
 * </ul>
 *
 * <p>번호 HMAC은 수신 거부 해제({@code SMS_OPT_OUT})일 때만 담는다(04 8장 복구 ③). 그 밖의 종류에 HMAC이 오면 만들지 않는다. 번호
 * 원문·이름은 이 기록에 없다.
 */
public record DeletionAuditEntry(
    UUID id,
    String targetKind,
    UUID targetId,
    String reason,
    String phoneHmac,
    UUID chainRoomId,
    Long roomSeq,
    byte[] prevHash,
    byte[] actionHash,
    Instant createdAt) {

  /** 파일 내용의 모양 번호. 칸을 바꾸면 올린다. */
  public static final int FORMAT = 1;

  public static final String PREFIX = "audit/deletions/";
  public static final String SMS_OPT_OUT = "SMS_OPT_OUT";

  private static final JsonMapper JSON = new JsonMapper();
  private static final HexFormat HEX = HexFormat.of();

  public DeletionAuditEntry {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(targetKind, "targetKind");
    Objects.requireNonNull(reason, "reason");
    Objects.requireNonNull(createdAt, "createdAt");
    if (phoneHmac != null && !SMS_OPT_OUT.equals(targetKind)) {
      throw new IllegalArgumentException("번호 HMAC은 수신 거부 해제 기록에만 담아요");
    }
    prevHash = prevHash == null ? null : prevHash.clone();
    actionHash = actionHash == null ? null : actionHash.clone();
  }

  /** 운영 버킷 안의 키. 기록 시각의 UTC 날짜를 쓴다. */
  public String objectKey() {
    return PREFIX + LocalDate.ofInstant(createdAt, ZoneOffset.UTC) + "/" + id + ".json";
  }

  /**
   * 이 기록으로 만들 수 있는 모양 번호마다 파일 내용의 SHA-256(base64, S3 {@code ChecksumSHA256}과 같은 인코딩). 412 운영 확인이
   * 객체가 어느 판으로 쓰였든 맞춰 볼 수 있게 지원하는 모든 모양을 준다. <b>한 번 정한 모양 번호의 바이트는 바꾸지 않는다</b>: 바꿀 일이 생기면 새 번호를 더하고
   * 옛 번호의 직렬화를 남긴다.
   */
  public Map<Integer, String> expectedChecksums() {
    return Map.of(FORMAT, sha256Base64(fileBody()));
  }

  /** S3 {@code ChecksumSHA256}과 같은 인코딩(표준 base64)의 SHA-256. */
  public static String sha256Base64(byte[] body) {
    try {
      return java.util.Base64.getEncoder()
          .encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(body));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 파일 내용(UTF-8, 모양 번호 {@value #FORMAT}). 같은 기록이면 늘 같은 바이트다. */
  public byte[] fileBody() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("format", FORMAT);
    body.put("id", id.toString());
    body.put("targetKind", targetKind);
    body.put("targetId", targetId == null ? null : targetId.toString());
    body.put("reason", reason);
    body.put("phoneHmac", phoneHmac);
    body.put("chainRoomId", chainRoomId == null ? null : chainRoomId.toString());
    body.put("roomSeq", roomSeq);
    body.put("prevHash", prevHash == null ? null : HEX.formatHex(prevHash));
    body.put("actionHash", actionHash == null ? null : HEX.formatHex(actionHash));
    body.put("createdAt", createdAt.toString());
    return JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public byte[] prevHash() {
    return prevHash == null ? null : prevHash.clone();
  }

  @Override
  public byte[] actionHash() {
    return actionHash == null ? null : actionHash.clone();
  }

  /** 로그·예외에 번호 HMAC·해시가 나가지 않게 ID와 종류만 보인다. */
  @Override
  public String toString() {
    return "DeletionAuditEntry[id=" + id + ", targetKind=" + targetKind + "]";
  }
}
