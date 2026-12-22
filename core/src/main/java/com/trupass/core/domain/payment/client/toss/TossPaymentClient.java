package com.trupass.core.domain.payment.client.toss;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 토스페이먼츠 자동결제(빌링). API 개별 연동 키의 시크릿 키를 {@code Basic base64(secretKey + ":")}로 보낸다.
 *
 * <ul>
 *   <li>빌링키 발급: {@code POST /v1/billing/authorizations/issue}
 *   <li>자동결제 승인: {@code POST /v1/billing/{billingKey}}
 *   <li>빌링키 삭제: {@code DELETE /v1/billing/{billingKey}}
 * </ul>
 *
 * <p>테스트 키({@code test_sk_})만 받고, 다른 키면 애플리케이션이 뜨지 않는다. 라이브 자동결제는 토스 추가 심사·계약이 필요하다. 빌링키는 로그에 남기지
 * 않는다. 토스는 카드 유효기간을 주지 않아서 {@code expiryMonth}·{@code expiryYear}는 null이다.
 */
public class TossPaymentClient implements PaymentClient {
  private static final String TEST_KEY_PREFIX = "test_sk_";
  private static final String ALREADY_REMOVED_BILLING_KEY = "ALREADY_REMOVED_BILLING_KEY";
  private static final Logger log = LoggerFactory.getLogger(TossPaymentClient.class);

  /** 토스 카드사 코드 → 이름. https://docs.tosspayments.com/codes/org-codes */
  private static final Map<String, String> CARD_COMPANIES =
      Map.ofEntries(
          Map.entry("3K", "기업비씨"),
          Map.entry("46", "광주"),
          Map.entry("71", "롯데"),
          Map.entry("30", "산업"),
          Map.entry("31", "BC"),
          Map.entry("51", "삼성"),
          Map.entry("38", "새마을"),
          Map.entry("41", "신한"),
          Map.entry("62", "신협"),
          Map.entry("36", "씨티"),
          Map.entry("33", "우리"),
          Map.entry("W1", "우리"),
          Map.entry("37", "우체국"),
          Map.entry("39", "저축"),
          Map.entry("35", "전북"),
          Map.entry("42", "제주"),
          Map.entry("15", "카카오뱅크"),
          Map.entry("3A", "케이뱅크"),
          Map.entry("24", "토스뱅크"),
          Map.entry("21", "하나"),
          Map.entry("61", "현대"),
          Map.entry("11", "국민"),
          Map.entry("91", "농협"),
          Map.entry("34", "수협"),
          Map.entry("6D", "다이너스"),
          Map.entry("4M", "마스터"),
          Map.entry("3C", "유니온페이"),
          Map.entry("7A", "AMEX"),
          Map.entry("4J", "JCB"),
          Map.entry("4V", "비자"));

  private final RestClient restClient;
  private final boolean configured;

  public TossPaymentClient(RestClient restClient, String secretKey) {
    this.configured = secretKey != null && !secretKey.isBlank();
    if (configured && !secretKey.startsWith(TEST_KEY_PREFIX)) {
      throw new IllegalStateException(
          "trupass.payment.toss.secret-key must be a test key (test_sk_…) until live billing is"
              + " contracted");
    }
    this.restClient =
        configured
            ? restClient
                .mutate()
                .defaultHeader("Authorization", basicAuth(secretKey))
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
                .build()
            : restClient;
  }

  private static String basicAuth(String secretKey) {
    return "Basic "
        + Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));
  }

  /** 결제 취소는 아직 구현 전이다(AI 결제 3단계). 구현하면 true로 바꾼다. */
  @Override
  public boolean supportsCancel() {
    return false;
  }

  @Override
  public PaymentClientResDTO.BillingKey issueBillingKey(
      PaymentClientReqDTO.IssueBillingKey request) {
    requireConfigured();
    Billing billing =
        call(
            "issueBillingKey",
            PaymentErrorCode.BILLING_KEY_REJECTED,
            () ->
                restClient
                    .post()
                    .uri("/v1/billing/authorizations/issue")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        Map.of("authKey", request.authKey(), "customerKey", request.customerKey()))
                    .retrieve()
                    .body(Billing.class));
    if (billing == null || billing.billingKey() == null || billing.card() == null) {
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    Card card = billing.card();
    return new PaymentClientResDTO.BillingKey(
        billing.billingKey(),
        cardCompany(card.issuerCode()),
        cardType(card.cardType()),
        last4(card.number()),
        null,
        null,
        parseInstant(billing.authenticatedAt()));
  }

  @Override
  public PaymentClientResDTO.Approval approveWithBillingKey(
      PaymentClientReqDTO.ApproveWithBillingKey request) {
    requireConfigured();
    if (!Money.KRW.equals(request.amount().currency())) {
      throw new IllegalArgumentException("toss billing supports KRW only");
    }
    Payment payment =
        call(
            "approveWithBillingKey",
            PaymentErrorCode.PAYMENT_REJECTED,
            () ->
                restClient
                    .post()
                    .uri("/v1/billing/{billingKey}", request.billingKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(IdempotencyKey.HEADER, request.idempotencyKey().value())
                    .body(
                        Map.of(
                            "customerKey", request.customerKey(),
                            "amount", request.amount().amount(),
                            "orderId", request.checkoutId(),
                            "orderName", request.orderName()))
                    .retrieve()
                    .body(Payment.class));
    if (payment == null || payment.paymentKey() == null || !"DONE".equals(payment.status())) {
      log.warn(
          "toss billing approval not DONE: status={}", payment == null ? null : payment.status());
      throw new GeneralException(PaymentErrorCode.PAYMENT_REJECTED);
    }
    return new PaymentClientResDTO.Approval(
        payment.paymentKey(),
        payment.orderId(),
        Money.krw(payment.totalAmount()),
        parseInstant(payment.approvedAt()));
  }

  @Override
  public void revokeBillingKey(PaymentClientReqDTO.RevokeBillingKey request) {
    requireConfigured();
    try {
      restClient
          .delete()
          .uri("/v1/billing/{billingKey}", request.billingKey())
          .retrieve()
          .toBodilessEntity();
    } catch (RestClientResponseException e) {
      // 이미 지운 키는 성공으로 본다(여러 번 불러도 결과가 같다). 토스 테스트 상점은 두 번째 삭제에
      // 400 ALREADY_REMOVED_BILLING_KEY를 준다(2026-12-01 실연동 확인).
      String code = errorCode(e);
      if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()
          || ALREADY_REMOVED_BILLING_KEY.equals(code)) {
        return;
      }
      log.warn("toss revokeBillingKey failed: status={} code={}", e.getStatusCode().value(), code);
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    } catch (ResourceAccessException e) {
      throw pgFailure("revokeBillingKey", PaymentErrorCode.PG_TIMEOUT, e);
    } catch (RestClientException e) {
      throw pgFailure("revokeBillingKey", PaymentErrorCode.PG_UNAVAILABLE, e);
    }
  }

  @Override
  public PaymentClientResDTO.Approval approve(PaymentClientReqDTO.Approve request) {
    throw new UnsupportedOperationException("토스페이먼츠 연동 예정: 결제창 결제 승인");
  }

  @Override
  public PaymentClientResDTO.Cancellation cancel(PaymentClientReqDTO.Cancel request) {
    throw new UnsupportedOperationException("토스페이먼츠 연동 예정: 전체/부분 취소");
  }

  @Override
  public PaymentClientResDTO.WebhookEvent parseWebhook(PaymentClientReqDTO.Webhook webhook) {
    throw new UnsupportedOperationException("토스페이먼츠 연동 예정: 웹훅 해석");
  }

  private void requireConfigured() {
    if (!configured) {
      throw new IllegalStateException("TOSS_SECRET_KEY is not set");
    }
  }

  /**
   * 토스 응답 에러를 우리 에러 코드로 바꾼다. 4xx는 카드·요청 거절({@code rejected}), 단 401·403은 키 설정 문제라 PG 오류로 본다. 5xx는
   * PG 오류, 연결·읽기 시간 초과는 PG_TIMEOUT이다. 409는 같은 멱등 키의 첫 요청이 아직 처리 중이라는 뜻이라 다시 시도할 수 있는 PG 오류로 본다.
   *
   * <p>원래 예외는 원인(cause)으로 붙이지 않는다. 자동결제·삭제는 빌링키가 요청 URL에 들어가고, RestClient 예외 메시지에는 그 URL이 그대로 남는다.
   * 5xx 에러는 전역 예외 처리에서 원인까지 로그에 찍히므로, 상태·토스 에러 코드·예외 종류만 따로 남긴다.
   */
  private <T> T call(String operation, PaymentErrorCode rejected, Supplier<T> c) {
    try {
      return c.get();
    } catch (RestClientResponseException e) {
      int status = e.getStatusCode().value();
      log.warn("toss {} failed: status={} code={}", operation, status, errorCode(e));
      if (status == 401 || status == 403 || status == 409 || e.getStatusCode().is5xxServerError()) {
        throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
      }
      throw new GeneralException(rejected);
    } catch (ResourceAccessException e) {
      throw pgFailure(operation, PaymentErrorCode.PG_TIMEOUT, e);
    } catch (RestClientException e) {
      throw pgFailure(operation, PaymentErrorCode.PG_UNAVAILABLE, e);
    }
  }

  /**
   * 응답을 받지 못한 실패. 예외 메시지에는 빌링키가 든 요청 URL이 있어서 찍지 않고, 가장 안쪽 원인의 종류만 남긴다(예: {@code
   * HttpTimeoutException}).
   */
  private static GeneralException pgFailure(
      String operation, PaymentErrorCode code, RestClientException e) {
    Throwable root = e;
    while (root.getCause() != null && root.getCause() != root) {
      root = root.getCause();
    }
    log.warn("toss {} failed: {} ({})", operation, code.getCode(), root.getClass().getSimpleName());
    return new GeneralException(code);
  }

  private static String errorCode(RestClientResponseException e) {
    try {
      TossError error = e.getResponseBodyAs(TossError.class);
      return error == null ? null : error.code();
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  private static String cardCompany(String issuerCode) {
    if (issuerCode == null) {
      return "알 수 없음";
    }
    return CARD_COMPANIES.getOrDefault(issuerCode, issuerCode);
  }

  /** 토스 cardType은 신용 | 체크 | 기프트다. 기프트(선불)카드는 돈이 미리 들어 있는 카드라 체크카드로 본다. */
  private static PaymentClientResDTO.CardType cardType(String tossCardType) {
    return "신용".equals(tossCardType)
        ? PaymentClientResDTO.CardType.CREDIT
        : PaymentClientResDTO.CardType.CHECK;
  }

  /** 토스는 카드 번호를 가려서 주고 마지막 자리도 가린다(실연동 응답 끝 4자리 예: {@code 000*}). 끝 4자리를 그대로 쓰므로 {@code *}이 섞인다. */
  private static String last4(String maskedNumber) {
    if (maskedNumber == null || maskedNumber.length() < 4) {
      return "****";
    }
    return maskedNumber.substring(maskedNumber.length() - 4);
  }

  private static Instant parseInstant(String value) {
    return value == null ? Instant.now() : OffsetDateTime.parse(value).toInstant();
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Billing(String billingKey, String authenticatedAt, Card card) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Card(String issuerCode, String number, String cardType, String ownerType) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Payment(
      String paymentKey, String orderId, String status, long totalAmount, String approvedAt) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record TossError(String code, String message) {}
}
