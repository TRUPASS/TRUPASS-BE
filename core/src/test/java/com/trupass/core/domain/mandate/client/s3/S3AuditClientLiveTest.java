package com.trupass.core.domain.mandate.client.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRetentionResponse;
import software.amazon.awssdk.services.s3.model.ObjectLockRetentionMode;

/**
 * 개발용 S3 버킷에 실제로 올리는 수동 테스트. CI에서는 환경 변수가 없어서 건너뛴다. 운영 버킷에 돌리지 않는다(올린 객체는 기본 보존 기간 동안 지울 수 없다).
 *
 * <p>순서: 서명 원본 올리기 → 같은 버전을 다시 읽어 바이트 · 해시 · S3 체크섬 확인 → 보존 모드가 GOVERNANCE이고 보존 기한이 미래인지 확인 → 같은 키로
 * 다시 올리면 거절.
 *
 * <ul>
 *   <li>{@code TRUPASS_AUDIT_S3_LIVE_BUCKET}: Object Lock과 기본 보존(Governance, 1일)을 켠 개발용 버킷
 *   <li>{@code TRUPASS_AUDIT_S3_LIVE_REGION}: 버킷 리전. 없으면 {@code ap-northeast-2}
 *   <li>자격 증명: AWS SDK 기본 순서(환경 변수 → {@code AWS_PROFILE} 등 프로필). 버킷에 {@code s3:PutObject} · {@code
 *       s3:GetObject} · {@code s3:GetObjectVersion} · {@code s3:GetObjectRetention} 권한이 있어야 한다
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "TRUPASS_AUDIT_S3_LIVE_BUCKET", matches = ".+")
class S3AuditClientLiveTest {

  private final String bucket = System.getenv("TRUPASS_AUDIT_S3_LIVE_BUCKET");
  private final S3Client s3 =
      S3Client.builder()
          .region(
              Region.of(
                  System.getenv().getOrDefault("TRUPASS_AUDIT_S3_LIVE_REGION", "ap-northeast-2")))
          .build();
  private final S3AuditClient client = new S3AuditClient(s3, bucket);

  @AfterEach
  void close() {
    client.close();
  }

  @Test
  void 올린_서명_원본은_그대로_읽히고_Governance로_잠기며_같은_키로_다시_올릴_수_없다() throws Exception {
    byte[] payload =
        ("{\"livetest\":true,\"at\":\"" + Instant.now() + "\"}").getBytes(StandardCharsets.UTF_8);
    AuditClientReqDTO.Mandate mandate =
        new AuditClientReqDTO.Mandate(
            null,
            "livetest_" + UUID.randomUUID(),
            "application/vnd.trupass.mandate-signature.v1+json",
            payload,
            Instant.now());

    AuditClientResDTO.Stored stored = client.appendMandate(mandate);
    System.out.printf("[s3-live] stored: %s%n", stored.location());

    String prefix = "s3://" + bucket + "/";
    assertThat(stored.location()).startsWith(prefix).contains("?versionId=");
    String key = stored.location().substring(prefix.length(), stored.location().indexOf('?'));
    String versionId = stored.location().substring(stored.location().indexOf("?versionId=") + 11);

    // 같은 버전을 다시 읽으면 원문 그대로이고, S3가 저장한 체크섬도 원문의 SHA-256이다
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload);
    ResponseBytes<GetObjectResponse> object =
        s3.getObjectAsBytes(
            r -> r.bucket(bucket).key(key).versionId(versionId).checksumMode(ChecksumMode.ENABLED));
    assertThat(object.asByteArray()).isEqualTo(payload);
    assertThat(object.response().checksumSHA256())
        .isEqualTo(Base64.getEncoder().encodeToString(digest));
    assertThat(stored.sha256()).isEqualTo(HexFormat.of().formatHex(digest));
    assertThat(object.response().contentType())
        .isEqualTo("application/vnd.trupass.mandate-signature.v1+json");

    // 버킷 기본 보존이 이 버전에 걸려 있다
    GetObjectRetentionResponse retention =
        s3.getObjectRetention(r -> r.bucket(bucket).key(key).versionId(versionId));
    System.out.printf(
        "[s3-live] retention: mode=%s until=%s%n",
        retention.retention().mode(), retention.retention().retainUntilDate());
    assertThat(retention.retention().mode()).isEqualTo(ObjectLockRetentionMode.GOVERNANCE);
    assertThat(retention.retention().retainUntilDate()).isAfter(Instant.now());

    // 같은 키로 다시 올리면 S3가 거절한다(If-None-Match)
    assertThatThrownBy(() -> client.appendMandate(mandate))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.AUDIT_WRITE_FAILED));
    System.out.println("[s3-live] overwrite rejected OK");
  }
}
