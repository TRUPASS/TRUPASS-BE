package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.TermsSignature;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.document.service.AccountMailService;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 자동 결제를 여는 설정, 그리고 끄면 기다리던 것도 끝내는지. */
class AutoPaymentPolicyTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

  private final AccountMailService mail = mock(AccountMailService.class);

  @Test
  void 기본은_꺼짐이다() {
    TrupassProperties.AutoPayment off = new TrupassProperties.AutoPayment(false, Set.of(), true);
    given(mail.deliversForReal()).willReturn(true);
    assertThat(policy(off, "https://trupass.test").openFor(1L)).isFalse();
  }

  @Test
  void 켜도_멈추기_링크를_만들_수_없거나_메일이_나가지_않으면_열지_않는다() {
    TrupassProperties.AutoPayment on = new TrupassProperties.AutoPayment(true, Set.of(), true);
    assertThat(policy(on, "https://trupass.test").openFor(1L)).as("mock 메일").isFalse();

    given(mail.deliversForReal()).willReturn(true);
    assertThat(policy(on, " ").openFor(1L)).as("화면 주소 없음").isFalse();
    assertThat(policy(on, "https://trupass.test").openFor(1L)).isTrue();
  }

  @Test
  void 기능을_꺼도_메일이_실제로_나가면_끝난_결과를_알릴_수_있다() {
    TrupassProperties.AutoPayment off = new TrupassProperties.AutoPayment(false, Set.of(), true);
    assertThat(policy(off, "").mailReady()).as("mock 메일").isFalse();

    given(mail.deliversForReal()).willReturn(true);
    assertThat(policy(off, "").mailReady()).isTrue();
  }

  @Test
  void 회원을_정하면_그_회원에게만_연다() {
    given(mail.deliversForReal()).willReturn(true);
    AutoPaymentPolicy policy =
        policy(
            new TrupassProperties.AutoPayment(true, Set.of(1L, 2L), true), "https://trupass.test");
    assertThat(policy.openFor(1L)).isTrue();
    assertThat(policy.openFor(3L)).isFalse();
  }

  @Test
  void 끄면_검색_중이거나_메일을_준비하던_자동_결제도_결제하지_않고_끝낸다() {
    AutoPaymentStore store = mock(AutoPaymentStore.class);
    AutoPayment waiting =
        new AutoPayment(
            1L,
            10L,
            1,
            List.of(3L),
            1_000_000,
            3,
            new TermsSignature("aps_1", "{}", "{}", 5L, "file#0", "00"),
            NOW);
    given(store.waiting()).willReturn(List.of(waiting));
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    AutoPaymentPolicy on =
        policy(new TrupassProperties.AutoPayment(true, Set.of(), false), "https://trupass.test");
    new AutoPaymentWatcher(store, on, clock).watch();
    verify(store, never()).skip(any(), any());

    AutoPaymentPolicy off =
        policy(new TrupassProperties.AutoPayment(false, Set.of(), false), "https://trupass.test");
    new AutoPaymentWatcher(store, off, clock).watch();
    verify(store).skip(waiting.getId(), AutoPaymentReason.FEATURE_OFF);
  }

  private AutoPaymentPolicy policy(TrupassProperties.AutoPayment settings, String appUrl) {
    TrupassProperties properties = mock(TrupassProperties.class);
    given(properties.autoPayment()).willReturn(settings);
    given(properties.documents()).willReturn(new TrupassProperties.Documents(true, appUrl, null));
    return new AutoPaymentPolicy(properties, mail);
  }
}
