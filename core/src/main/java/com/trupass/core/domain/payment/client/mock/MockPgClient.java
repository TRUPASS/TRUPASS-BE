package com.trupass.core.domain.payment.client.mock;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 인프로세스 Mock PG. 실제 PG 없이 결제 흐름과 실패 경로를 확인한다. 상태는 메모리에만 있어서 재시작하면 사라진다.
 *
 * <p>그래도 등록한 카드와 지난 결제는 재시작한 뒤에도 쓸 수 있게 한다(배포할 때마다 카드가 거절되고, 예약을 취소해도 환불하지 못하면 안 된다).
 *
 * <ul>
 *   <li>billing key: 우리가 낸 모양인데 모르는 키면 재시작 전에 발급한 것으로 보고 받는다. 누구 카드인지는 부르는 쪽이 DB로 확인한다.
 *   <li>결제 키: 금액을 담아 두고, 모르는 결제면 거기서 되살린다. 멱등 키로 만들어 같은 키로 다시 승인하면 재시작 뒤에도 같은 결제가 나온다. 재시작 전에 일부를
 *       취소한 것은 잊는다.
 * </ul>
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

  private static final Pattern ISSUED_BILLING_KEY =
      Pattern.compile(BILLING_KEY_PREFIX + "[0-9a-f]{32}");
  private static final Pattern ISSUED_PAYMENT_ID =
      Pattern.compile(PAYMENT_ID_PREFIX + "[0-9a-f]{32}_([0-9]{1,15})([A-Z]{3})");

  private final Clock clock;
  private final Set<String> usedAuthKeys = ConcurrentHashMap.newKeySet();

  /** 폐기되지 않은 billing key → 발급받은 고객 키. 토스처럼 billing key는 발급한 고객에게만 쓸 수 있다. */
  private final Map<String, String> activeBillingKeyOwners = new ConcurrentHashMap<>();

  /** 폐기한 billing key. 재시작 전에 발급한 키로 잘못 되살리지 않게 적어 둔다. */
  private final Set<String> revokedBillingKeys = ConcurrentHashMap.newKeySet();

  /** 멱등 키 → 처음 결과(승인 또는 거절). 같은 키로 다시 보내면 요청 내용과 관계없이 처음 결과를 돌려준다. */
  private final Map<String, ChargeOutcome> outcomesByIdempotencyKey = new ConcurrentHashMap<>();

  /** 승인한 결제 → 아직 취소하지 않은 금액. */
  private final Map<String, Money> remainingByPaymentId = new ConcurrentHashMap<>();

  /** 취소 멱등 키 → 처음 결과. 같은 키로 다시 보내면 다시 빼지 않고 처음 결과를 돌려준다. */
  private final Map<String, PaymentClientResDTO.Cancellation> cancellationsByIdempotencyKey =
      new ConcurrentHashMap<>();

  public MockPgClient() {
    this(Clock.systemUTC());
  }

  public MockPgClient(Clock clock) {
    this.clock = clock;
  }

  @Override
  public boolean supportsCancel() {
    return true;
  }

  @Override
  public String provider() {
    return "mock";
  }

  /** 메모리에만 있어 재시작하면 지난 결제를 모른다. 원장과 맞춰 보면 재시작 전 결제가 모두 없는 것으로 나온다. */
  @Override
  public boolean supportsRecords() {
    return false;
  }

  @Override
  public List<PaymentClientResDTO.Transaction> transactions(Instant from, Instant to) {
    throw new UnsupportedOperationException("Mock PG는 지난 결제를 조회할 수 없다");
  }

  @Override
  public PaymentClientResDTO.PaymentTotals totals(String paymentId) {
    throw new UnsupportedOperationException("Mock PG는 지난 결제를 조회할 수 없다");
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
    if (!usable(request.billingKey(), request.customerKey())
        || request.amount().amount() == REJECT_AMOUNT) {
      return ChargeOutcome.rejected(PaymentErrorCode.PAYMENT_REJECTED);
    }
    String paymentId = paymentId(request.idempotencyKey(), request.amount());
    remainingByPaymentId.put(paymentId, request.amount());
    return ChargeOutcome.approved(
        new PaymentClientResDTO.Approval(
            paymentId, request.checkoutId(), request.amount(), clock.instant()));
  }

  private boolean usable(String billingKey, String customerKey) {
    String owner =
        ISSUED_BILLING_KEY.matcher(billingKey).matches() && !revokedBillingKeys.contains(billingKey)
            ? activeBillingKeyOwners.computeIfAbsent(billingKey, beforeRestart -> customerKey)
            : null;
    return customerKey.equals(owner);
  }

  /** 결제 키 {@code mock_pay_<멱등 키의 해시>_<금액><통화>}. */
  private static String paymentId(IdempotencyKey key, Money amount) {
    String hash =
        UUID.nameUUIDFromBytes(key.value().getBytes(StandardCharsets.UTF_8))
            .toString()
            .replace("-", "");
    return PAYMENT_ID_PREFIX + hash + "_" + amount.amount() + amount.currency();
  }

  /** 재시작 전에 승인한 결제의 금액. 우리가 낸 결제 키가 아니면 null. */
  private static @Nullable Money amountIn(String paymentId) {
    Matcher m = ISSUED_PAYMENT_ID.matcher(paymentId);
    return m.matches() ? new Money(Long.parseLong(m.group(1)), m.group(2)) : null;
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

  /**
   * 전체 또는 부분 취소. 남은 금액보다 많이 취소하면 거절한다(PAYMENT422_2). 부분 취소 금액의 통화가 결제 통화와 다르면 거절한다(PAYMENT422_4).
   * 같은 멱등 키로 다시 보내면 처음 결과를 돌려준다. 처음 보내는 요청의 이유가 {@code fail_}로 시작하면 PG 서버 오류(PAYMENT502_1)를 흉내
   * 낸다(이미 끝난 요청은 처음 결과를 돌려준다).
   */
  @Override
  public PaymentClientResDTO.Cancellation cancel(PaymentClientReqDTO.Cancel request) {
    PaymentClientResDTO.Cancellation done =
        cancellationsByIdempotencyKey.get(request.idempotencyKey().value());
    if (done != null) {
      return done;
    }
    synchronized (remainingByPaymentId) {
      done = cancellationsByIdempotencyKey.get(request.idempotencyKey().value());
      if (done != null) {
        return done;
      }
      if (request.reason() != null && request.reason().startsWith("fail_")) {
        throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
      }
      Money remaining = remainingByPaymentId.get(request.paymentId());
      if (remaining == null) {
        remaining = amountIn(request.paymentId());
      }
      if (remaining == null) {
        throw new GeneralException(PaymentErrorCode.PAYMENT_NOT_FOUND);
      }
      Money cancel = request.isPartial() ? request.cancelAmount() : remaining;
      if (!cancel.currency().equals(remaining.currency())) {
        throw new GeneralException(PaymentErrorCode.CANCEL_CURRENCY_MISMATCH);
      }
      if (cancel.amount() > remaining.amount()) {
        throw new GeneralException(PaymentErrorCode.CANCEL_AMOUNT_EXCEEDED);
      }
      Money left = remaining.minus(cancel);
      remainingByPaymentId.put(request.paymentId(), left);
      PaymentClientResDTO.Cancellation result =
          new PaymentClientResDTO.Cancellation(request.paymentId(), cancel, left, clock.instant());
      cancellationsByIdempotencyKey.put(request.idempotencyKey().value(), result);
      return result;
    }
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
    // 다른 결제사(토스)가 발급한 토큰은 여기서 폐기할 수 없다. 성공으로 답하면 부르는 쪽이 토큰을 지워, 그 결제사에 남은 토큰을 아무도 폐기하지 못한다.
    if (!ISSUED_BILLING_KEY.matcher(request.billingKey()).matches()) {
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    // 없거나 이미 폐기한 키여도 성공으로 본다.
    activeBillingKeyOwners.remove(request.billingKey());
    revokedBillingKeys.add(request.billingKey());
  }

  /** 테스트용: 폐기되지 않은 billing key인지. */
  boolean isActive(String billingKey) {
    return activeBillingKeyOwners.containsKey(billingKey);
  }
}
