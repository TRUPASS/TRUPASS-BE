package com.trupass.core.domain.document.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.entity.enums.MailReason;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class DocumentMailSenderTest {
  private static final DocumentMailStore.Claim FIRST =
      new DocumentMailStore.Claim(1L, 417L, 10L, MailReason.CONFIRMED, 1);
  private static final DocumentMailStore.Claim SECOND =
      new DocumentMailStore.Claim(2L, 418L, 20L, MailReason.CONFIRMED, 1);
  private static final MailClientResDTO.Accepted ACCEPTED =
      new MailClientResDTO.Accepted("m-1", true);

  private final DocumentMailStore store = mock(DocumentMailStore.class);
  private final CheckoutTripService trips = mock(CheckoutTripService.class);
  private final UserService users = mock(UserService.class);
  private final TripDocumentWriter writer = mock(TripDocumentWriter.class);
  private final MailClient mailClient = mock(MailClient.class);
  private final DocumentMailSender sender =
      new DocumentMailSender(
          store,
          trips,
          users,
          writer,
          new ConfirmationMail(TripDocumentWriterTest.properties(true, "")),
          new ReminderMail(TripDocumentWriterTest.properties(true, "")),
          mailClient,
          Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    given(store.due()).willReturn(List.of(1L, 2L));
    given(store.claim(1L)).willReturn(Optional.of(FIRST));
    given(store.claim(2L)).willReturn(Optional.of(SECOND));
    var detail = TripDocumentWriterTest.detail("신주쿠 호텔", null, true);
    given(trips.booked(any(), any())).willReturn(Optional.of(detail));
    given(users.findMailAddress(any())).willReturn(Optional.of("to@example.com"));
    given(writer.write(any(), anyList(), anyList())).willReturn(new byte[] {1});
    given(mailClient.send(any())).willReturn(ACCEPTED);
  }

  @Test
  void 예약을_읽지_못해도_정한_간격으로_다시_보내고_나머지_메일은_보낸다() {
    given(trips.booked(10L, 417L)).willThrow(new DataAccessResourceFailureException("db"));

    sender.sendDue();

    verify(store).retryLater(FIRST, GeneralErrorCode.INTERNAL_SERVER_ERROR.getCode());
    verify(store).sent(SECOND, ACCEPTED);
  }

  @Test
  void 받는_주소를_읽지_못해도_정한_간격으로_다시_보내고_나머지_메일은_보낸다() {
    given(users.findMailAddress(10L)).willThrow(new DataAccessResourceFailureException("db"));

    sender.sendDue();

    verify(store).retryLater(FIRST, GeneralErrorCode.INTERNAL_SERVER_ERROR.getCode());
    verify(store).sent(SECOND, ACCEPTED);
  }
}
