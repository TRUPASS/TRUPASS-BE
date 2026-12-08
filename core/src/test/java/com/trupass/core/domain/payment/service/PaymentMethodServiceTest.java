package com.trupass.core.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.entity.PaymentCustomer;
import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.CardType;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.repository.PaymentCustomerRepository;
import com.trupass.core.domain.payment.repository.PaymentMethodRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PaymentMethodServiceTest {
  private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

  private final PaymentClient paymentClient = mock(PaymentClient.class);
  private final PaymentCustomerRepository customerRepository =
      mock(PaymentCustomerRepository.class);
  private final PaymentMethodRepository paymentMethodRepository =
      mock(PaymentMethodRepository.class);
  private final PaymentMethodService service =
      new PaymentMethodService(
          paymentClient,
          customerRepository,
          paymentMethodRepository,
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void 저장에_실패하면_발급한_billing_key를_폐기하고_예외를_그대로_던진다() {
    PaymentCustomer customer = PaymentCustomer.create(1L, NOW);
    given(customerRepository.findById(1L)).willReturn(Optional.of(customer));
    given(paymentClient.issueBillingKey(any()))
        .willReturn(
            new PaymentClientResDTO.BillingKey(
                "mock_bk_1", "목업카드", PaymentClientResDTO.CardType.CREDIT, "4821", 12, 2029, NOW));
    given(paymentMethodRepository.save(any())).willThrow(new IllegalStateException("DB 오류"));

    assertThatThrownBy(() ->
            service.register(
                1L, new PaymentMethodReqDTO.Register("bln_1", customer.getCustomerKey())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("DB 오류");

    verify(paymentClient)
        .revokeBillingKey(
            new PaymentClientReqDTO.RevokeBillingKey("mock_bk_1", customer.getCustomerKey()));
  }

  @Test
  void 고객_키가_다르면_PG를_부르지_않는다() {
    given(customerRepository.findById(1L)).willReturn(Optional.of(PaymentCustomer.create(1L, NOW)));

    assertThatThrownBy(
            () -> service.register(1L, new PaymentMethodReqDTO.Register("bln_1", "tp_cus_other")))
        .hasMessage("고객 키가 올바르지 않습니다.");

    verify(paymentClient, never()).issueBillingKey(any());
  }

  @Test
  void 삭제는_복호화한_billing_key와_고객_키로_PG에서_폐기한_뒤_DELETED로_저장한다() {
    PaymentCustomer customer = PaymentCustomer.create(1L, NOW);
    PaymentMethod card = card();
    given(paymentMethodRepository.findByIdAndUserIdAndStatus(3L, 1L, PaymentMethodStatus.ACTIVE))
        .willReturn(Optional.of(card));
    given(customerRepository.findById(1L)).willReturn(Optional.of(customer));

    service.delete(1L, 3L);

    verify(paymentClient)
        .revokeBillingKey(
            new PaymentClientReqDTO.RevokeBillingKey("mock_bk_1", customer.getCustomerKey()));
    verify(paymentMethodRepository).save(card);
    assertThat(card.getStatus()).isEqualTo(PaymentMethodStatus.DELETED);
    assertThat(card.getDeletedAt()).isEqualTo(NOW);
  }

  @Test
  void PG_폐기가_실패하면_카드는_ACTIVE로_남고_저장하지_않는다() {
    PaymentMethod card = card();
    given(paymentMethodRepository.findByIdAndUserIdAndStatus(3L, 1L, PaymentMethodStatus.ACTIVE))
        .willReturn(Optional.of(card));
    given(customerRepository.findById(1L)).willReturn(Optional.of(PaymentCustomer.create(1L, NOW)));
    willThrow(new GeneralException(PaymentErrorCode.PG_UNAVAILABLE))
        .given(paymentClient)
        .revokeBillingKey(any());

    assertThatThrownBy(() -> service.delete(1L, 3L))
        .isInstanceOf(GeneralException.class)
        .hasMessage(PaymentErrorCode.PG_UNAVAILABLE.getMessage());

    assertThat(card.getStatus()).isEqualTo(PaymentMethodStatus.ACTIVE);
    verify(paymentMethodRepository, never()).save(any());
  }

  @Test
  void 내_ACTIVE_결제수단이_아니면_PG를_부르지_않고_404() {
    given(paymentMethodRepository.findByIdAndUserIdAndStatus(3L, 1L, PaymentMethodStatus.ACTIVE))
        .willReturn(Optional.empty());

    assertThatThrownBy(() -> service.delete(1L, 3L))
        .isInstanceOf(GeneralException.class)
        .hasMessage(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND.getMessage());

    verify(paymentClient, never()).revokeBillingKey(any());
  }

  @Test
  void 결제_권한에_묶을_내_카드_한_건을_카드_정보만_담아_돌려준다() {
    given(paymentMethodRepository.findByIdAndUserIdAndStatus(3L, 1L, PaymentMethodStatus.ACTIVE))
        .willReturn(Optional.of(card()));

    var info = service.activeCard(1L, 3L);

    assertThat(info.cardCompany()).isEqualTo("목업카드");
    assertThat(info.cardLast4()).isEqualTo("4821");
    assertThat(info.cardType()).isEqualTo(CardType.CREDIT);
    assertThat(info.status()).isEqualTo(PaymentMethodStatus.ACTIVE);
  }

  @Test
  void 내_ACTIVE_결제수단이_아니면_결제_권한에_묶을_수_없다() {
    given(paymentMethodRepository.findByIdAndUserIdAndStatus(3L, 1L, PaymentMethodStatus.ACTIVE))
        .willReturn(Optional.empty());

    assertThatThrownBy(() -> service.activeCard(1L, 3L))
        .isInstanceOf(GeneralException.class)
        .hasMessage(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND.getMessage());
  }

  private static PaymentMethod card() {
    return new PaymentMethod(1L, "mock_bk_1", "목업카드", CardType.CREDIT, "4821", 12, 2029, NOW);
  }
}
