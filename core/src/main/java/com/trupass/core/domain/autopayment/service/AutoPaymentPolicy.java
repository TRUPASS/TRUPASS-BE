package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.document.service.AccountMailService;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 자동 결제를 여는 설정과 시간 규칙. */
@Component
class AutoPaymentPolicy {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentPolicy.class);

  /** 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간. 결제 권한에 서명한 내용({@code AUTO_AFTER_NOTICE})이라 설정으로 두지 않는다. */
  static final Duration WAIT = Duration.ofMinutes(3);

  /** 검색이 끝난 뒤 안내 메일을 보내야 하는 기한. */
  static final Duration NOTICE_LIMIT = Duration.ofMinutes(2);

  /** 3분을 다 센 뒤 결제를 시작하기까지 견적에 남아 있어야 하는 시간. */
  static final Duration QUOTE_MARGIN = Duration.ofSeconds(30);

  private final boolean mailReady;
  private final boolean open;
  private final Set<Long> userIds;

  AutoPaymentPolicy(TrupassProperties properties, AccountMailService accountMailService) {
    TrupassProperties.AutoPayment settings = properties.autoPayment();
    boolean linkable = !properties.documents().appUrl().isBlank();
    this.mailReady = !settings.mailRequired() || accountMailService.deliversForReal();
    this.open = settings.enabled() && linkable && mailReady;
    this.userIds = settings.userIds();
    if (settings.enabled() && !open) {
      log.warn("자동 결제를 켰지만 열지 않는다: app-url 있음={}, 메일 발송 가능={}", linkable, mailReady);
    }
  }

  /** 지금 메일을 보내면 3분을 다 세기 전에 견적이 만료되는가. */
  static boolean quoteTooShort(Instant expiresAt, Instant now) {
    return expiresAt.isBefore(now.plus(WAIT).plus(QUOTE_MARGIN));
  }

  /** 이 회원에게 자동 결제를 열었는가. 닫혀 있으면 켤 수 없고, 기다리던 것도 결제하지 않는다. */
  boolean openFor(Long userId) {
    return open && (userIds.isEmpty() || userIds.contains(userId));
  }

  /** 메일이 실제로 나가는가. 아니면 쌓인 결과 메일을 보낸 것으로 치지 않고 남겨 둔다. 기능을 꺼도 이미 끝난 것은 알린다. */
  boolean mailReady() {
    return mailReady;
  }
}
