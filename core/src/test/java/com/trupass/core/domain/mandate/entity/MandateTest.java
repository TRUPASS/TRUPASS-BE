package com.trupass.core.domain.mandate.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class MandateTest {
  // KST 2026-11-10 14:07
  private static final Instant SIGNED_AT = Instant.parse("2026-11-10T05:07:00Z");
  private static final LocalDate VALID_UNTIL = LocalDate.parse("2027-11-09");

  @Test
  void 권한_번호는_서명한_한국_날짜와_두_자리_이상의_id다() {
    Mandate mandate = mandate(Instant.parse("2026-11-10T15:30:00Z")); // KST 11-11 00:30
    ReflectionTestUtils.setField(mandate, "id", 2L);
    assertThat(mandate.mandateNo()).isEqualTo("TP-M-26111102");

    ReflectionTestUtils.setField(mandate, "id", 123L);
    assertThat(mandate.mandateNo()).isEqualTo("TP-M-261111123");
  }

  @Test
  void 유효기간_마지막_날까지는_ACTIVE이고_다음_날부터_EXPIRED로_보인다() {
    Mandate mandate = mandate(SIGNED_AT);

    assertThat(mandate.statusOn(VALID_UNTIL)).isEqualTo(MandateStatus.ACTIVE);
    assertThat(mandate.statusOn(VALID_UNTIL.plusDays(1))).isEqualTo(MandateStatus.EXPIRED);
    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.ACTIVE);
  }

  @Test
  void 유효기간_안에서_끝내면_REVOKED이고_폐기_시각을_남긴다() {
    Mandate mandate = mandate(SIGNED_AT);
    Instant now = Instant.parse("2026-12-01T00:00:00Z");

    mandate.close(LocalDate.parse("2026-12-01"), now);

    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.REVOKED);
    assertThat(mandate.getRevokedAt()).isEqualTo(now);
    assertThat(mandate.statusOn(VALID_UNTIL.plusDays(1))).isEqualTo(MandateStatus.REVOKED);
  }

  @Test
  void 유효기간이_지난_뒤_끝내면_EXPIRED이고_폐기_시각은_없다() {
    Mandate mandate = mandate(SIGNED_AT);

    mandate.close(VALID_UNTIL.plusDays(1), Instant.parse("2027-11-10T00:00:00Z"));

    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.EXPIRED);
    assertThat(mandate.getRevokedAt()).isNull();
  }

  @Test
  void 이미_끝난_권한은_다시_끝내도_그대로다() {
    Mandate mandate = mandate(SIGNED_AT);
    Instant first = Instant.parse("2026-12-01T00:00:00Z");
    mandate.close(LocalDate.parse("2026-12-01"), first);

    mandate.close(LocalDate.parse("2026-12-02"), Instant.parse("2026-12-02T00:00:00Z"));

    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.REVOKED);
    assertThat(mandate.getRevokedAt()).isEqualTo(first);
  }

  static Mandate mandate(Instant signedAt) {
    return new Mandate(
        7L,
        3L,
        "msr_test",
        new Mandate.Terms(
            "김여행",
            "user@example.com",
            "한울카드",
            "4821",
            2_000_000L,
            5_000_000L,
            true,
            true,
            false,
            TermType.ONE_YEAR,
            LocalDate.parse("2026-11-10"),
            VALID_UNTIL,
            ApprovalMode.AUTO_WITHIN_LIMIT),
        new Mandate.Signature(
            "{\"type\":\"trupass.mandate.v1\"}",
            "{\"id\":\"cred-1\"}",
            11L,
            null,
            "file:///audit/mandates.jsonl#1",
            "a".repeat(64),
            signedAt));
  }
}
