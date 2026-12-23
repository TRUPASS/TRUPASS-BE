package com.trupass.core.domain.document.controller;

import com.trupass.core.domain.document.dto.DocumentResDTO;
import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.document.service.DocumentService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/trips/{tripId}/documents")
@Tag(name = "trips")
public class DocumentController {
  private final DocumentService documentService;

  public DocumentController(DocumentService documentService) {
    this.documentService = documentService;
  }

  @GetMapping
  @Operation(
      summary = "여행 문서함(문서 목록 · 메일 상태)",
      description =
          "결제 영수증(RECEIPT) · 항공 예약 확정서(FLIGHT) · 숙소 예약 확정서(STAY). 예약이 확정되면 세 문서를 붙인 메일 한 통을 가입 "
              + "이메일로 보낸다. mail.status: PENDING(보내는 중 · 다시 시도 중), SENT(발송 서비스가 받음), SIMULATED(서버의 메일 "
              + "연동이 mock이라 실제로 보내지 않음. 보냈다고 쓰지 않는다), FAILED(못 보냄. 다시 보내기를 권한다). 보낸 적이 없으면 mail 은 "
              + "null. 확인 중(UNDER_REVIEW)이거나 취소하는 중(CANCELLING)인 예약이면 documents 가 빈 목록이고, 취소한 여행(CANCELLED)이면 "
              + "환불 내역이 있는 영수증만 준다. 취소가 끝나면 취소 메일을 보낸다. 내 여행에 없으면 TRIP404_1.")
  public ApiResponse<DocumentResDTO.TripDocuments> list(
      @LoginUserId Long userId, @PathVariable Long tripId) {
    return ApiResponse.onSuccess(documentService.list(userId, tripId));
  }

  @GetMapping("/pdf")
  @Operation(
      summary = "여행 문서 PDF 내려받기",
      description =
          "type 이 없으면 모든 문서를 한 파일에 담는다. 성공하면 ApiResponse 로 감싸지 않은 PDF 이고, 실패하면 다른 API 처럼 JSON 이다. "
              + "Authorization 헤더가 필요해 링크로 바로 열 수 없다(받아서 blob 으로 저장한다). 파일 이름은 문서함의 fileName 을 쓴다. "
              + "내 여행에 없으면 TRIP404_1, 확인 중인 예약이면 DOCUMENT409_1, 취소하는 중이면 DOCUMENT409_2, 취소한 여행의 확정서를 "
              + "달라고 하면 DOCUMENT409_3.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "200",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PDF_VALUE,
              schema = @Schema(type = "string", format = "binary")))
  public ResponseEntity<byte[]> pdf(
      @LoginUserId Long userId,
      @PathVariable Long tripId,
      @RequestParam(required = false) @Nullable DocumentType type) {
    DocumentService.PdfFile file = documentService.pdf(userId, tripId, type);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_PDF)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(file.fileName()).build().toString())
        .body(file.content());
  }

  @PostMapping("/mail")
  @Operation(
      summary = "예약 확정 메일 다시 보내기",
      description =
          "가입 이메일로 다시 보낸다. 대기열에 넣고 바로 답하므로 mail.status 는 PENDING 이다. 결과는 문서함을 다시 읽어 본다. 이미 보내는 중이면 "
              + "새로 넣지 않고 그 메일을 돌려준다. 여행마다 24시간에 5번까지다(DOCUMENT429_1). 내 여행에 없으면 TRIP404_1, 확인 중인 "
              + "예약이면 DOCUMENT409_1, 취소하는 중이면 DOCUMENT409_2. 취소한 여행이면 취소 메일을 보낸다.")
  public ApiResponse<DocumentResDTO.TripMail> resend(
      @LoginUserId Long userId, @PathVariable Long tripId) {
    return ApiResponse.onSuccess(documentService.resend(userId, tripId));
  }
}
