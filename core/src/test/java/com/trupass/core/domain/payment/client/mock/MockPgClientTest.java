package com.trupass.core.domain.payment.client.mock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MockPgClientTest {
  private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

  private final MockPgClient client = new MockPgClient(Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void authKey로_billing_key와_카드_정보를_발급한다() {
    PaymentClientResDTO.BillingKey issued = issue("bln_ok");

    assertThat(issued.billingKey()).startsWith(MockPgClient.BILLING_KEY_PREFIX);
    assertThat(issued.cardCompany()).isEqualTo(MockPgClient.CARD_COMPANY);
    assertThat(issued.cardType()).isEqualTo(PaymentClientResDTO.CardType.CREDIT);
    assertThat(issued.cardLast4()).hasSize(4).containsOnlyDigits();
    assertThat(issued.expiryMonth()).isEqualTo(12);
    assertThat(issued.expiryYear()).isEqualTo(2029);
    assertThat(issued.issuedAt()).isEqualTo(NOW);
    assertThat(client.isActive(issued.billingKey())).isTrue();
  }

  @Test
  void check_접두어면_체크카드로_발급한다() {
    assertThat(issue("check_bln").cardType()).isEqualTo(PaymentClientResDTO.CardType.CHECK);
  }

  @Test
  void 접두어로_PG_실패를_흉내_낸다() {
    assertRejected("fail_bln", PaymentErrorCode.BILLING_KEY_REJECTED);
    assertRejected("timeout_bln", PaymentErrorCode.PG_TIMEOUT);
    assertRejected("error_bln", PaymentErrorCode.PG_UNAVAILABLE);
  }

  @Test
  void 같은_authKey는_한_번만_쓸_수_있다() {
    issue("bln_once");

    assertRejected("bln_once", PaymentErrorCode.BILLING_KEY_REJECTED);
  }

  @Test
  void 폐기는_여러_번_불러도_성공한다() {
    String billingKey = issue("bln_revoke").billingKey();
    var revoke = new PaymentClientReqDTO.RevokeBillingKey(billingKey, "tp_cus_1");

    client.revokeBillingKey(revoke);
    client.revokeBillingKey(revoke);

    assertThat(client.isActive(billingKey)).isFalse();
  }

  private PaymentClientResDTO.BillingKey issue(String authKey) {
    return client.issueBillingKey(new PaymentClientReqDTO.IssueBillingKey(authKey, "tp_cus_1"));
  }

  private void assertRejected(String authKey, PaymentErrorCode expected) {
    assertThatThrownBy(() -> issue(authKey))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
