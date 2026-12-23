package com.trupass.core.domain.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public final class NotificationReqDTO {
  private NotificationReqDTO() {}

  /** {@code POST /notifications/read}. */
  public record ReadNotifications(
      @Schema(description = "화면에 보인 가장 최근 알림의 notificationId. 이 알림과 그 전 알림을 모두 읽은 것으로 한다")
          @NotNull
          @Positive
          Long upTo) {}
}
