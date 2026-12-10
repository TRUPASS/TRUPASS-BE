package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class MandatePayloadTest {
  private static final Instant ISSUED_AT = Instant.parse("2026-11-10T05:07:00Z");
  private static final MandateDocument DOCUMENT =
      new MandateDocument(
          "김여행",
          "user@example.com",
          "한울카드",
          "4821",
          2_000_000L,
          5_000_000L,
          List.of(AllowedItem.STAY, AllowedItem.FLIGHT),
          LocalDate.parse("2026-11-10"),
          LocalDate.parse("2027-11-09"),
          ApprovalMode.PASSKEY_EVERY_PAYMENT);

  @Test
  void 원문은_키_알파벳순_공백_없는_JSON이다() {
    MandatePayload payload = MandatePayload.of("msr_test", 7L, 3L, ISSUED_AT, DOCUMENT);

    assertThat(payload.json())
        .isEqualTo(
            "{\"allowedItems\":[\"FLIGHT\",\"STAY\"],"
                + "\"approvalMode\":\"PASSKEY_EVERY_PAYMENT\","
                + "\"cardCompany\":\"한울카드\","
                + "\"cardLast4\":\"4821\","
                + "\"email\":\"user@example.com\","
                + "\"holderName\":\"김여행\","
                + "\"issuedAt\":\"2026-11-10T05:07:00Z\","
                + "\"monthlyLimit\":5000000,"
                + "\"paymentMethodId\":3,"
                + "\"perPaymentLimit\":2000000,"
                + "\"signingRequestId\":\"msr_test\","
                + "\"type\":\"trupass.mandate.v1\","
                + "\"userId\":7,"
                + "\"validFrom\":\"2026-11-10\","
                + "\"validUntil\":\"2027-11-09\"}");
  }

  @Test
  void challenge는_원문_UTF8_바이트의_SHA256이다() throws Exception {
    MandatePayload payload = MandatePayload.of("msr_test", 7L, 3L, ISSUED_AT, DOCUMENT);

    byte[] expected =
        MessageDigest.getInstance("SHA-256")
            .digest(payload.json().getBytes(StandardCharsets.UTF_8));
    assertThat(payload.challenge()).isEqualTo(expected).hasSize(32);
  }

  @Test
  void 같은_값이면_같은_원문이고_서명_요청_ID가_다르면_challenge도_다르다() {
    MandatePayload first = MandatePayload.of("msr_a", 7L, 3L, ISSUED_AT, DOCUMENT);
    MandatePayload same = MandatePayload.of("msr_a", 7L, 3L, ISSUED_AT, DOCUMENT);
    MandatePayload other = MandatePayload.of("msr_b", 7L, 3L, ISSUED_AT, DOCUMENT);

    assertThat(same.json()).isEqualTo(first.json());
    assertThat(same.challenge()).isEqualTo(first.challenge());
    assertThat(other.challenge()).isNotEqualTo(first.challenge());
  }

  @Test
  void 서명_요청_ID는_매번_새로_만든다() {
    String id = MandatePayload.newSigningRequestId();

    assertThat(id).startsWith("msr_").hasSize(4 + 22).matches("msr_[A-Za-z0-9_-]{22}");
    assertThat(MandatePayload.newSigningRequestId()).isNotEqualTo(id);
  }
}
