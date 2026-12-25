package com.trupass.core.domain.notification.dto;

import com.trupass.core.domain.notification.entity.enums.NotificationType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class NotificationResDTO {
  private NotificationResDTO() {}

  @Schema(description = "알림 목록")
  public record NotificationPage(
      @Schema(description = "최근 순") List<NotificationItem> items,
      @Schema(description = "읽지 않은 알림 수(이 쪽에 없는 것도 센다)") long unreadCount,
      @Schema(description = "다음 쪽을 읽을 때 before 에 넣는 값. 더 없으면 null", nullable = true)
          @Nullable Long nextBefore) {}

  @Schema(description = "알림 한 건. 문장은 화면이 type 으로 만든다")
  public record NotificationItem(
      Long notificationId,
      NotificationType type,
      @Schema(
              description =
                  "무엇에 대한 알림인지(주문 이름, 패스키 알림이면 \"패스키 초기화\", 견적을 받기 전에 끝난 자동 결제면 \"AI 자동 결제\")",
              example = "도쿄 3박 4일")
          String subject,
      @Schema(
              description =
                  "주문 ID. BOOKING_FAILED 와 BOOKING_UNDER_REVIEW 는 내 여행에 없을 수 있어 주문 진행 화면으로, 나머지는 내 여행 상세"
                      + "(tripId 와 같다)로 보낸다. PASSKEY_RESET_ 으로 시작하는 알림은 null 이고 패스키 관리 화면으로, AUTO_PAYMENT_NOT_PAID 도 "
                      + "null 이고 searchId 의 검색 결과 화면으로 보낸다",
              nullable = true)
          @Nullable Long checkoutId,
      @Schema(description = "검색 ID. AUTO_PAYMENT_NOT_PAID 일 때만 있다", nullable = true)
          @Nullable Long searchId,
      Instant createdAt,
      boolean read) {}

  @Schema(description = "읽지 않은 알림 수")
  public record UnreadCount(long unreadCount) {}
}
