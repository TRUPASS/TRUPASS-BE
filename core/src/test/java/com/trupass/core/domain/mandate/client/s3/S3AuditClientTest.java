package com.trupass.core.domain.mandate.client.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3AuditClientTest {

  private static final String BUCKET = "trupass-audit-test";
  private static final byte[] PAYLOAD =
      "{\"signedPayload\":\"원문\"}".getBytes(StandardCharsets.UTF_8);
  // KST 2026-12-12 00:30 (UTC로는 전날)
  private static final Instant SIGNED_AT = Instant.parse("2026-12-11T15:30:00Z");

  private final S3Client s3 = mock(S3Client.class);
  private final S3AuditClient client = new S3AuditClient(s3, BUCKET);

  @Test
  void 서명_원본을_덮어쓰기_금지_조건과_SHA256_체크섬으로_한국_날짜_키에_올린다() throws Exception {
    given(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .willReturn(PutObjectResponse.builder().versionId("v1").build());

    AuditClientResDTO.Stored stored = client.appendMandate(mandate("msr_abc123"));

    ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
    ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
    verify(s3).putObject(request.capture(), body.capture());
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(PAYLOAD);
    String hex = HexFormat.of().formatHex(digest);

    PutObjectRequest put = request.getValue();
    assertThat(put.bucket()).isEqualTo(BUCKET);
    assertThat(put.key()).isEqualTo("mandates/2026/12/12/msr_abc123.json");
    assertThat(put.ifNoneMatch()).isEqualTo("*");
    assertThat(put.checksumSHA256()).isEqualTo(Base64.getEncoder().encodeToString(digest));
    assertThat(put.contentType()).isEqualTo("application/vnd.trupass.mandate-signature.v1+json");
    assertThat(put.metadata())
        .containsEntry("mandate-id", "msr_abc123")
        .containsEntry("sha256", hex);
    assertThat(bytesOf(body.getValue())).isEqualTo(PAYLOAD);

    assertThat(stored.location())
        .isEqualTo("s3://" + BUCKET + "/mandates/2026/12/12/msr_abc123.json?versionId=v1");
    assertThat(stored.sha256()).isEqualTo(hex);
  }

  @Test
  void 키에_쓸_수_없는_글자는_밑줄로_바꾼다() {
    given(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .willReturn(PutObjectResponse.builder().versionId("v1").build());

    client.appendMandate(mandate("../a b/c"));

    ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3).putObject(request.capture(), any(RequestBody.class));
    assertThat(request.getValue().key()).isEqualTo("mandates/2026/12/12/.._a_b_c.json");
  }

  @Test
  void 영수증은_주문과_판매자별_임의_키로_올린다() {
    given(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .willReturn(PutObjectResponse.builder().versionId("v2").build());

    AuditClientResDTO.Stored stored =
        client.appendReceipt(
            new AuditClientReqDTO.Receipt(
                "chk_1", "duffel", "application/json", PAYLOAD, SIGNED_AT));

    ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3).putObject(request.capture(), any(RequestBody.class));
    assertThat(request.getValue().key())
        .matches("receipts/2026/12/12/chk_1/duffel-[0-9a-f-]{36}\\.json");
    assertThat(request.getValue().ifNoneMatch()).isEqualTo("*");
    assertThat(stored.location()).endsWith("?versionId=v2");
  }

  @Test
  void 같은_키가_이미_있으면_MANDATE500_1이다() {
    given(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .willThrow(S3Exception.builder().statusCode(412).message("PreconditionFailed").build());

    assertWriteFailed(() -> client.appendMandate(mandate("msr_abc123")));
  }

  @Test
  void S3나_네트워크_오류면_MANDATE500_1이다() {
    given(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .willThrow(S3Exception.builder().statusCode(403).message("AccessDenied").build())
        .willThrow(SdkClientException.create("Unable to load credentials"));

    assertWriteFailed(() -> client.appendMandate(mandate("msr_abc123")));
    assertWriteFailed(() -> client.appendMandate(mandate("msr_abc123")));
  }

  private static void assertWriteFailed(Runnable append) {
    assertThatThrownBy(append::run)
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.AUDIT_WRITE_FAILED));
  }

  private static AuditClientReqDTO.Mandate mandate(String mandateId) {
    return new AuditClientReqDTO.Mandate(
        null, mandateId, "application/vnd.trupass.mandate-signature.v1+json", PAYLOAD, SIGNED_AT);
  }

  private static byte[] bytesOf(RequestBody body) {
    try (InputStream in = body.contentStreamProvider().newStream()) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
