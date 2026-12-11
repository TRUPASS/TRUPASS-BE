package com.trupass.core.domain.mandate.client.s3;

import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * S3 Object Lock 보관소. 버킷은 {@code trupass.audit.s3.bucket}, 리전은 {@code trupass.audit.s3.region}.
 *
 * <p>S3는 객체 끝에 덧붙일 수 없어서 기록 한 건을 객체 하나로 올린다. 수정 · 삭제는 세 겹으로 막는다.
 *
 * <ul>
 *   <li>같은 키가 이미 있으면 올리지 않는다({@code If-None-Match: *}). S3가 412로 거절한다.
 *   <li>버킷은 Object Lock을 켜고 기본 보존(Governance)을 둔다. 보존 기간 동안 어떤 버전도 지우거나 바꿀 수 없다.
 *   <li>앱의 IAM 역할에는 {@code s3:PutObject}만 준다.
 * </ul>
 *
 * <p>객체 본문은 원문 그대로이고, 올릴 때 SHA-256 체크섬을 함께 보내 S3가 받은 바이트를 검증한다. 키는 {@code mandates/{서명한 한국 날짜
 * yyyy/MM/dd}/{mandateId}.json}, {@code receipts/{발행한 한국 날짜}/{checkoutId}/{merchantId}-{임의
 * ID}.json}이다. 돌려주는 위치는 {@code s3://버킷/키?versionId=버전}이고, 해시는 원문의 SHA-256(hex)이다. 올리지 못하면 {@code
 * MANDATE500_1}이다.
 *
 * <p>네트워크 오류로 SDK가 다시 보냈는데 첫 요청이 이미 저장됐다면 다시 보낸 요청은 412로 거절된다. 이때도 실패로 알린다. 호출한 쪽은 DB에 아무것도 남기지
 * 않으므로, 버킷에 남은 객체는 서명을 시도한 기록으로 남는다.
 */
public class S3AuditClient implements AuditClient, AutoCloseable {
  private static final Logger log = LoggerFactory.getLogger(S3AuditClient.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy/MM/dd");
  private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9_.-]");
  private static final int PRECONDITION_FAILED = 412;

  private final S3Client s3;
  private final String bucket;

  public S3AuditClient(S3Client s3, String bucket) {
    this.s3 = s3;
    this.bucket = bucket;
  }

  @Override
  public AuditClientResDTO.Stored appendMandate(AuditClientReqDTO.Mandate mandate) {
    String id = mandate.mandateId() != null ? safe(mandate.mandateId()) : randomId();
    String key = "mandates/" + day(mandate.signedAt()) + "/" + id + ".json";
    Map<String, String> metadata = new LinkedHashMap<>();
    putIfPresent(metadata, "mandate-id", mandate.mandateId());
    putIfPresent(metadata, "checkout-id", mandate.checkoutId());
    return put(key, mandate.contentType(), mandate.payload(), metadata);
  }

  @Override
  public AuditClientResDTO.Stored appendReceipt(AuditClientReqDTO.Receipt receipt) {
    String key =
        "receipts/"
            + day(receipt.issuedAt())
            + "/"
            + safeOrUnknown(receipt.checkoutId())
            + "/"
            + safeOrUnknown(receipt.merchantId())
            + "-"
            + randomId()
            + ".json";
    Map<String, String> metadata = new LinkedHashMap<>();
    putIfPresent(metadata, "checkout-id", receipt.checkoutId());
    putIfPresent(metadata, "merchant-id", receipt.merchantId());
    return put(key, receipt.contentType(), receipt.payload(), metadata);
  }

  private AuditClientResDTO.Stored put(
      String key, String contentType, byte[] payload, Map<String, String> metadata) {
    byte[] digest = sha256(payload);
    String sha256 = HexFormat.of().formatHex(digest);
    metadata.put("sha256", sha256);
    PutObjectRequest request =
        PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .contentType(contentType)
            .checksumSHA256(Base64.getEncoder().encodeToString(digest))
            .ifNoneMatch("*")
            .metadata(metadata)
            .build();
    try {
      PutObjectResponse response = s3.putObject(request, RequestBody.fromBytes(payload));
      return new AuditClientResDTO.Stored(location(key, response.versionId()), sha256);
    } catch (S3Exception e) {
      if (e.statusCode() == PRECONDITION_FAILED) {
        log.error("감사 기록을 올리지 못했다. 같은 키가 이미 있다. bucket={}, key={}", bucket, key, e);
      } else {
        log.error("감사 기록을 S3에 올리지 못했다. bucket={}, key={}", bucket, key, e);
      }
      throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
    } catch (SdkException e) {
      log.error("감사 기록을 S3에 올리지 못했다. bucket={}, key={}", bucket, key, e);
      throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
    }
  }

  @Override
  public void close() {
    s3.close();
  }

  private String location(String key, @Nullable String versionId) {
    String base = "s3://" + bucket + "/" + key;
    return versionId == null ? base : base + "?versionId=" + versionId;
  }

  private static String day(Instant at) {
    return DAY.format(at.atZone(SEOUL));
  }

  /** 키에 쓸 수 있는 글자만 남긴다. 나머지는 {@code _}로 바꾼다. */
  private static String safe(String value) {
    return UNSAFE.matcher(value).replaceAll("_");
  }

  private static String safeOrUnknown(@Nullable String value) {
    return value == null || value.isBlank() ? "unknown" : safe(value);
  }

  private static String randomId() {
    return UUID.randomUUID().toString();
  }

  private static void putIfPresent(
      Map<String, String> metadata, String name, @Nullable String value) {
    if (value != null) {
      metadata.put(name, value);
    }
  }

  private static byte[] sha256(byte[] payload) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(payload);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
