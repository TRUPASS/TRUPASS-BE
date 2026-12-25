package com.trupass.core.domain.notification.controller;

import com.trupass.core.domain.notification.dto.NotificationReqDTO;
import com.trupass.core.domain.notification.dto.NotificationResDTO;
import com.trupass.core.domain.notification.service.NotificationService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/notifications")
@Tag(name = "notifications")
public class NotificationController {
  private final NotificationService notificationService;

  public NotificationController(NotificationService notificationService) {
    this.notificationService = notificationService;
  }

  @GetMapping
  @Operation(
      summary = "내 알림",
      description =
          "예약 확정 · 실패 · 확인 중 · 취소 결과, 출발 전 안내(일주일 전 · 하루 전), 결제하지 않고 끝난 AI 자동 결제를 최근 순으로 size 건(기본 20, 1–50) 준다. 다음 쪽은 nextBefore 를 before 에 넣어 "
              + "읽는다. 읽어도 읽음으로 바뀌지 않으므로, 목록을 보여 준 뒤 POST /notifications/read 를 부른다.")
  public ApiResponse<NotificationResDTO.NotificationPage> list(
      @LoginUserId Long userId,
      @RequestParam(required = false) @Min(1) @Nullable Long before,
      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
    return ApiResponse.onSuccess(notificationService.list(userId, before, size));
  }

  @GetMapping("/unread-count")
  @Operation(summary = "읽지 않은 알림 수", description = "화면 위 종에 표시한다. 화면을 옮길 때마다 읽는다.")
  public ApiResponse<NotificationResDTO.UnreadCount> unreadCount(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(notificationService.unreadCount(userId));
  }

  @PostMapping("/read")
  @Operation(
      summary = "알림 읽음",
      description = "upTo 와 그 전 알림을 모두 읽은 것으로 하고 남은 수를 준다. 목록을 보는 동안 새로 온 알림은 읽음이 되지 않는다.")
  public ApiResponse<NotificationResDTO.UnreadCount> read(
      @LoginUserId Long userId, @Valid @RequestBody NotificationReqDTO.ReadNotifications request) {
    return ApiResponse.onSuccess(notificationService.read(userId, request.upTo()));
  }
}
