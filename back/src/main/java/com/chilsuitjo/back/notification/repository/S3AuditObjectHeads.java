package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.notification.rule.DeletionAuditEntry;
import com.chilsuitjo.back.notification.service.AuditObjectHeads;
import java.time.Duration;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.ChecksumType;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * 412 운영 확인 명령이 운영 버킷 객체의 체크섬을 읽는다({@link AuditObjectHeads}). 자격 증명은 <b>환경 변수 세 개</b>({@code
 * AWS_ACCESS_KEY_ID}·{@code AWS_SECRET_ACCESS_KEY}·{@code AWS_SESSION_TOKEN}, 운영자가 확인 전용 역할로 받은 짧은
 * 세션)로만 만든다. SDK 기본 체인을 쓰지 않아 EC2 메타데이터의 웹 역할로 떨어지지 않는다. 세 값 중 하나라도 없으면 {@link #fromEnvironment}가
 * 비어 있고 S3를 부르지 않는다.
 */
public final class S3AuditObjectHeads implements AuditObjectHeads {

  private static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);

  private final S3Client s3;
  private final String bucket;

  private S3AuditObjectHeads(S3Client s3, String bucket) {
    this.s3 = s3;
    this.bucket = bucket;
  }

  /** 환경 변수의 세션 자격 증명이 모두 있을 때만 만든다. 없으면 {@code null}이다. */
  public static S3AuditObjectHeads fromEnvironment(
      Map<String, String> env, String region, String bucket) {
    String keyId = env.get("AWS_ACCESS_KEY_ID");
    String secret = env.get("AWS_SECRET_ACCESS_KEY");
    String session = env.get("AWS_SESSION_TOKEN");
    if (blank(keyId) || blank(secret) || blank(session)) {
      return null;
    }
    S3Client client =
        S3Client.builder()
            .region(Region.of(region))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsSessionCredentials.create(keyId, secret, session)))
            .overrideConfiguration(
                ClientOverrideConfiguration.builder()
                    .apiCallTimeout(CALL_TIMEOUT)
                    .apiCallAttemptTimeout(CALL_TIMEOUT)
                    .build())
            .build();
    return new S3AuditObjectHeads(client, bucket);
  }

  @Override
  public Head head(String key) {
    if (!key.startsWith(DeletionAuditEntry.PREFIX) || !key.endsWith(".json")) {
      return Head.unreadable("KEY_OUTSIDE_AUDIT_PATH");
    }
    try {
      HeadObjectResponse response =
          s3.headObject(
              HeadObjectRequest.builder()
                  .bucket(bucket)
                  .key(key)
                  .checksumMode(ChecksumMode.ENABLED)
                  .build());
      return new Head(
          Status.FOUND,
          response.checksumSHA256(),
          fullObject(response),
          response.versionId(),
          null);
    } catch (NoSuchKeyException e) {
      return Head.notFound();
    } catch (S3Exception e) {
      if (e.statusCode() == 404) {
        return Head.notFound();
      }
      return Head.unreadable("S3_" + e.statusCode());
    } catch (RuntimeException e) {
      return Head.unreadable(e.getClass().getSimpleName());
    }
  }

  /**
   * 전체 객체 체크섬인가. 종류가 {@code FULL_OBJECT}이거나, 종류를 주지 않았고 값에 파트 수 꼬리({@code -<n>}, 멀티파트 합성 체크섬)가 없을
   * 때다. 표준 base64에는 {@code -}가 없다.
   */
  public static boolean fullObject(HeadObjectResponse response) {
    String checksum = response.checksumSHA256();
    if (checksum == null) {
      return false;
    }
    if (response.checksumType() != null) {
      return response.checksumType() == ChecksumType.FULL_OBJECT;
    }
    return !checksum.contains("-");
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
