package com.trupass.core.domain.ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.ledger.entity.LedgerEntry;
import com.trupass.core.domain.ledger.entity.enums.LedgerAccount;
import com.trupass.core.domain.ledger.entity.enums.LedgerEntryType;
import com.trupass.core.domain.ledger.repository.LedgerEntryRepository;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 원장 기록: 분개 계정, 같은 키의 재기록, 어긋난 재기록. 잔액 계산은 {@code CheckoutFlowTest}가 실제 DB로 본다. */
class LedgerServiceTest {
  private static final IdempotencyKey KEY = IdempotencyKey.of("co_1", "A", "PAY");
  private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

  private final LedgerEntryRepository repository = mock(LedgerEntryRepository.class);
  private final LedgerService service = new LedgerService(repository);

  @Test
  void 종류에_맞는_차변과_대변으로_적는다() {
    given(repository.findByEntryKey(KEY.value())).willReturn(Optional.empty());

    record(1_000);

    var saved = ArgumentCaptor.forClass(LedgerEntry.class);
    verify(repository).save(saved.capture());
    assertThat(saved.getValue().getDebitAccount()).isEqualTo(LedgerAccount.CUSTOMER_DEPOSIT);
    assertThat(saved.getValue().getCreditAccount()).isEqualTo(LedgerAccount.MERCHANT_BALANCE);
    assertThat(saved.getValue().getAmount()).isEqualTo(1_000);
    assertThat(saved.getValue().getEntryKey()).isEqualTo("co_1:A:PAY");
  }

  @Test
  void 같은_키로_다시_적으면_넘기고_금액이_다르면_던진다() {
    given(repository.findByEntryKey(KEY.value()))
        .willReturn(
            Optional.of(
                new LedgerEntry(
                    KEY.value(),
                    7L,
                    LedgerEntryType.MERCHANT_PAYMENT,
                    "A",
                    Money.krw(1_000),
                    "h_1",
                    AT)));

    record(1_000);
    assertThatThrownBy(() -> record(2_000)).isInstanceOf(IllegalStateException.class);
    verify(repository, never()).save(any());
  }

  private void record(long amount) {
    service.record(KEY, 7L, LedgerEntryType.MERCHANT_PAYMENT, "A", Money.krw(amount), "h_1", AT);
  }
}
