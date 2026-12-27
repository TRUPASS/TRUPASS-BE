package com.trupass.core.domain.checkout.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.dto.TravelerReqDTO;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 주문 공개 API: 조합 → 초안(판매자 견적 · 결제 권한 · 여행자) → 승인(재확인) → 진행 → 완료. 검색 결과는 가짜 조합, 판매자는 {@link
 * FakeMerchant}, 결제는 Mock PG, DB는 실제다.
 */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      // 여권 정리는 테스트가 직접 부른다
      "trupass.checkout.withdrawn-passport-purge-initial-delay=1d"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({
  StepUpTestSupport.class,
  ClockOverride.class,
  CheckoutApiFlowTest.FakeMerchantConfig.class
})
class CheckoutApiFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @TestConfiguration(proxyBeanMethods = false)
  static class FakeMerchantConfig {
    @Bean
    @Primary
    MerchantClient fakeMerchant() {
      return new FakeMerchant();
    }
  }

  private static final long SEARCH_ID = 900L;
  private static final long FLIGHT_AMOUNT = 300_000;
  private static final long STAY_AMOUNT = 200_000;

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired MerchantClient merchantClient;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired TravelerService travelerService;
  @Autowired CheckoutStore store;
  @Autowired CheckoutDraftCleaner draftCleaner;
  @Autowired WithdrawnPassportCleaner passportCleaner;
  @Autowired TransactionTemplate transaction;
  @Autowired UserService userService;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean SearchQueryService searchQueryService;
  @MockitoSpyBean PaymentChargeService paymentChargeService;

  private FakeMerchant merchant;
  private StepUpTestSupport.Session session;
  private long cardId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    merchant = (FakeMerchant) merchantClient;
    merchant.reset();
    session = stepUp.verifiedLogin("checkout-api-" + UUID.randomUUID());
    cardId = newCard(session.userId());
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(selected(combination(2), "NRT"));
  }

  // ---------------------------------------------------------------- 정상

  @Test
  void 초안을_만들고_승인하면_판매자_견적으로_예약_결제를_끝까지_진행한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    List<Long> travelers = List.of(traveler(true), traveler(false));

    ResultActions created =
        createDraft(travelers, true)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("COMMON201"))
            .andExpect(jsonPath("$.result.status").value("DRAFT"))
            .andExpect(jsonPath("$.result.totalAmount").value(500_000))
            .andExpect(jsonPath("$.result.priceChanged").value(false))
            .andExpect(jsonPath("$.result.passkeyRequired").value(false))
            .andExpect(jsonPath("$.result.expiresAt").value("2026-12-01T00:10:00Z"))
            .andExpect(jsonPath("$.result.orderName").value("대한항공 항공권 · 신주쿠 호텔 2박"))
            .andExpect(jsonPath("$.result.items[0].merchantId").value("A"))
            .andExpect(jsonPath("$.result.items[0].category").value("FLIGHT"))
            .andExpect(jsonPath("$.result.items[0].title").value("대한항공 KE703 · KE704 (2명)"))
            .andExpect(jsonPath("$.result.items[1].merchantId").value("B"))
            .andExpect(jsonPath("$.result.items[1].title").value("신주쿠 호텔 2박 · 스탠더드 트윈"))
            .andExpect(jsonPath("$.result.card.cardLast4").value("1234"))
            .andExpect(jsonPath("$.result.travelers[0].passportNumberMasked").value("*****5678"))
            .andExpect(jsonPath("$.result.travelers[0].familyName").value("HONG"));
    long checkoutId = checkoutId(created);
    assertThat(merchant.calls()).as("초안에서는 견적만 받는다").containsExactly("QUOTE A", "QUOTE B");
    String passport =
        jdbc.queryForObject(
            "SELECT passport_number FROM checkout_travelers WHERE checkout_id = ? AND seq = 1",
            String.class,
            checkoutId);
    assertThat(passport).as("여권번호는 암호화해 저장한다").startsWith("v1:").doesNotContain("M1234");

    approve(checkoutId, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.result.approvedAt").value("2026-12-01T00:00:00Z"));

    String done = awaitEnd(checkoutId);
    assertThat((String) JsonPath.read(done, "$.result.status")).isEqualTo("COMPLETED");
    assertThat(merchant.calls())
        .containsExactly(
            "QUOTE A", "QUOTE B", "HOLD A", "HOLD B", "PAY A", "PAY B", "CONFIRM A", "CONFIRM B");
    assertThat(confirmationMails(checkoutId)).as("완료되면 확정 메일을 한 통 적는다").isEqualTo(1);
  }

  private int confirmationMails(long checkoutId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM document_mails WHERE checkout_id = ? AND reason = 'CONFIRMED'",
        Integer.class,
        checkoutId);
  }

  @Test
  void 견적이_검색_금액과_다르면_바뀐_금액으로_초안을_만들고_그_금액으로_결제한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    merchant.quotePrice("B", 230_000);

    long checkoutId =
        checkoutId(
            createDraft(List.of(traveler(true), traveler(false)), true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.result.priceChanged").value(true))
                .andExpect(jsonPath("$.result.totalAmount").value(530_000))
                .andExpect(jsonPath("$.result.items[1].amount").value(230_000))
                .andExpect(jsonPath("$.result.items[1].searchedAmount").value(200_000)));

    approve(checkoutId, null).andExpect(status().isOk());
    String done = awaitEnd(checkoutId);
    assertThat((String) JsonPath.read(done, "$.result.status")).isEqualTo("COMPLETED");
    assertThat((Integer) JsonPath.read(done, "$.result.totalAmount")).isEqualTo(530_000);
  }

  @Test
  void 예약이_끝나면_내_여행에_나오고_검색에서_조합을_바꿔도_예약한_여행은_그대로다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    merchant.reference("A", "7K2M9Q");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    trip(checkoutId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRIP404_1"));

    approve(checkoutId, null).andExpect(status().isOk());
    awaitEnd(checkoutId);
    // 판매자는 검색에서 고른 상품과 여행자의 여권 정보를 받는다.
    assertThat(merchant.searchedOffer("A"))
        .isEqualTo(new MerchantClientReqDTO.SearchedOffer("DUFFEL_TEST", "off_1"));
    assertThat(merchant.searchedOffer("B"))
        .isEqualTo(new MerchantClientReqDTO.SearchedOffer("LITEAPI_SANDBOX", "rate_1"));
    assertThat(merchant.travelers())
        .hasSize(2)
        .allSatisfy(t -> {
          assertThat(t.passportNumber()).isNotBlank();
          assertThat(t).hasToString("Traveler[redacted]");
        });
    // 예약한 뒤 검색에서 다른 항공으로 바꿨다.
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(selected(combination(2), "HND"));

    trip(checkoutId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.summary.tripId").value(checkoutId))
        .andExpect(jsonPath("$.result.summary.title").value("도쿄 2박 3일"))
        .andExpect(jsonPath("$.result.summary.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.result.summary.daysUntilDeparture").value(17))
        .andExpect(jsonPath("$.result.flight.outbound.destination").value("NRT"))
        .andExpect(jsonPath("$.result.flight.outbound.destinationName").value("나리타"))
        .andExpect(jsonPath("$.result.flight.outbound.departingAt").value("2026-12-18T09:10:00"))
        .andExpect(jsonPath("$.result.flight.bookingNo").value("7K2M9Q"))
        .andExpect(jsonPath("$.result.stay.bookingNo").isNotEmpty())
        .andExpect(jsonPath("$.result.stay.checkOut").value("2026-12-20"))
        .andExpect(jsonPath("$.result.schedule.length()").value(3))
        .andExpect(jsonPath("$.result.payment.totalAmount").value(500_000))
        .andExpect(jsonPath("$.result.payment.items[1].amount").value(200_000))
        .andExpect(jsonPath("$.result.payment.cardLast4").value("1234"))
        .andExpect(jsonPath("$.result.payment.paidAt").value("2026-12-01T00:00:00Z"));
  }

  private ResultActions trip(long tripId) throws Exception {
    return mockMvc.perform(get("/trips/" + tripId).header("Authorization", session.bearer()));
  }

  // ---------------------------------------------------------------- 초안 다시 조회

  @Test
  void 초안을_다시_조회하면_만들_때와_같고_승인하면_초안은_사라지고_항목은_남는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "PASSKEY_EVERY_PAYMENT");
    stepUp.seedPasskey(session.userId());
    merchant.quotePrice("B", 230_000);
    ResultActions created =
        createDraft(
            List.of(traveler(LocalDate.of(2027, 6, 17)), traveler(LocalDate.of(2027, 6, 18))),
            true);
    long checkoutId = checkoutId(created);
    Object draft = JsonPath.read(body(created), "$.result");
    // 그사이 검색에서 조합을 바꿔도 초안은 그대로다.
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(selected(combination(2), "CJU", true));

    String read = body(checkout(checkoutId).andExpect(status().isOk()));
    assertThat((Object) JsonPath.read(read, "$.result.draft")).isEqualTo(draft);
    assertThat((Boolean) JsonPath.read(read, "$.result.draft.passkeyRequired")).isTrue();
    assertThat((Boolean) JsonPath.read(read, "$.result.draft.priceChanged")).isTrue();
    assertThat((Boolean) JsonPath.read(read, "$.result.draft.travelers[0].passportExpiresSoon"))
        .isTrue();
    assertThat((Object) JsonPath.read(read, "$.result.items"))
        .isEqualTo(JsonPath.read(read, "$.result.draft.items"));
    assertThat(read).as("여권번호는 끝 4자리만 보인다").doesNotContain("M11112222");
    assertThat(merchant.calls()).as("견적을 다시 받지 않는다").containsExactly("QUOTE A", "QUOTE B");

    approve(
            checkoutId,
            stepUp.tokenFor(session, StepUpAction.CHECKOUT_APPROVE, String.valueOf(checkoutId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.draft").value(nullValue()))
        .andExpect(jsonPath("$.result.items.length()").value(2));
    String done = awaitEnd(checkoutId);
    assertThat((Object) JsonPath.read(done, "$.result.draft")).isNull();
    assertThat((String) JsonPath.read(done, "$.result.items[0].merchantId")).isEqualTo("A");
    assertThat((String) JsonPath.read(done, "$.result.items[0].title"))
        .isEqualTo("대한항공 KE703 · KE704 (2명)");
    assertThat((Integer) JsonPath.read(done, "$.result.items[1].amount")).isEqualTo(230_000);
    assertThat((Integer) JsonPath.read(done, "$.result.items[1].searchedAmount"))
        .isEqualTo(200_000);
  }

  @Test
  void 만료됐거나_결제_권한이_폐기된_초안도_그대로_조회된다() throws Exception {
    long mandateId = mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    ResultActions created = createDraft(List.of(traveler(true), traveler(false)), true);
    long checkoutId = checkoutId(created);
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE id = ?", mandateId);
    clock.advance(Duration.ofMinutes(10));

    String read = body(checkout(checkoutId).andExpect(status().isOk()));
    assertThat((Object) JsonPath.read(read, "$.result.draft"))
        .isEqualTo(JsonPath.read(body(created), "$.result"));
    approve(checkoutId, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_4"));
  }

  @Test
  void 국내_여행_초안을_다시_조회해도_여권_만료를_알리지_않는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(selected(combination(1), "CJU", true));
    long checkoutId = checkoutId(createDraft(List.of(traveler(LocalDate.of(2026, 12, 19))), true));

    checkout(checkoutId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.draft.travelers[0].passportExpiresSoon").value(false));
  }

  private ResultActions checkout(long checkoutId) throws Exception {
    return mockMvc.perform(
        get("/checkouts/" + checkoutId).header("Authorization", session.bearer()));
  }

  private static String body(ResultActions actions) throws Exception {
    return actions.andReturn().getResponse().getContentAsString();
  }

  // ---------------------------------------------------------------- 예약 취소

  @Test
  void 환불_금액을_확인하고_패스키로_재확인하면_취소하고_환불한다() throws Exception {
    mandate(1_000_000, 900_000, true, true, "AUTO_WITHIN_LIMIT");
    stepUp.seedPasskey(session.userId());
    List<Long> travelers = List.of(traveler(true), traveler(false));
    long checkoutId = checkoutId(createDraft(travelers, true));
    long second = checkoutId(createDraft(travelers, true));
    approve(checkoutId, null).andExpect(status().isOk());
    awaitEnd(checkoutId);
    merchant.refundFee("A", 30_000);

    cancellationQuote(checkoutId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.totalAmount").value(500_000))
        .andExpect(jsonPath("$.result.refundAmount").value(470_000))
        .andExpect(jsonPath("$.result.feeAmount").value(30_000))
        .andExpect(jsonPath("$.result.items[0].category").value("FLIGHT"))
        .andExpect(jsonPath("$.result.items[0].feeAmount").value(30_000))
        .andExpect(jsonPath("$.result.items[1].refundAmount").value(200_000));

    cancel(checkoutId, 470_000, null)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_2"));
    String token =
        stepUp.tokenFor(session, StepUpAction.BOOKING_CANCEL, String.valueOf(checkoutId));
    cancel(checkoutId, 470_001, token)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_8"));
    cancel(checkoutId, 470_000, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("CANCELLING"))
        .andExpect(jsonPath("$.result.cancellation.agreedRefundAmount").value(470_000));

    String done = awaitEnd(checkoutId);
    assertThat((String) JsonPath.read(done, "$.result.status")).isEqualTo("CANCELLED");
    assertThat((Integer) JsonPath.read(done, "$.result.cancellation.refundedAmount"))
        .isEqualTo(470_000);
    trip(checkoutId)
        .andExpect(jsonPath("$.result.summary.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.payment.paidAt").value("2026-12-01T00:00:00Z"))
        .andExpect(jsonPath("$.result.cancellation.feeAmount").value(30_000));
    mockMvc
        .perform(get("/payments").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.items.length()").value(1))
        .andExpect(jsonPath("$.result.items[0].status").value("PARTIALLY_REFUNDED"))
        .andExpect(jsonPath("$.result.items[0].amount").value(500_000))
        .andExpect(jsonPath("$.result.items[0].refundedAmount").value(470_000))
        .andExpect(jsonPath("$.result.items[0].paidAt").value("2026-12-01T00:00:00Z"));
    mockMvc
        .perform(get("/notifications").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.items.length()").value(2))
        .andExpect(jsonPath("$.result.items[0].type").value("BOOKING_CANCELLED"))
        .andExpect(jsonPath("$.result.items[1].type").value("BOOKING_CONFIRMED"));
    cancellationQuote(checkoutId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_1"));
    // 월 한도 90만 원에서 취소한 주문은 수수료 3만 원만 센다.
    mockMvc
        .perform(get("/mandates/me").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.mandate.monthlyUsedAmount").value(30_000));
    approve(second, null).andExpect(status().isOk());
    awaitEnd(second);
  }

  @Test
  void 완료되지_않았거나_남의_주문이거나_금액이_없으면_취소하지_못한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));

    cancellationQuote(checkoutId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_1"));
    mockMvc
        .perform(
            post("/checkouts/" + checkoutId + "/cancellation")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    session = stepUp.verifiedLogin("checkout-api-other-" + UUID.randomUUID());
    cancellationQuote(checkoutId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("CHECKOUT404_1"));
  }

  private ResultActions cancellationQuote(long checkoutId) throws Exception {
    return mockMvc.perform(
        get("/checkouts/" + checkoutId + "/cancellation")
            .header("Authorization", session.bearer()));
  }

  private ResultActions cancel(long checkoutId, long refundAmount, String stepUpToken)
      throws Exception {
    var request =
        post("/checkouts/" + checkoutId + "/cancellation")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"refundAmount\":" + refundAmount + "}");
    if (stepUpToken != null) {
      request.header(StepUpTestSupport.HEADER, stepUpToken);
    }
    return mockMvc.perform(request);
  }

  // ---------------------------------------------------------------- 승인 방식 · 재확인

  @Test
  void 결제마다_패스키면_재확인_토큰_없이는_승인하지_못하고_토큰이_있으면_승인한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "PASSKEY_EVERY_PAYMENT");
    stepUp.seedPasskey(session.userId());
    long checkoutId =
        checkoutId(
            createDraft(List.of(traveler(true), traveler(false)), true)
                .andExpect(jsonPath("$.result.passkeyRequired").value(true)));

    approve(checkoutId, null)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_2"));
    approve(checkoutId, stepUp.tokenFor(session, StepUpAction.CHECKOUT_APPROVE, "999999"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_3"));
    assertThat(merchant.calls()).containsExactly("QUOTE A", "QUOTE B");

    approve(
            checkoutId,
            stepUp.tokenFor(session, StepUpAction.CHECKOUT_APPROVE, String.valueOf(checkoutId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"));
    assertThat((String) JsonPath.read(awaitEnd(checkoutId), "$.result.status"))
        .isEqualTo("COMPLETED");
  }

  @Test
  void 이미_승인한_초안은_다시_승인하지_못한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    approve(checkoutId, null).andExpect(status().isOk());
    awaitEnd(checkoutId);

    approve(checkoutId, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_1"));
  }

  @Test
  void 진행_중인_다른_주문이_있으면_승인하지_못한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    // 다른 주문이 진행 중이다(진행은 시작하지 않고 상태만 둔다).
    store.create(
        new CheckoutService.StartCommand(
            session.userId(),
            cardId,
            "다른 주문",
            "KRW",
            List.of(
                new CheckoutService.StartItem(
                    "A", "A-1", OfferCategory.FLIGHT, "다른 항공", 1, 10_000))),
        "co_" + UUID.randomUUID(),
        clock.instant());

    approve(checkoutId, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_3"));
    mockMvc
        .perform(get("/checkouts/" + checkoutId).header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.status").value("DRAFT"));
  }

  @Test
  void 견적_유효시간이_지나면_승인하지_못한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));

    clock.advance(Duration.ofMinutes(10));
    approve(checkoutId, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_4"));
    assertThat(merchant.calls()).containsExactly("QUOTE A", "QUOTE B");
  }

  @Test
  void 승인하지_않은_초안은_만료되고_하루가_지나면_여행자_정보까지_지운다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    List<Long> travelers = List.of(traveler(true), traveler(false));
    long approved = checkoutId(createDraft(travelers, true));
    approve(approved, null).andExpect(status().isOk());
    awaitEnd(approved);
    long expired = checkoutId(createDraft(travelers, true));
    clock.advance(Duration.ofMinutes(1));
    long later = checkoutId(createDraft(travelers, true));

    // expired의 승인 기한(10분) + 24시간. 딱 그 시각에는 아직 남는다.
    clock.advance(Duration.ofMinutes(9).plusHours(24));
    draftCleaner.purge();
    assertThat(rows("checkout_travelers", expired)).isEqualTo(2);

    clock.advance(Duration.ofSeconds(1));
    draftCleaner.purge();
    clock.set(ClockOverride.T0); // 로그인 토큰이 유효한 시각으로 되돌려 조회한다
    mockMvc
        .perform(get("/checkouts/" + expired).header("Authorization", session.bearer()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("CHECKOUT404_1"));
    for (String table :
        List.of("checkout_travelers", "checkout_items", "checkout_steps", "checkout_trips")) {
      assertThat(rows(table, expired)).as(table).isZero();
      assertThat(rows(table, later)).as("기한이 덜 지난 초안의 " + table).isPositive();
      assertThat(rows(table, approved)).as("승인한 주문의 " + table).isPositive();
    }
  }

  @Test
  void 만료된_초안이_한_묶음보다_많아도_모두_지우고_잠긴_초안은_다음에_지운다() {
    Timestamp expiredAt = Timestamp.from(clock.instant().minus(Duration.ofDays(2)));
    jdbc.update(
        "INSERT INTO checkouts (public_id, user_id, payment_method_id, payment_provider, order_name,"
            + " total_amount, currency, status, expires_at, created_at, updated_at)"
            + " SELECT 'purge-' || g, ?, ?, 'mock', '초안', 1000, 'KRW', 'DRAFT', ?, ?, ?"
            + " FROM generate_series(1, ?) g",
        session.userId(),
        cardId,
        expiredAt,
        expiredAt,
        expiredAt,
        CheckoutDraftCleaner.BATCH + 5);

    transaction.executeWithoutResult(tx -> {
      jdbc.queryForList("SELECT id FROM checkouts WHERE public_id = 'purge-1' FOR UPDATE");
      CompletableFuture.runAsync(draftCleaner::purge).orTimeout(20, TimeUnit.SECONDS).join();
    });
    assertThat(
            jdbc.queryForList(
                "SELECT public_id FROM checkouts WHERE public_id LIKE 'purge-%'", String.class))
        .containsExactly("purge-1");

    draftCleaner.purge();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM checkouts WHERE public_id LIKE 'purge-%'", Integer.class))
        .isZero();
  }

  private int rows(String table, long checkoutId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE checkout_id = ?", Integer.class, checkoutId);
  }

  @Test
  void 초안을_만든_뒤_결제_권한을_바꾸면_승인하지_못한다() throws Exception {
    long first = mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    jdbc.update("UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE id = ?", first);
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");

    approve(checkoutId, null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CHECKOUT409_5"));
  }

  // ---------------------------------------------------------------- 결제 권한

  @Test
  void 결제_권한이_없거나_한도를_넘거나_허용하지_않은_항목이면_견적을_받지_않고_거절한다() throws Exception {
    List<Long> travelers = List.of(traveler(true), traveler(false));
    createDraft(travelers, true)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("MANDATE404_2"));

    long mandateId = mandate(499_999, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    createDraft(travelers, true)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("MANDATE422_2"));

    jdbc.update(
        "UPDATE mandates SET per_payment_limit = 1000000, allow_stay = false WHERE id = ?",
        mandateId);
    createDraft(travelers, true)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("MANDATE422_1"));
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 이번_달_승인한_주문과_합쳐_월_한도를_넘으면_승인하지_못한다() throws Exception {
    mandate(1_000_000, 900_000, true, true, "AUTO_WITHIN_LIMIT");
    List<Long> travelers = List.of(traveler(true), traveler(false));
    long first = checkoutId(createDraft(travelers, true));
    long second = checkoutId(createDraft(travelers, true));
    approve(first, null).andExpect(status().isOk());
    awaitEnd(first);

    approve(second, null)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("MANDATE422_3"));
    createDraft(travelers, true)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("MANDATE422_3"));
  }

  @Test
  void 결제_권한의_이번_달_사용액은_승인한_금액이고_권한을_바꿔도_이어지며_지난달_결제는_세지_않는다() throws Exception {
    long first = mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    assertMonthlyUsed(first, 0);

    approve(checkoutId, null).andExpect(status().isOk());
    awaitEnd(checkoutId);
    assertMonthlyUsed(first, 500_000);

    jdbc.update("UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE id = ?", first);
    long second = mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    assertMonthlyUsed(second, 500_000);

    // 승인 시각을 지난달 마지막 순간(KST 2026-11-30 23:59:59)으로 옮기면 이번 달에 세지 않는다.
    jdbc.update(
        "UPDATE checkouts SET approved_at = TIMESTAMPTZ '2026-11-30T14:59:59Z' WHERE id = ?",
        checkoutId);
    assertMonthlyUsed(second, 0);
  }

  /** 내 결제 권한과 권한 증명서가 같은 사용액을 준다. */
  private void assertMonthlyUsed(long mandateId, int expected) throws Exception {
    mockMvc
        .perform(get("/mandates/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.mandate.mandateId").value(mandateId))
        .andExpect(jsonPath("$.result.mandate.monthlyUsedAmount").value(expected));
    mockMvc
        .perform(get("/mandates/" + mandateId).header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.monthlyUsedAmount").value(expected));
  }

  // ---------------------------------------------------------------- 입력

  @Test
  void 여행자_수가_다르거나_여권이_없거나_동의하지_않으면_거절한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long withPassport = traveler(true);

    createDraft(List.of(withPassport), true)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CHECKOUT400_2"));
    createDraft(List.of(withPassport, travelerWithoutPassport()), true)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CHECKOUT400_3"));
    createDraft(List.of(withPassport, traveler(false)), false)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$.result.personalInfoAgreed").exists());
    createDraft(List.of(withPassport, withPassport), true)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$.result.travelerIdsDistinct").exists());
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 여행이_끝나기_전에_만료되는_여권은_거절하고_끝나는_날까지_유효하면_받는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long safe = traveler(true);
    // 여행은 2026-12-18 ~ 20
    createDraft(List.of(safe, traveler(LocalDate.of(2026, 12, 19))), true)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CHECKOUT400_4"));
    assertThat(merchant.calls()).as("판매자에게 묻기 전에 거절한다").isEmpty();

    createDraft(List.of(safe, traveler(LocalDate.of(2026, 12, 20))), true)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.travelers[0].passportExpiresSoon").value(false))
        .andExpect(jsonPath("$.result.travelers[1].passportExpiresSoon").value(true));
  }

  @Test
  void 입국일부터_6개월_안에_만료되는_여권은_막지_않고_알린다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");

    createDraft(
            List.of(traveler(LocalDate.of(2027, 6, 17)), traveler(LocalDate.of(2027, 6, 18))), true)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.travelers[0].passportExpiresSoon").value(true))
        .andExpect(jsonPath("$.result.travelers[1].passportExpiresSoon").value(false));
  }

  @Test
  void 편도면_체크아웃_날까지_여권이_유효해야_한다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    SelectedTrip roundTrip = selected(combination(1), "NRT");
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(
            new SelectedTrip(
                roundTrip.combination(),
                roundTrip.searchVersionId(),
                roundTrip.destinationCityCode(),
                roundTrip.destinationName(),
                false,
                roundTrip.outbound(),
                null,
                roundTrip.checkIn(),
                LocalDate.of(2026, 12, 22),
                roundTrip.flightOffer(),
                roundTrip.stayOffer()));

    createDraft(List.of(traveler(LocalDate.of(2026, 12, 21))), true)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CHECKOUT400_4"));
    createDraft(List.of(traveler(LocalDate.of(2026, 12, 22))), true)
        .andExpect(status().isCreated());
  }

  @Test
  void 국내_여행은_여권_만료일을_보지_않는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    given(searchQueryService.selectedTrip(eq(session.userId()), eq(SEARCH_ID), anyInt()))
        .willReturn(selected(combination(1), "CJU", true));

    createDraft(List.of(traveler(LocalDate.of(2026, 12, 19))), true)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.travelers[0].passportExpiresSoon").value(false));
  }

  @Test
  void 남의_주문은_없는_주문과_같다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    StepUpTestSupport.Session other =
        stepUp.verifiedLogin("checkout-api-other-" + UUID.randomUUID());

    mockMvc
        .perform(get("/checkouts/" + checkoutId).header("Authorization", other.bearer()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("CHECKOUT404_1"));
    mockMvc
        .perform(
            post("/checkouts/" + checkoutId + "/approve").header("Authorization", other.bearer()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("CHECKOUT404_1"));
  }

  @Test
  void 초안을_저장하기_직전에_탈퇴하면_여권_사본을_남기지_않는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    List<Long> travelers = List.of(traveler(true), traveler(false));
    // 결제 권한 · 카드 확인을 모두 통과한 바로 뒤에 탈퇴가 커밋된다.
    willAnswer(
            call -> {
              call.callRealMethod();
              userService.withdraw(session.userId());
              return null;
            })
        .given(paymentChargeService)
        .requireUsable(eq(session.userId()), anyLong());

    createDraft(travelers, true)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("USER401_1"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM checkouts WHERE user_id = ?",
                Integer.class,
                session.userId()))
        .isZero();
  }

  @Test
  void 탈퇴하면_끝난_주문의_여행자_여권_정보를_지운다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));

    mockMvc
        .perform(
            delete("/users/me")
                .header("Authorization", session.bearer())
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(session, StepUpAction.USER_WITHDRAW, null)))
        .andExpect(status().isOk());

    Integer left =
        jdbc.queryForObject(
            "SELECT count(*) FROM checkout_travelers WHERE checkout_id = ? AND passport_number IS NOT NULL",
            Integer.class,
            checkoutId);
    assertThat(left).isZero();
  }

  @Test
  void 예약하는_중에_탈퇴하면_주문이_끝난_뒤에_여권_정보를_지운다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    List<Long> travelers = List.of(traveler(true), traveler(false));
    long checkoutId = checkoutId(createDraft(travelers, true));
    // 항공 좌석을 잡는 사이 탈퇴하고 정리 작업까지 돈다. 숙소에는 아직 여권 정보를 넘겨야 한다.
    merchant.beforeNext(
        FakeMerchant.Op.HOLD,
        "A",
        () -> {
          userService.withdraw(session.userId());
          passportCleaner.purge();
        });

    approve(checkoutId, null).andExpect(status().isOk());
    awaitStatus(checkoutId, "COMPLETED");

    assertThat(merchant.travelers())
        .as("탈퇴한 뒤에 부른 숙소도 여권 정보를 받는다")
        .hasSize(2)
        .allSatisfy(t -> assertThat(t.passportNumber()).isNotBlank());
    assertThat(passports(checkoutId)).isEqualTo(2);

    passportCleaner.purge();

    assertThat(passports(checkoutId)).isZero();
    assertThat(
            jdbc.queryForList(
                "SELECT family_name FROM checkout_travelers WHERE checkout_id = ?",
                String.class,
                checkoutId))
        .as("이름은 거래 기록으로 남는다")
        .hasSize(2)
        .doesNotContainNull();
  }

  @Test
  void 여권_정리는_탈퇴하지_않은_회원의_주문을_건드리지_않는다() throws Exception {
    mandate(1_000_000, 2_000_000, true, true, "AUTO_WITHIN_LIMIT");
    long checkoutId = checkoutId(createDraft(List.of(traveler(true), traveler(false)), true));
    approve(checkoutId, null).andExpect(status().isOk());
    awaitEnd(checkoutId);

    passportCleaner.purge();

    assertThat(passports(checkoutId)).isEqualTo(2);
  }

  private int passports(long checkoutId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM checkout_travelers"
            + " WHERE checkout_id = ? AND passport_number IS NOT NULL",
        Integer.class,
        checkoutId);
  }

  /** 탈퇴하면 토큰으로 조회할 수 없으므로 DB에서 상태를 기다린다(5초). */
  private void awaitStatus(long checkoutId, String expected) throws InterruptedException {
    String status = null;
    for (int i = 0; i < 100; i++) {
      status =
          jdbc.queryForObject(
              "SELECT status FROM checkouts WHERE id = ?", String.class, checkoutId);
      if (expected.equals(status)) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("checkout " + checkoutId + " is " + status + ", not " + expected);
  }

  // ---------------------------------------------------------------- 도우미

  private ResultActions createDraft(List<Long> travelerIds, boolean agreed) throws Exception {
    String ids = String.join(",", travelerIds.stream().map(String::valueOf).toList());
    return mockMvc.perform(
        post("/checkouts")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"searchId\":"
                    + SEARCH_ID
                    + ",\"versionNo\":1,\"travelerIds\":["
                    + ids
                    + "],\"personalInfoAgreed\":"
                    + agreed
                    + "}"));
  }

  private ResultActions approve(long checkoutId, String stepUpToken) throws Exception {
    var request =
        post("/checkouts/" + checkoutId + "/approve").header("Authorization", session.bearer());
    if (stepUpToken != null) {
      request.header(StepUpTestSupport.HEADER, stepUpToken);
    }
    return mockMvc.perform(request);
  }

  /** 끝날 때까지(5초) 진행 상태를 다시 읽는다. */
  private String awaitEnd(long checkoutId) throws Exception {
    for (int i = 0; i < 100; i++) {
      String body =
          mockMvc
              .perform(get("/checkouts/" + checkoutId).header("Authorization", session.bearer()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      String status = JsonPath.read(body, "$.result.status");
      if (!List.of("IN_PROGRESS", "COMPENSATING", "CANCELLING").contains(status)) {
        return body;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("checkout " + checkoutId + " did not finish");
  }

  private static long checkoutId(ResultActions created) throws Exception {
    Number id =
        JsonPath.read(
            created.andReturn().getResponse().getContentAsString(), "$.result.checkoutId");
    return id.longValue();
  }

  private long traveler(boolean self) {
    return travelerService
        .create(
            session.userId(),
            new TravelerReqDTO.CreateTraveler(
                self,
                null,
                self ? "HONG" : "KIM",
                self ? "GILDONG" : "MINSU",
                LocalDate.of(1990, 1, 1),
                TravelerGender.MALE,
                "KR",
                new TravelerReqDTO.TravelerPassport(
                    self ? "M12345678" : "M87654321", LocalDate.of(2032, 5, 31), "KR")))
        .travelerId();
  }

  /** 본인이 아닌 여행자. 여권 만료일만 정한다. */
  private long traveler(LocalDate passportExpiresOn) {
    return travelerService
        .create(
            session.userId(),
            new TravelerReqDTO.CreateTraveler(
                false,
                null,
                "PARK",
                "SEOJUN",
                LocalDate.of(1992, 2, 2),
                TravelerGender.MALE,
                "KR",
                new TravelerReqDTO.TravelerPassport("M11112222", passportExpiresOn, "KR")))
        .travelerId();
  }

  private long travelerWithoutPassport() {
    return travelerService
        .create(
            session.userId(),
            new TravelerReqDTO.CreateTraveler(
                false,
                null,
                "LEE",
                "JIWOO",
                LocalDate.of(2015, 1, 1),
                TravelerGender.FEMALE,
                "KR",
                null))
        .travelerId();
  }

  private long newCard(long userId) {
    String customerKey = paymentMethodService.customerKey(userId);
    return paymentMethodService
        .register(userId, new PaymentMethodReqDTO.Register("bln_" + UUID.randomUUID(), customerKey))
        .paymentMethodId();
  }

  /** 서명 검증 없이 결제 권한 행을 넣는다(허락 규칙만 본다). 유효기간은 오늘(2026-12-01)부터 1년. */
  private long mandate(
      long perPayment, long monthly, boolean flight, boolean stay, String approvalMode) {
    return jdbc.queryForObject(
        """
        INSERT INTO mandates (user_id, payment_method_id, signing_request_id, holder_name, holder_email,
            card_company, card_last4, per_payment_limit, monthly_limit, allow_flight, allow_stay,
            allow_experience, term_type, valid_from, valid_until, approval_mode, signed_payload,
            assertion, passkey_id, audit_location, audit_sha256, status, signed_at, created_at, updated_at)
        VALUES (?, ?, ?, '홍길동', 'hong@example.com', '목업카드', '1234', ?, ?, ?, ?, false, 'ONE_YEAR',
            DATE '2026-12-01', DATE '2027-11-30', ?, '{}', '{}', 1, 'local://test', repeat('0', 64),
            'ACTIVE', now(), now(), now())
        RETURNING id
        """,
        Long.class,
        session.userId(),
        cardId,
        "sr_" + UUID.randomUUID(),
        perPayment,
        monthly,
        flight,
        stay,
        approvalMode);
  }

  private static SelectedTrip selected(SearchResDTO.Combination combination, String arrival) {
    return selected(combination, arrival, false);
  }

  private static SelectedTrip selected(
      SearchResDTO.Combination combination, String arrival, boolean domestic) {
    return new SelectedTrip(
        combination,
        901L,
        "TYO",
        "도쿄",
        domestic,
        new SearchResDTO.FlightLeg(
            "ICN",
            arrival,
            LocalDateTime.of(2026, 12, 18, 9, 10),
            LocalDateTime.of(2026, 12, 18, 11, 35),
            145,
            0,
            "KE 703"),
        new SearchResDTO.FlightLeg(
            arrival,
            "ICN",
            LocalDateTime.of(2026, 12, 20, 18, 20),
            LocalDateTime.of(2026, 12, 20, 20, 55),
            155,
            0,
            "KE 704"),
        LocalDate.of(2026, 12, 18),
        LocalDate.of(2026, 12, 20),
        new SelectedTrip.SupplierOffer("DUFFEL_TEST", "off_1"),
        new SelectedTrip.SupplierOffer("LITEAPI_SANDBOX", "rate_1"));
  }

  private static SearchResDTO.Combination combination(int passengers) {
    return new SearchResDTO.Combination(
        1L,
        SEARCH_ID,
        1,
        new SearchResDTO.CombinationFlight(10L, "대한항공", "KE703", "KE704", "ECONOMY", passengers),
        new SearchResDTO.CombinationStay(20L, "신주쿠 호텔", "스탠더드 트윈", 2, true, null, null, null),
        List.of(),
        FLIGHT_AMOUNT,
        STAY_AMOUNT,
        0,
        FLIGHT_AMOUNT + STAY_AMOUNT,
        null,
        null,
        "KRW",
        ClockOverride.T0,
        ClockOverride.T0);
  }
}
