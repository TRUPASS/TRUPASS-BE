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
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스페이먼츠 자동결제(빌링). API 개별 연동 키의 시크릿 키를 {@code Basic base64(secretKey + ":")}로 보낸다.
 *
 * <ul>
 *   <li>빌링키 발급: {@code POST /v1/billing/authorizations/issue}
 *   <li>자동결제 승인: {@code POST /v1/billing/{billingKey}}
 *   <li>빌링키 삭제: {@code DELETE /v1/billing/{billingKey}}
 *   <li>결제 취소(전체 · 부분): {@code POST /v1/payments/{paymentKey}/cancel}
 *   <li>결제 조회: {@code GET /v1/payments/{paymentKey}} (웹훅 확인과 결제 대사에 쓴다)
 *   <li>거래 조회: {@code GET /v1/transactions} (결제 대사에 쓴다)
 * </ul>
 *
 * <p>테스트 키({@code test_sk_})만 받고, 다른 키면 애플리케이션이 뜨지 않는다. 라이브 자동결제는 토스 추가 심사·계약이 필요하다. 빌링키는 로그에 남기지
 * 않는다. 토스는 카드 유효기간을 주지 않아서 {@code expiryMonth}·{@code expiryYear}는 null이다.
 */
public class TossPaymentClient implements PaymentClient {
  private static final String TEST_KEY_PREFIX = "test_sk_";
  private static final String ALREADY_REMOVED_BILLING_KEY = "ALREADY_REMOVED_BILLING_KEY";
  private static final String ALREADY_CANCELED_PAYMENT = "ALREADY_CANCELED_PAYMENT";
  private static final String NOT_FOUND_PAYMENT = "NOT_FOUND_PAYMENT";

  /** 취소할 수 있는 금액을 넘었거나 취소 가능 금액과 맞지 않다는 토스 에러. */
  private static final Set<String> CANCEL_AMOUNT_ERRORS =
      Set.of("NOT_CANCELABLE_AMOUNT", "EXCEED_CANCEL_LIMIT", "NOT_MATCHES_REFUNDABLE_AMOUNT");

  /** 잠시 뒤 같은 키로 다시 부르면 되는 토스 에러(앞 요청 처리 중 · 연속 요청 제한). */
  private static final Set<String> CANCEL_RETRYABLE_ERRORS =
      Set.of("IDEMPOTENT_REQUEST_PROCESSING", "FORBIDDEN_CONSECUTIVE_REQUEST");

  /**
   * 토스가 403으로 주는 카드 거절. 한도 초과 · 잔액 부족처럼 흔한 거절이 여기에 있고 키 설정 문제도 403이라, 상태 코드가 아니라 토스 에러 코드로 가른다. 토스
   * 문서의 자동결제 승인 에러 표에서 가져왔다. https://docs.tosspayments.com/reference/error-codes
   */
  private static final Set<String> DECLINED_WITH_403 =
      Set.of(
          "REJECT_CARD_PAYMENT",
          "REJECT_ACCOUNT_PAYMENT",
          "REJECT_CARD_COMPANY",
          "EXCEED_MAX_AUTH_COUNT",
          "KYC_BLOCKED");

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter TRANSACTION_TIME =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");
  private static final String STATUS_CANCELED = "CANCELED";
  private static final String STATUS_PARTIAL_CANCELED = "PARTIAL_CANCELED";

  /** 카드 · 계좌이체 등 결제 상태가 바뀔 때 토스가 보내는 웹훅 이벤트. */
  private static final String PAYMENT_STATUS_CHANGED = "PAYMENT_STATUS_CHANGED";

  /** 거래 조회 한 번에 받는 수(토스 최대 5000). */
  static final int TRANSACTION_PAGE = 1_000;

  private static final Pattern PAYMENT_KEY = Pattern.compile("[A-Za-z0-9_=-]{1,200}");

  private static final JsonMapper WEBHOOK_JSON = JsonMapper.builder().build();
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

  @Override
  public boolean supportsCancel() {
    return true;
  }

  @Override
  public String provider() {
    return "toss";
  }

  @Override
  public boolean supportsRecords() {
    return true;
  }

  /** 토스는 시간대 없는 한국 시간으로 초까지 받고, {@code endDate}의 초까지 포함한다. 한 번에 다 오지 않으면 마지막 거래 키 다음부터 이어 받는다. */
  @Override
  public List<PaymentClientResDTO.Transaction> transactions(Instant from, Instant to) {
    requireConfigured();
    String start = LocalDateTime.ofInstant(from, SEOUL).format(TRANSACTION_TIME);
    String end = LocalDateTime.ofInstant(to.minusSeconds(1), SEOUL).format(TRANSACTION_TIME);
    List<PaymentClientResDTO.Transaction> found = new ArrayList<>();
    String after = null;
    while (true) {
      Transaction[] page = transactionPage(start, end, after);
      for (Transaction t : page) {
        found.add(new PaymentClientResDTO.Transaction(t.paymentKey(), t.orderId()));
      }
      if (page.length < TRANSACTION_PAGE) {
        return found;
      }
      String last = page[page.length - 1].transactionKey();
      if (last == null || last.equals(after)) {
        // 다음 쪽을 물을 수 없다. 일부만 보고 맞다고 하지 않게 실패로 돌린다.
        log.warn("toss transactions could not be paged: found={}", found.size());
        throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
      }
      after = last;
    }
  }

  private Transaction[] transactionPage(String start, String end, @Nullable String after) {
    Transaction[] page =
        call(
            "getTransactions",
            PaymentErrorCode.PG_UNAVAILABLE,
            () ->
                restClient
                    .get()
                    .uri(uri -> {
                      uri.path("/v1/transactions")
                          .queryParam("startDate", start)
                          .queryParam("endDate", end)
                          .queryParam("limit", TRANSACTION_PAGE);
                      return after == null
                          ? uri.build()
                          : uri.queryParam("startingAfter", "{after}").build(after);
                    })
                    .retrieve()
                    .body(Transaction[].class));
    if (page == null) {
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    return page;
  }

  @Override
  public PaymentClientResDTO.PaymentTotals totals(String paymentId) {
    requireConfigured();
    Payment payment = lookup(paymentId);
    long paid = 0;
    long cancelled = 0;
    switch (payment.status()) {
      case "DONE", STATUS_CANCELED, STATUS_PARTIAL_CANCELED -> {
        if (payment.balanceAmount() == null) {
          throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
        }
        paid = payment.totalAmount();
        cancelled = payment.totalAmount() - payment.balanceAmount();
      }
      default -> {} // 승인되지 않은 결제(인증만 했거나 실패 · 만료)라 돈이 움직이지 않았다.
    }
    return new PaymentClientResDTO.PaymentTotals(
        payment.paymentKey(), payment.orderId(), Money.krw(paid), Money.krw(cancelled));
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

  /**
   * 전체 또는 부분 취소. 토스는 같은 멱등 키(15일 유효)면 처음 결과를 돌려준다.
   *
   * <p>전액 취소 요청인데 이미 전부 취소된 결제면(다른 키 · 토스 콘솔로 취소) 돈은 이미 돌아갔으므로 조회한 결과를 돌려준다. 부분 취소 요청이면 의도한 금액보다 많이
   * 돌려준 것이라 {@code PAYMENT422_5}로 알린다(되돌리기는 수동 확인으로 멈춘다).
   *
   * @throws GeneralException 결제가 없으면 {@code PAYMENT404_1}, 취소 가능 금액을 넘으면 {@code PAYMENT422_2}, 원화가
   *     아니면 {@code PAYMENT422_4}, 그 밖의 거절은 {@code PAYMENT422_5}, 토스 오류는 {@code PAYMENT502_1}, 시간
   *     초과는 {@code PAYMENT504_1}
   */
  @Override
  public PaymentClientResDTO.Cancellation cancel(PaymentClientReqDTO.Cancel request) {
    requireConfigured();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("cancelReason", request.reason());
    if (request.isPartial()) {
      if (!Money.KRW.equals(request.cancelAmount().currency())) {
        throw new GeneralException(PaymentErrorCode.CANCEL_CURRENCY_MISMATCH);
      }
      body.put("cancelAmount", request.cancelAmount().amount());
    }
    Payment payment;
    try {
      payment =
          restClient
              .post()
              .uri("/v1/payments/{paymentKey}/cancel", request.paymentId())
              .contentType(MediaType.APPLICATION_JSON)
              .header(IdempotencyKey.HEADER, request.idempotencyKey().value())
              .body(body)
              .retrieve()
              .body(Payment.class);
    } catch (RestClientResponseException e) {
      String code = errorCode(e);
      int status = e.getStatusCode().value();
      log.warn("toss cancel failed: status={} code={}", status, code);
      if (ALREADY_CANCELED_PAYMENT.equals(code) && !request.isPartial()) {
        Payment current = lookup(request.paymentId());
        if (STATUS_CANCELED.equals(current.status())) {
          return new PaymentClientResDTO.Cancellation(
              current.paymentKey(),
              Money.krw(current.totalAmount()),
              Money.krw(0),
              lastCancelAt(current));
        }
      }
      throw new GeneralException(cancelError(code, e));
    } catch (ResourceAccessException e) {
      throw pgFailure("cancel", PaymentErrorCode.PG_TIMEOUT, e);
    } catch (RestClientException e) {
      throw pgFailure("cancel", PaymentErrorCode.PG_UNAVAILABLE, e);
    }
    boolean cancelled =
        payment != null
            && (STATUS_CANCELED.equals(payment.status())
                || STATUS_PARTIAL_CANCELED.equals(payment.status()))
            && payment.balanceAmount() != null
            && payment.cancels() != null
            && !payment.cancels().isEmpty();
    if (!cancelled) {
      log.warn("toss cancel not applied: status={}", payment == null ? null : payment.status());
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    Cancel last = payment.cancels().getLast();
    return new PaymentClientResDTO.Cancellation(
        payment.paymentKey(),
        Money.krw(last.cancelAmount()),
        Money.krw(payment.balanceAmount()),
        lastCancelAt(payment));
  }

  private static PaymentErrorCode cancelError(String code, RestClientResponseException e) {
    int status = e.getStatusCode().value();
    if (NOT_FOUND_PAYMENT.equals(code) || status == HttpStatus.NOT_FOUND.value()) {
      return PaymentErrorCode.PAYMENT_NOT_FOUND;
    }
    // 본문이 없거나 토스 형식이 아니면 code가 null이다(Set.of의 contains는 null에 NPE를 던진다).
    if (code != null && CANCEL_AMOUNT_ERRORS.contains(code)) {
      return PaymentErrorCode.CANCEL_AMOUNT_EXCEEDED;
    }
    if ((code != null && CANCEL_RETRYABLE_ERRORS.contains(code))
        || status == HttpStatus.UNAUTHORIZED.value()
        || status == HttpStatus.CONFLICT.value()
        || status == HttpStatus.TOO_MANY_REQUESTS.value()
        || e.getStatusCode().is5xxServerError()) {
      return PaymentErrorCode.PG_UNAVAILABLE;
    }
    // PAYMENT_REJECTED를 쓰지 않는다. 주문 엔진은 그 코드를 "결제가 승인되지 않았다"로 읽어 되돌림 완료로 닫는다.
    return PaymentErrorCode.CANCEL_REJECTED;
  }

  /**
   * 결제 상태 변경 웹훅. 본문은 결제 키를 알려 주는 신호로만 쓰고, 상태는 토스에 다시 조회해 정한다. 그래서 본문을 꾸며 보내도 상태를 바꿀 수 없다. 웹훅
   * 서명({@code tosspayments-webhook-signature})은 검증하지 않는다.
   *
   * @return 결제 상태 변경이 아니거나, 결제 키가 없거나, 토스에 없는 결제면 {@code UNKNOWN}(무시한다)
   */
  @Override
  public PaymentClientResDTO.WebhookEvent parseWebhook(PaymentClientReqDTO.Webhook webhook) {
    requireConfigured();
    JsonNode root;
    try {
      root = WEBHOOK_JSON.readTree(webhook.body());
    } catch (JacksonException e) {
      log.warn("toss webhook body is not JSON");
      return unknown(null);
    }
    String eventType = root.path("eventType").asString("");
    String paymentKey = root.path("data").path("paymentKey").asString("");
    // 결제 키는 인증 없이 받은 값이고 조회 경로에 들어간다. 키 모양이 아니면 조회하지 않는다.
    if (!PAYMENT_STATUS_CHANGED.equals(eventType) || !PAYMENT_KEY.matcher(paymentKey).matches()) {
      log.info("toss webhook ignored");
      return unknown(null);
    }
    Payment payment;
    try {
      payment = lookup(paymentKey);
    } catch (GeneralException e) {
      if (e.getErrorCode() == PaymentErrorCode.PAYMENT_NOT_FOUND) {
        log.warn("toss webhook for unknown payment ignored");
        return unknown(paymentKey);
      }
      throw e;
    }
    PaymentClientResDTO.WebhookEventType type =
        switch (payment.status()) {
          case "DONE" -> PaymentClientResDTO.WebhookEventType.APPROVED;
          case STATUS_CANCELED -> PaymentClientResDTO.WebhookEventType.CANCELLED;
          case STATUS_PARTIAL_CANCELED -> PaymentClientResDTO.WebhookEventType.PARTIALLY_CANCELLED;
          case "ABORTED", "EXPIRED" -> PaymentClientResDTO.WebhookEventType.FAILED;
          default -> PaymentClientResDTO.WebhookEventType.UNKNOWN;
        };
    Money cancelledTotal = null;
    if (type == PaymentClientResDTO.WebhookEventType.CANCELLED
        || type == PaymentClientResDTO.WebhookEventType.PARTIALLY_CANCELLED) {
      if (payment.balanceAmount() == null) {
        throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
      }
      cancelledTotal = Money.krw(payment.totalAmount() - payment.balanceAmount());
    }
    return new PaymentClientResDTO.WebhookEvent(
        payment.orderId(),
        payment.paymentKey(),
        type,
        cancelledTotal,
        occurredAt(root.path("createdAt").asString("")));
  }

  private static PaymentClientResDTO.WebhookEvent unknown(String paymentKey) {
    return new PaymentClientResDTO.WebhookEvent(
        null, paymentKey, PaymentClientResDTO.WebhookEventType.UNKNOWN, null, Instant.now());
  }

  /** 웹훅 {@code createdAt}(예: {@code 2026-11-30T10:20:00.000000}, 시간대 표기 없는 한국 시간). 읽지 못하면 지금. */
  private static Instant occurredAt(String createdAt) {
    try {
      return LocalDateTime.parse(createdAt).atZone(SEOUL).toInstant();
    } catch (DateTimeParseException e) {
      return Instant.now();
    }
  }

  /** 결제 조회. 없으면 {@code PAYMENT404_1}. */
  private Payment lookup(String paymentKey) {
    Payment payment =
        call(
            "getPayment",
            PaymentErrorCode.PAYMENT_NOT_FOUND,
            () ->
                restClient
                    .get()
                    .uri("/v1/payments/{paymentKey}", paymentKey)
                    .retrieve()
                    .body(Payment.class));
    if (payment == null || payment.paymentKey() == null || payment.status() == null) {
      throw new GeneralException(PaymentErrorCode.PG_UNAVAILABLE);
    }
    return payment;
  }

  private static Instant lastCancelAt(Payment payment) {
    return payment.cancels() == null || payment.cancels().isEmpty()
        ? Instant.now()
        : parseInstant(payment.cancels().getLast().canceledAt());
  }

  private void requireConfigured() {
    if (!configured) {
      throw new IllegalStateException("TOSS_SECRET_KEY is not set");
    }
  }

  /**
   * 토스 응답 에러를 우리 에러 코드로 바꾼다. 4xx는 카드·요청 거절({@code rejected})이다. 단 401과, 카드 거절({@link
   * #DECLINED_WITH_403})이 아닌 403은 키 설정 문제라 PG 오류로 본다. 5xx는 PG 오류, 연결·읽기 시간 초과는 PG_TIMEOUT이다. 409는
   * 같은 멱등 키의 첫 요청이 아직 처리 중이라는 뜻이라 다시 시도할 수 있는 PG 오류로 본다. 429(요청이 많다)도 처리하지 않았다는 뜻일 뿐 거절이 아니라 PG
   * 오류다.
   *
   * <p>카드 거절을 PG 오류로 보면 안 된다. 주문 엔진은 PG 오류를 "결제됐는지 모른다"로 읽어 주문을 수동 확인으로 멈추고, 그 금액을 이번 달 사용액에 넣는다.
   *
   * <p>원래 예외는 원인(cause)으로 붙이지 않는다. 자동결제·삭제는 빌링키가 요청 URL에 들어가고, RestClient 예외 메시지에는 그 URL이 그대로 남는다.
   * 5xx 에러는 전역 예외 처리에서 원인까지 로그에 찍히므로, 상태·토스 에러 코드·예외 종류만 따로 남긴다.
   */
  private <T> T call(String operation, PaymentErrorCode rejected, Supplier<T> c) {
    try {
      return c.get();
    } catch (RestClientResponseException e) {
      int status = e.getStatusCode().value();
      String code = errorCode(e);
      log.warn("toss {} failed: status={} code={}", operation, status, code);
      // 본문이 없거나 토스 형식이 아니면 code가 null이다(Set.of의 contains는 null에 NPE를 던진다).
      boolean declined = status == 403 && code != null && DECLINED_WITH_403.contains(code);
      if (!declined
          && (status == 401
              || status == 403
              || status == 409
              || status == 429
              || e.getStatusCode().is5xxServerError())) {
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

  /**
   * 토스 결제 객체에서 쓰는 칸만.
   *
   * @param balanceAmount 취소할 수 있는 남은 금액. 취소와 취소 웹훅에서만 쓰므로 없어도 승인은 읽는다
   * @param cancels 취소 기록(취소하지 않았으면 null). 마지막이 가장 최근 취소다
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Payment(
      String paymentKey,
      String orderId,
      String status,
      long totalAmount,
      Long balanceAmount,
      String approvedAt,
      List<Cancel> cancels) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Cancel(long cancelAmount, String canceledAt) {}

  /** 거래 하나. 결제 하나에 승인 · 취소마다 거래가 하나씩 있다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Transaction(String transactionKey, String paymentKey, String orderId) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record TossError(String code, String message) {}
}
