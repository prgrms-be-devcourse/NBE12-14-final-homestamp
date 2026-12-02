package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.global.config.ConditionalOnPhotoBucket;
import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.service.DeletionAuditFiles;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * 운영 버킷에 삭제 기록 파일을 조건부로 만든다({@link DeletionAuditFiles}, #775 8번). 웹 EC2 역할의 운영 버킷 권한은 {@code
 * audit/deletions/*}의 {@code s3:PutObject}뿐이다({@code infra/terraform/iam_web.tf} {@code
 * OpsWriteOnly}).
 *
 * <ul>
 *   <li>{@code If-None-Match: *}: 같은 키가 있으면 S3가 412로 거절한다. 덮어쓰지 않는다
 *   <li>SHA-256 체크섬을 함께 보낸다. 운영자가 읽기 역할로 객체의 체크섬을 보고 DB 기록에서 다시 만든 내용과 같은지 확인할 수 있다
 * </ul>
 *
 * <p>S3 클라이언트는 사진 버킷이 있을 때만 있다({@code S3Config}). 그래서 사진 버킷이 없거나 운영 버킷 이름이 비었으면 만들지 않고, 작업자는 아무것도
 * 하지 않는다(줄은 쌓여 오래된 줄 지표로 보임).
 */
@Repository
@ConditionalOnPhotoBucket
@ConditionalOnExpression("!'${app.audit-write.bucket:}'.isBlank()")
class S3DeletionAuditFiles implements DeletionAuditFiles {

  private static final int PRECONDITION_FAILED = 412;

  private final S3Client s3;
  private final String bucket;

  S3DeletionAuditFiles(S3Client s3, @Value("${app.audit-write.bucket}") String bucket) {
    this.s3 = s3;
    this.bucket = bucket;
  }

  @Override
  public Result create(String key, byte[] body) {
    if (!key.startsWith(DeletionAuditEntry.PREFIX) || !key.endsWith(".json")) {
      throw new IllegalArgumentException("삭제 기록 경로 밖에는 쓰지 않아요");
    }
    PutObjectRequest request =
        PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .ifNoneMatch("*")
            .contentType("application/json")
            .checksumAlgorithm(ChecksumAlgorithm.SHA256)
            .build();
    try {
      s3.putObject(request, RequestBody.fromBytes(body));
      return Result.CREATED;
    } catch (S3Exception e) {
      if (e.statusCode() == PRECONDITION_FAILED) {
        return Result.ALREADY_EXISTS;
      }
      // 409(동시 조건부 쓰기)·권한·일시 장애는 다시 시도한다
      throw e;
    }
  }
}
