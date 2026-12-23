package com.trupass.core.domain.trip.controller;

import com.trupass.core.domain.trip.dto.TripResDTO;
import com.trupass.core.domain.trip.service.TripService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/trips")
@Tag(name = "trips")
public class TripController {
  private final TripService tripService;

  public TripController(TripService tripService) {
    this.tripService = tripService;
  }

  @GetMapping
  @Operation(
      summary = "내 여행 목록",
      description =
          "예약이 끝난(주문이 COMPLETED 인) 여행을 다가오는 여행(upcoming, 여행 중 포함, 출발이 빠른 순)과 지난 여행(past, 최근 순)으로 "
              + "나눠 준다. 없으면 빈 배열이다. 진행 중이거나 되돌린 주문은 나오지 않는다(GET /checkouts/{checkoutId} 로 본다). 완료된 뒤 "
              + "결제가 결제사에서 취소됐거나 예약 취소를 끝내지 못한 주문은 status = UNDER_REVIEW 로 남는다. 취소하는 중이면 CANCELLING 이고, "
              + "취소한 여행은 cancelled 에 따로 준다(최근에 취소한 순). phase 와 daysUntilDeparture 는 한국 날짜로 센다.")
  public ApiResponse<TripResDTO.MyTrips> list(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(tripService.list(userId));
  }

  @GetMapping("/{tripId}")
  @Operation(
      summary = "내 여행 상세(일정 · 결제 요약)",
      description =
          "tripId 는 주문 ID 다. 내용은 주문할 때의 값이라 검색에서 조합을 바꿔도 달라지지 않는다. schedule 은 날짜별 일정의 종류만 주고 "
              + "자세한 값은 flight · stay · places 에서 읽는다. 항공 시각은 공항 현지 시각이다. 체크인 · 체크아웃 시각은 숙소 공급사가 주지 않아 "
              + "날짜만 준다. places.count 는 예약한 숙소로 받아 둔 추천 장소 수이고 0 이면 추천을 새로 받을 수 있다. 영수증 · 확정서는 "
              + "GET /trips/{tripId}/documents 로 받는다. cancellable 이면 예약 취소 버튼을 보여 준다. 취소한 여행이면 cancellation 에 환불 "
              + "금액이 있다. 없거나 남의 여행이거나 예약이 끝나지 않은 주문이면 TRIP404_1.")
  public ApiResponse<TripResDTO.TripDetail> detail(
      @LoginUserId Long userId, @PathVariable Long tripId) {
    return ApiResponse.onSuccess(tripService.detail(userId, tripId));
  }

  @GetMapping("/{tripId}/calendar")
  @Operation(
      summary = "여행 일정 캘린더 파일(.ics)",
      description =
          "가는 편 · 오는 편(시각이 있는 일정)과 숙소(종일 일정)를 담은 iCalendar 파일이다. 휴대폰 · 구글 · 애플 캘린더에 담을 수 있다. 성공하면 "
              + "ApiResponse 로 감싸지 않은 text/calendar 이고, 실패하면 다른 API 처럼 JSON 이다. Authorization 헤더가 필요해 링크로 바로 열 "
              + "수 없다(받아서 blob 으로 저장한다). 파일 이름은 trupass-{orderNo}.ics 를 쓴다. 예약번호와 여행자 이름은 넣지 않는다. 내 여행에 "
              + "없으면 TRIP404_1, 취소했거나 취소하는 중이거나 확인 중인 여행이면 TRIP409_1.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "200",
      content = @Content(mediaType = "text/calendar", schema = @Schema(type = "string")))
  public ResponseEntity<byte[]> calendar(@LoginUserId Long userId, @PathVariable Long tripId) {
    TripService.CalendarFile file = tripService.calendar(userId, tripId);
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "calendar", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(file.fileName()).build().toString())
        .body(file.content().getBytes(StandardCharsets.UTF_8));
  }
}
