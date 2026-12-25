package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTraveler;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.document.entity.enums.MailReason;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.document.service.DocumentMailStore.Claim;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 대기열의 메일을 보낸다. {@code trupass.documents.mail.send-interval}(기본 10초)마다 보낼 차례인 메일을 찾는다.
 *
 * <p>서버가 여러 대여도 한 통은 한 서버만 맡는다. 다만 발송 서비스가 받은 뒤 결과를 적기 전에 서버가 꺼지거나 응답을 잃으면 다시 보내므로, 드물게 같은 메일이 두 통
 * 갈 수 있다(빠지는 것보다 낫다).
 */
@Component
class DocumentMailSender {
  private static final Logger log = LoggerFactory.getLogger(DocumentMailSender.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final DocumentMailStore store;
  private final CheckoutTripService checkoutTripService;
  private final UserService userService;
  private final TripDocumentWriter documentWriter;
  private final ConfirmationMail confirmationMail;
  private final ReminderMail reminderMail;
  private final MailClient mailClient;
  private final Clock clock;
  private final AtomicBoolean sending = new AtomicBoolean();

  DocumentMailSender(
      DocumentMailStore store,
      CheckoutTripService checkoutTripService,
      UserService userService,
      TripDocumentWriter documentWriter,
      ConfirmationMail confirmationMail,
      ReminderMail reminderMail,
      MailClient mailClient,
      Clock clock) {
    this.store = store;
    this.checkoutTripService = checkoutTripService;
    this.userService = userService;
    this.documentWriter = documentWriter;
    this.confirmationMail = confirmationMail;
    this.reminderMail = reminderMail;
    this.mailClient = mailClient;
    this.clock = clock;
  }

  /**
   * {@code fixedDelay}를 쓰지 않는다. 가상 스레드를 켜면 {@code fixedDelay} 작업은 모두 스레드 하나에서 차례로 돌아, 발송 서비스가 느릴 때
   * 멈춘 주문을 이어 가는 작업({@code CheckoutResumer})까지 밀린다. {@code fixedRate}는 실행마다 새 스레드라 겹칠 수 있어, 앞 실행이
   * 남아 있으면 건너뛴다.
   */
  @Scheduled(
      fixedRateString = "${trupass.documents.mail.send-interval:10s}",
      initialDelayString = "${trupass.documents.mail.send-interval:10s}")
  void sendDue() {
    if (!sending.compareAndSet(false, true)) {
      return;
    }
    try {
      for (Long mailId : store.due()) {
        try {
          store.claim(mailId).ifPresent(this::send);
        } catch (RuntimeException e) {
          // 읽지 못하는 메일(이전 버전이 모르는 종류 등) 하나가 나머지를 막지 않게 한다.
          log.error("trip mail could not be handled, postponed: mail={}", mailId, e);
          store.postpone(mailId);
        }
      }
    } finally {
      sending.set(false);
    }
  }

  /** 예약 · 주소를 읽지 못한 것도 발송 실패와 같이 다룬다. 정한 간격으로 다시 보내고, 나머지 메일은 이어서 보낸다. */
  private void send(Claim claim) {
    try {
      Optional<BookedDetail> booked =
          checkoutTripService.booked(claim.userId(), claim.checkoutId());
      if (booked.isEmpty()) {
        giveUp(claim, TripErrorCode.TRIP_NOT_FOUND);
        return;
      }
      if (booked.get().booked().underReview()) {
        giveUp(claim, DocumentErrorCode.UNDER_REVIEW);
        return;
      }
      if (booked.get().booked().cancelling()) {
        // 판매자가 거절해 예약이 남을 수도, 취소가 끝날 수도 있다. 정해진 뒤에 보낸다.
        retry(claim, DocumentErrorCode.CANCELLING);
        return;
      }
      if (booked.get().booked().cancelled()
          && (claim.reason() == MailReason.CONFIRMED || claim.reason().isReminder())) {
        // 확정 · 안내 메일이 나가기 전에 취소했다. 취소 메일이 따로 있다.
        giveUp(claim, DocumentErrorCode.CANCELLED);
        return;
      }
      LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
      if (claim.reason().isReminder()
          && !today.isBefore(booked.get().booked().trip().getStartDate())) {
        giveUp(claim, DocumentErrorCode.REMINDER_TOO_LATE);
        return;
      }
      Optional<String> to = userService.findMailAddress(claim.userId());
      if (to.isEmpty()) {
        giveUp(claim, UserErrorCode.WITHDRAWN_USER);
        return;
      }
      store.sent(claim, mailClient.send(mail(claim, to.get(), booked.get(), today)));
    } catch (GeneralException e) {
      if (e.getErrorCode() == DocumentErrorCode.MAIL_REJECTED) {
        giveUp(claim, e.getErrorCode());
      } else {
        retry(claim, e.getErrorCode());
      }
    } catch (RuntimeException e) {
      log.error("trip mail could not be made: mail={}", claim.mailId(), e);
      retry(claim, GeneralErrorCode.INTERNAL_SERVER_ERROR);
    }
  }

  private MailClientReqDTO.Mail mail(Claim claim, String to, BookedDetail detail, LocalDate today) {
    List<BookedTraveler> travelers =
        checkoutTripService.travelers(detail.booked().checkout().getId());
    boolean reminder = claim.reason().isReminder();
    MailText text =
        reminder
            ? reminderMail.write(
                detail, today, checkoutTripService.passportExpiring(detail.booked().trip()))
            : confirmationMail.write(detail);
    return new MailClientReqDTO.Mail(
        to,
        text.subject(),
        text.plain(),
        text.html(),
        DocumentService.available(detail.booked()).stream()
            .filter(type -> !reminder || type != DocumentType.RECEIPT)
            .map(type ->
                new MailClientReqDTO.Attachment(
                    DocumentService.fileName(detail, type),
                    MediaType.APPLICATION_PDF_VALUE,
                    documentWriter.write(detail, travelers, List.of(type))))
            .toList());
  }

  private void retry(Claim claim, BaseErrorCode code) {
    if (store.retryLater(claim, code.getCode())) {
      log.error(
          "trip mail failed, no more retries: mail={} checkout={} error={}",
          claim.mailId(),
          claim.checkoutId(),
          code.getCode());
    }
  }

  private void giveUp(Claim claim, BaseErrorCode code) {
    store.failed(claim, code.getCode());
    log.warn(
        "trip mail not sent: mail={} checkout={} error={}",
        claim.mailId(),
        claim.checkoutId(),
        code.getCode());
  }
}
