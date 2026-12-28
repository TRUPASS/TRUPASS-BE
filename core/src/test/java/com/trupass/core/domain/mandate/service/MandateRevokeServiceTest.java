package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

class MandateRevokeServiceTest {

  private static final Long USER_ID = 1L;
  private static final Long MANDATE_ID = 7L;
  private static final Long CARD_ID = 3L;
  // KST 2026-12-01 11:10
  private static final Instant NOW = Instant.parse("2026-12-01T02:10:00Z");
  private static final LocalDate VALID_UNTIL = LocalDate.parse("2027-11-09");

  private final MandateRepository mandateRepository = mock(MandateRepository.class);
  private final PaymentMethodService paymentMethodService = mock(PaymentMethodService.class);

  @Test
  void 폐기하면_REVOKED와_폐기_시각을_남기고_카드_연결을_푼다() {
    Mandate mandate = mandate();
    given(mandateRepository.findForUpdate(MANDATE_ID, USER_ID)).willReturn(Optional.of(mandate));

    MandateResDTO.Revoked revoked = service(NOW).revoke(USER_ID, MANDATE_ID);

    assertThat(revoked)
        .isEqualTo(new MandateResDTO.Revoked(MANDATE_ID, MandateStatus.REVOKED, NOW));
    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.REVOKED);
    assertThat(mandate.getRevokedAt()).isEqualTo(NOW);
    InOrder order = inOrder(mandateRepository, paymentMethodService);
    order.verify(mandateRepository).save(mandate);
    order.verify(paymentMethodService).unlinkMandate(USER_ID, CARD_ID, MANDATE_ID);
  }

  @Test
  void 유효기간_마지막_날에도_폐기할_수_있다() {
    given(mandateRepository.findForUpdate(MANDATE_ID, USER_ID)).willReturn(Optional.of(mandate()));

    // KST 2027-11-09 23:59
    Instant lastMinute = Instant.parse("2027-11-09T14:59:00Z");
    MandateResDTO.Revoked revoked = service(lastMinute).revoke(USER_ID, MANDATE_ID);

    assertThat(revoked.status()).isEqualTo(MandateStatus.REVOKED);
    assertThat(revoked.revokedAt()).isEqualTo(lastMinute);
  }

  @Test
  void 이미_폐기한_권한이면_MANDATE409_1이고_그대로_둔다() {
    Mandate mandate = mandate();
    Instant first = Instant.parse("2026-11-20T00:00:00Z");
    mandate.close(LocalDate.parse("2026-11-20"), first);
    given(mandateRepository.findForUpdate(MANDATE_ID, USER_ID)).willReturn(Optional.of(mandate));

    assertClosed(() -> service(NOW).revoke(USER_ID, MANDATE_ID));
    assertThat(mandate.getRevokedAt()).isEqualTo(first);
    verify(mandateRepository, never()).save(any());
    verifyNoInteractions(paymentMethodService);
  }

  @Test
  void 유효기간이_지난_권한이면_MANDATE409_1이다() {
    Mandate mandate = mandate();
    given(mandateRepository.findForUpdate(MANDATE_ID, USER_ID)).willReturn(Optional.of(mandate));

    // KST 2027-11-10 00:00. 행은 아직 ACTIVE다(만료 배치가 없다)
    assertClosed(() -> service(Instant.parse("2027-11-09T15:00:00Z")).revoke(USER_ID, MANDATE_ID));
    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.ACTIVE);
    verify(mandateRepository, never()).save(any());
    verifyNoInteractions(paymentMethodService);
  }

  @Test
  void 없거나_남의_권한이면_MANDATE404_1이다() {
    given(mandateRepository.findForUpdate(MANDATE_ID, USER_ID)).willReturn(Optional.empty());

    assertThatThrownBy(() -> service(NOW).revoke(USER_ID, MANDATE_ID))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.MANDATE_NOT_FOUND));
    verifyNoInteractions(paymentMethodService);
  }

  @Test
  void 탈퇴하면_유효한_권한을_폐기하고_카드_연결을_푼다() {
    Mandate mandate = mandate();
    given(mandateRepository.findActiveForUpdate(USER_ID)).willReturn(Optional.of(mandate));

    service(NOW).onUserWithdrawn(new UserWithdrawnEvent(USER_ID));

    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.REVOKED);
    assertThat(mandate.getRevokedAt()).isEqualTo(NOW);
    InOrder order = inOrder(mandateRepository, paymentMethodService);
    order.verify(mandateRepository).save(mandate);
    order.verify(paymentMethodService).unlinkMandate(USER_ID, CARD_ID, MANDATE_ID);
  }

  @Test
  void 탈퇴할_때_유효기간이_지난_ACTIVE_권한은_EXPIRED로_끝낸다() {
    Mandate mandate = mandate();
    given(mandateRepository.findActiveForUpdate(USER_ID)).willReturn(Optional.of(mandate));

    // KST 2027-11-10 00:00
    service(Instant.parse("2027-11-09T15:00:00Z")).onUserWithdrawn(new UserWithdrawnEvent(USER_ID));

    assertThat(mandate.getStatus()).isEqualTo(MandateStatus.EXPIRED);
    assertThat(mandate.getRevokedAt()).isNull();
  }

  @Test
  void 탈퇴할_때_유효한_권한이_없으면_아무것도_하지_않는다() {
    given(mandateRepository.findActiveForUpdate(USER_ID)).willReturn(Optional.empty());

    service(NOW).onUserWithdrawn(new UserWithdrawnEvent(USER_ID));

    verify(mandateRepository, never()).save(any());
    verifyNoInteractions(paymentMethodService);
  }

  private static void assertClosed(Runnable revoke) {
    assertThatThrownBy(revoke::run)
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.MANDATE_ALREADY_CLOSED));
  }

  private MandateRevokeService service(Instant now) {
    return new MandateRevokeService(
        mandateRepository, paymentMethodService, Clock.fixed(now, ZoneOffset.UTC));
  }

  private static Mandate mandate() {
    Mandate mandate =
        new Mandate(
            USER_ID,
            CARD_ID,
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
                Instant.parse("2026-11-10T05:07:00Z")));
    ReflectionTestUtils.setField(mandate, "id", MANDATE_ID);
    return mandate;
  }
}
