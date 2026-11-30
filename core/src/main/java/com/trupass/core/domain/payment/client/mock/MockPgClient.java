package com.trupass.core.domain.payment.client.mock;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 인프로세스 Mock PG. 실제 PG 없이 결제 흐름과 실패 경로를 확인한다. 상태는 메모리에만 있어서 재시작하면 사라진다.
 *
 * <p>빌링키 발급은 authKey 접두어로 결과를 고른다.
 *
 * <ul>
 *   <li>{@code fail_}: PG가 카드 등록을 거절한다(PAYMENT422_3).
 *   <li>{@code timeout_}: PG 응답 시간 초과(PAYMENT504_1).
 *   <li>{@code error_}: PG 서버 오류(PAYMENT502_1).
 *   <li>{@code check_}: 체크카드로 발급한다. 그 밖에는 신용카드다.
 * </ul>
 *
 * <p>토스처럼 authKey는 한 번만 쓸 수 있고, 다시 쓰면 거절한다.
 *
 * <p>자동결제는 폐기되지 않은 billing key를 발급받은 고객이 쓸 때만 승인한다. 금액이 {@value #REJECT_AMOUNT}원이면 카드
 * 거절(PAYMENT422_1)을 흉내 낸다. 같은 멱등 키로 다시 보내면 처음 결과(승인이든 거절이든)를 그대로 돌려준다.
 */
public class MockPgClient implements PaymentClient {
  static final String BILLING_KEY_PREFIX = "mock_bk_";
  static final String CARD_COMPANY = "목업카드";
  static final String PAYMENT_ID_PREFIX = "mock_pay_";
  static final long REJECT_AMOUNT = 999_999;

  private final Clock clock;
  private final Set<String> usedAuthKeys = ConcurrentHashMap.newKeySet();

  /** 폐기되지 않은 billing key → 발급받은 고객 키. 토스처럼 billing key는 발급한 고객에게만 쓸 수 있다. */
  private final Map<String, String> activeBillingKeyOwners = new ConcurrentHashMap<>();

  /** 멱등 키 → 처음 결과(승인 또는 거절). 같은 키로 다시 보내면 요청 내용과 관계없이 처음 결과를 돌려준다. */
  private final Map<String, ChargeOutcome> outcomesByIdempotencyKey = new ConcurrentHashMap<>();

  public MockPgClient() {
    this(Clock.systemUTC());
  }

  public MockPgClient(Clock clock) {
    this.clock = clock;
  }

  @Override
  public PaymentClientResDTO.Approval approve(PaymentClientReqDTO.Approve request) {
    throw new UnsupportedOperationException("담당자 구현(Mock PG): 결제 승인");
  }

  @Override
  public PaymentClientResDTO.Approval approveWithBillingKey(
      PaymentClientReqDTO.ApproveWithBillingKey request) {
    ChargeOutcome outcome =
        outcomesByIdempotencyKey.computeIfAbsent(
            request.idempotencyKey().value(), key -> charge(request));
    if (outcome.rejection() != null) {
      throw new GeneralException(outcome.rejection());
    }
    return outcome.approval();
  }

  private ChargeOutcome charge(PaymentClientReqDTO.ApproveWithBillingKey request) {
    String owner = activeBillingKeyOwners.get(request.billingKey());
    if (owner == null
        || !owner.equals(request.customerKey())
        || request.amount().amount() == REJECT_AMOUNT) {
      return ChargeOutcome.rejected(PaymentErrorCode.PAYMENT_REJECTED);
    }
    return ChargeOutcome.approved(
        new PaymentClientResDTO.Approval(
            PAYMENT_ID_PREFIX + UUID.randomUUID().toString().replace("-", ""),
            request.checkoutId(),
            request.amount(),
            clock.instant()));
  }

  /** 자동결제 결과. 둘 중 하나만 값이 있다. */
  private record ChargeOutcome(PaymentClientResDTO.Approval approval, PaymentErrorCode rejection) {
    static ChargeOutcome approved(PaymentClientResDTO.Approval approval) {
      return new ChargeOutcome(approval, null);
    }

    static ChargeOutcome rejected(PaymentErrorCode rejection) {
      return new ChargeOutcome(null, rejection);
    }
  }

  @Override
  public PaymentClientResDTO.Cancellation cancel(PaymentClientReqDTO.Cancel request) {
    throw new UnsupportedOperationException("담당자 구현(Mock PG): 전체/부분 취소");
  }

  @Override
  public PaymentClientResDTO.WebhookEvent parseWebhook(PaymentClientReqDTO.Webhook webhook) {
    throw new UnsupportedOperationException("담당자 구현(Mock PG): 웹훅 해석");
  }

  @Override
  public PaymentClientResDTO.BillingKey issueBillingKey(
      PaymentClientReqDTO.IssueBillingKey request) {
    String authKey = request.authKey();
    if (authKey.startsWith("fail_")) {
      throw new GeneralException(PaymentErrorCode.BILLING_KEY_REJECTED);
    }
    if (authKey.startsWith("timeout_")) {
      throw new GeneralException(PaymentErrorCode.PG_TIMEOUT);
    }
    if (authKey.startsWith("error_")) {
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    if (!usedAuthKeys.add(authKey)) {
      throw new GeneralException(PaymentErrorCode.BILLING_KEY_REJECTED);
    }

    String billingKey = BILLING_KEY_PREFIX + UUID.randomUUID().toString().replace("-", "");
    activeBillingKeyOwners.put(billingKey, request.customerKey());

    var issuedAt = clock.instant();
    PaymentClientResDTO.CardType cardType =
        authKey.startsWith("check_")
            ? PaymentClientResDTO.CardType.CHECK
            : PaymentClientResDTO.CardType.CREDIT;
    // 같은 authKey면 같은 카드처럼 보이도록 끝 4자리를 authKey에서 만든다.
    String cardLast4 = String.format("%04d", Math.floorMod(authKey.hashCode(), 10_000));
    int expiryYear = issuedAt.atZone(ZoneOffset.UTC).getYear() + 3;

    return new PaymentClientResDTO.BillingKey(
        billingKey, CARD_COMPANY, cardType, cardLast4, 12, expiryYear, issuedAt);
  }

  @Override
  public void revokeBillingKey(PaymentClientReqDTO.RevokeBillingKey request) {
    // 없거나 이미 폐기한 키여도 성공으로 본다.
    activeBillingKeyOwners.remove(request.billingKey());
  }

  /** 테스트용: 폐기되지 않은 billing key인지. */
  boolean isActive(String billingKey) {
    return activeBillingKeyOwners.containsKey(billingKey);
  }
}
