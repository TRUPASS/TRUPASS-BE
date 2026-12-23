package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTrip;
import com.trupass.core.domain.document.dto.DocumentResDTO;
import com.trupass.core.domain.document.entity.DocumentMail;
import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.document.entity.enums.MailStatus;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** 여행 문서함: 문서 목록과 메일 상태, PDF 내려받기, 메일 다시 보내기. */
@Service
public class DocumentService {

  /** 내려받을 PDF. */
  public record PdfFile(String fileName, byte[] content) {}

  private final CheckoutTripService checkoutTripService;
  private final TripDocumentWriter documentWriter;
  private final DocumentMailStore mailStore;

  public DocumentService(
      CheckoutTripService checkoutTripService,
      TripDocumentWriter documentWriter,
      DocumentMailStore mailStore) {
    this.checkoutTripService = checkoutTripService;
    this.documentWriter = documentWriter;
    this.mailStore = mailStore;
  }

  /**
   * 받을 수 있는 문서와 마지막 메일 상태. 확인 중이거나 취소하는 중인 예약이면 문서는 빈 목록이고, 취소한 여행이면 영수증만 준다.
   *
   * @throws GeneralException 내 여행에 없으면 {@code TRIP404_1}
   */
  public DocumentResDTO.TripDocuments list(Long userId, Long tripId) {
    BookedDetail detail = booked(userId, tripId);
    List<DocumentResDTO.TripDocument> documents =
        available(detail.booked()).stream()
            .map(t -> new DocumentResDTO.TripDocument(t, t.title(), fileName(detail, t)))
            .toList();
    return new DocumentResDTO.TripDocuments(
        documents, mailStore.latest(tripId).map(DocumentService::mail).orElse(null));
  }

  /**
   * PDF. {@code type}이 없으면 받을 수 있는 모든 문서를 한 파일에 담는다.
   *
   * @throws GeneralException 내 여행에 없으면 {@code TRIP404_1}, 확인 중인 예약이면 {@code DOCUMENT409_1}, 취소하는
   *     중이면 {@code DOCUMENT409_2}, 취소한 여행의 확정서면 {@code DOCUMENT409_3}
   */
  public PdfFile pdf(Long userId, Long tripId, @Nullable DocumentType type) {
    BookedDetail detail = settled(userId, tripId);
    List<DocumentType> available = available(detail.booked());
    if (type != null && !available.contains(type)) {
      throw new GeneralException(DocumentErrorCode.CANCELLED);
    }
    List<DocumentType> types = type == null ? available : List.of(type);
    return new PdfFile(
        fileName(detail, type),
        documentWriter.write(detail, checkoutTripService.travelers(tripId), types));
  }

  /**
   * 확정 메일(취소한 여행이면 취소 메일)을 가입 이메일로 다시 보낸다. 대기열에 적기만 하고 뒤에서 보낸다.
   *
   * @throws GeneralException 내 여행에 없으면 {@code TRIP404_1}, 확인 중인 예약이면 {@code DOCUMENT409_1}, 취소하는
   *     중이면 {@code DOCUMENT409_2}, 하루 한도를 넘으면 {@code DOCUMENT429_1}
   */
  public DocumentResDTO.TripMail resend(Long userId, Long tripId) {
    settled(userId, tripId);
    return mail(mailStore.requestResend(userId, tripId));
  }

  /** 예: {@code trupass-TP-20261130-0417-receipt.pdf}. 모든 문서를 담은 파일은 종류를 붙이지 않는다. */
  static String fileName(BookedDetail detail, @Nullable DocumentType type) {
    return "trupass-"
        + detail.booked().checkout().orderNo()
        + (type == null ? "" : "-" + type.fileSuffix())
        + ".pdf";
  }

  /** 그 여행에서 지금 받을 수 있는 문서. */
  static List<DocumentType> available(BookedTrip booked) {
    if (booked.underReview() || booked.cancelling()) {
      return List.of();
    }
    return booked.cancelled() ? DocumentType.AFTER_CANCELLATION : List.of(DocumentType.values());
  }

  /** 확정됐거나 취소가 끝나 문서를 줄 수 있는 여행. */
  private BookedDetail settled(Long userId, Long tripId) {
    BookedDetail detail = booked(userId, tripId);
    if (detail.booked().underReview()) {
      throw new GeneralException(DocumentErrorCode.UNDER_REVIEW);
    }
    if (detail.booked().cancelling()) {
      throw new GeneralException(DocumentErrorCode.CANCELLING);
    }
    return detail;
  }

  private BookedDetail booked(Long userId, Long tripId) {
    return checkoutTripService
        .booked(userId, tripId)
        .orElseThrow(() -> new GeneralException(TripErrorCode.TRIP_NOT_FOUND));
  }

  private static DocumentResDTO.TripMail mail(DocumentMail mail) {
    return new DocumentResDTO.TripMail(
        mail.getStatus(),
        mail.getCreatedAt(),
        mail.getStatus() == MailStatus.SENT ? mail.getFinishedAt() : null);
  }
}
