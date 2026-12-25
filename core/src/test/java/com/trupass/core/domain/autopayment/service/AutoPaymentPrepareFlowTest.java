package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.checkout.service.FakeMerchant;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SearchRunner;
import com.trupass.core.support.AutoPaymentFixtures;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 자동 결제를 켜고 시작한 검색: 켤 수 있는지 → 검색 완료 → 견적과 조건 확인 → 메일 기한. 검색은 저장만 하고 돌리지 않으며(끝났다고 직접 알린다), 판매자는
 * {@link FakeMerchant}, DB는 실제다.
 */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({
  StepUpTestSupport.class,
  ClockOverride.class,
  BookedTripTestSupport.class,
  AutoPaymentFixtures.class,
  AutoPaymentPrepareFlowTest.FakeMerchantConfig.class
})
class AutoPaymentPrepareFlowTest {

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

  private static final LocalDate VALID_PASSPORT = LocalDate.of(2032, 5, 31);

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired MerchantClient merchantClient;
  @Autowired AutoPaymentFixtures fixtures;
  @Autowired BookedTripTestSupport bookedTrips;
  @Autowired AutoPaymentWatcher watcher;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean SearchQueryService searchQueryService;
  @MockitoBean SearchRunner searchRunner;

  private FakeMerchant merchant;
  private StepUpTestSupport.Session session;
  private long userId;
  private long cardId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    merchant = (FakeMerchant) merchantClient;
    merchant.reset();
    session = stepUp.verifiedLogin("auto-payment-" + UUID.randomUUID());
    userId = session.userId();
    cardId = fixtures.card(userId);
    passengers(2);
  }

  // ---------------------------------------------------------------- 켜기

  @Test
  void 자동_결제를_보내지_않으면_지금과_똑같이_검색만_시작한다() throws Exception {
    long searchId =
        searchId(start(null).andExpect(jsonPath("$.result.autoPaymentId").value(nullValue())));

    state(searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.serverTime").value("2026-12-01T00:00:00Z"))
        .andExpect(jsonPath("$.result.autoPayment").value(nullValue()));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 켜고_시작하면_준비_중이고_검색이_끝나면_견적을_받아_확정_금액과_카드를_적는다() throws Exception {
    autoMandate();
    merchant.quotePrice("B", 212_000);
    ResultActions started =
        start(travelers(2))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.result.autoPaymentId").value(notNullValue()));
    long searchId = searchId(started);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(true))
        .andExpect(jsonPath("$.result.autoPayment.amount").value(nullValue()))
        .andExpect(jsonPath("$.result.autoPayment.card").value(nullValue()));

    clock.advance(Duration.ofSeconds(40));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);

    awaitQuoted(searchId);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value(nullValue()))
        .andExpect(jsonPath("$.result.autoPayment.amount").value(512_000))
        .andExpect(jsonPath("$.result.autoPayment.searchedAmount").value(500_000))
        .andExpect(jsonPath("$.result.autoPayment.currency").value("KRW"))
        .andExpect(jsonPath("$.result.autoPayment.orderName").value("대한항공 항공권 · 신주쿠 호텔 2박"))
        .andExpect(jsonPath("$.result.autoPayment.card.cardLast4").value("1234"))
        .andExpect(jsonPath("$.result.autoPayment.scheduledAt").value(nullValue()));
    assertThat(merchant.calls()).as("견적만 받고 예약 · 결제는 하지 않는다").containsExactly("QUOTE A", "QUOTE B");
    Map<String, Object> checkout =
        jdbc.queryForMap(
            "SELECT status, personal_info_agreed_at = TIMESTAMPTZ '2026-12-01T00:00:00Z' AS agreed"
                + " FROM checkouts WHERE id = (SELECT checkout_id FROM auto_payments WHERE search_id = ?)",
            searchId);
    assertThat(checkout)
        .as("동의한 시각은 검색을 시작한 때다")
        .containsEntry("status", "DRAFT")
        .containsEntry("agreed", true);
  }

  @Test
  void 자동_결제를_허락한_권한이_없으면_검색도_시작하지_않는다() throws Exception {
    long traveler = fixtures.traveler(userId, VALID_PASSPORT);
    refuse(List.of(traveler), 404, "MANDATE404_2");

    long mandateId = fixtures.mandate(userId, cardId, 1_000_000, 2_000_000, "AUTO_WITHIN_LIMIT");
    refuse(List.of(traveler), 409, "MANDATE409_2");

    revoke(mandateId);
    long auto = autoMandate();
    jdbc.update("UPDATE mandates SET allow_stay = false WHERE id = ?", auto);
    refuse(List.of(traveler), 422, "MANDATE422_1");

    jdbc.update("UPDATE mandates SET allow_stay = true WHERE id = ?", auto);
    jdbc.update("UPDATE payment_methods SET status = 'DELETED' WHERE id = ?", cardId);
    refuse(List.of(traveler), 404, "PAYMENT404_2");
  }

  @Test
  void 여행자가_내_것이_아니거나_여권이_없거나_동의하지_않으면_검색도_시작하지_않는다() throws Exception {
    autoMandate();
    long traveler = fixtures.traveler(userId, VALID_PASSPORT);
    long other = stepUp.verifiedLogin("auto-payment-other-" + UUID.randomUUID()).userId();

    refuse(List.of(fixtures.traveler(other, VALID_PASSPORT)), 404, "TRAVELER404_1");
    refuse(List.of(traveler, fixtures.traveler(userId, null)), 400, "CHECKOUT400_3");
    refuse(List.of(), 400, "COMMON400_1");
    refuse(List.of(traveler, traveler), 400, "COMMON400_1");
    startRaw("{\"travelerIds\":[" + traveler + "],\"personalInfoAgreed\":false}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    assertThat(searches()).isZero();
  }

  @Test
  void 한_사람에_하나만_기다리고_자동_결제_없는_검색은_그대로_할_수_있다() throws Exception {
    autoMandate();
    List<Long> travelers = travelers(2);
    long searchId = searchId(start(travelers));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    awaitQuoted(searchId);

    start(travelers)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTOPAY409_1"));
    mine()
        .andExpect(jsonPath("$.result.available").value(true))
        .andExpect(jsonPath("$.result.blocked.code").value("AUTOPAY409_1"))
        .andExpect(jsonPath("$.result.pending.searchId").value((int) searchId));

    start(null).andExpect(status().isOk());
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"));
  }

  @Test
  void 켤_수_있는지_미리_알려_준다() throws Exception {
    mine()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.available").value(true))
        .andExpect(jsonPath("$.result.blocked.code").value("MANDATE404_2"))
        .andExpect(jsonPath("$.result.blocked.message").isNotEmpty())
        .andExpect(jsonPath("$.result.pending").value(nullValue()));

    autoMandate();
    mine().andExpect(jsonPath("$.result.blocked").value(nullValue()));
  }

  // ---------------------------------------------------------------- 견적과 조건

  @Test
  void 읽은_인원과_여행자_수가_다르면_결제하지_않는다() throws Exception {
    autoMandate();
    passengers(3);
    assertSkipped(startAndFinish(2), "TRAVELER_COUNT_MISMATCH");
    assertThat(merchant.calls()).isEmpty();
  }

  @Test
  void 여행이_끝나기_전에_만료되는_여권이_있으면_결제하지_않는다() throws Exception {
    autoMandate();
    passengers(1);
    long searchId = searchId(start(List.of(fixtures.traveler(userId, LocalDate.of(2026, 12, 19)))));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    assertSkipped(searchId, "PASSPORT_EXPIRES");
  }

  @Test
  void 확정_금액이_적은_예산을_넘으면_금액을_남기고_결제하지_않는다() throws Exception {
    autoMandate();
    merchant.quotePrice("B", 200_001);
    given(searchQueryService.budget(eq(userId), anyLong(), anyInt()))
        .willReturn(Optional.of(500_000L));
    long searchId = startAndFinish(2);

    assertSkipped(searchId, "OVER_BUDGET");
    state(searchId).andExpect(jsonPath("$.result.autoPayment.amount").value(500_001));
  }

  @Test
  void 확정_금액이_예산과_같으면_결제할_수_있다() throws Exception {
    autoMandate();
    given(searchQueryService.budget(eq(userId), anyLong(), anyInt()))
        .willReturn(Optional.of(500_000L));
    long searchId = startAndFinish(2);
    awaitQuoted(searchId);
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"));
  }

  @Test
  void 결제_권한의_1회_한도나_월_한도를_넘으면_결제하지_않는다() throws Exception {
    long small = fixtures.mandate(userId, cardId, 499_999, 2_000_000, "AUTO_AFTER_NOTICE");
    assertSkipped(startAndFinish(2), "OVER_PAYMENT_LIMIT");

    revoke(small);
    fixtures.mandate(userId, cardId, 1_000_000, 499_999, "AUTO_AFTER_NOTICE");
    assertSkipped(startAndFinish(2), "OVER_MONTHLY_LIMIT");
  }

  @Test
  void 검색하는_사이_권한을_폐기했거나_카드나_여행자를_지웠으면_결제하지_않는다() throws Exception {
    long mandateId = autoMandate();
    long first = searchId(start(travelers(2)));
    revoke(mandateId);
    fixtures.finishSearch(first, SearchStatus.COMPLETED);
    assertSkipped(first, "MANDATE_UNAVAILABLE");

    autoMandate();
    List<Long> travelers = travelers(2);
    long second = searchId(start(travelers));
    jdbc.update("DELETE FROM travelers WHERE id = ?", travelers.getFirst());
    fixtures.finishSearch(second, SearchStatus.COMPLETED);
    assertSkipped(second, "TRAVELER_CHANGED");

    long third = searchId(start(travelers(2)));
    jdbc.update("UPDATE payment_methods SET status = 'DELETED' WHERE id = ?", cardId);
    fixtures.finishSearch(third, SearchStatus.COMPLETED);
    assertSkipped(third, "CARD_UNAVAILABLE");
  }

  @Test
  void 같은_날짜에_확정된_여행이_있으면_견적도_받지_않는다() throws Exception {
    autoMandate();
    long booked = bookedTrips.trip(userId, "COMPLETED", null, "2026-12-20", 3);
    assertSkipped(startAndFinish(2), "DATE_CONFLICT");
    assertThat(merchant.calls()).isEmpty();

    jdbc.update("UPDATE checkouts SET status = 'CANCELLED' WHERE id = ?", booked);
    bookedTrips.trip(userId, "COMPLETED", null, "2026-12-21", 3);
    long searchId = startAndFinish(2);
    awaitQuoted(searchId);
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"));
  }

  @Test
  void 판매자_견적을_받지_못하면_결제하지_않는다() throws Exception {
    autoMandate();
    merchant.fail(
        FakeMerchant.Op.QUOTE, "B", FakeMerchant.Fault.BEFORE, MerchantErrorCode.TIMEOUT, 5);
    assertSkipped(startAndFinish(2), "QUOTE_FAILED");
  }

  @Test
  void 견적이_3분을_다_세기_전에_만료되면_결제하지_않는다() throws Exception {
    autoMandate();
    merchant.quoteExpiresAt(ClockOverride.T0.plusSeconds(209));
    assertSkipped(startAndFinish(2), "QUOTE_TOO_SHORT");

    merchant.quoteExpiresAt(ClockOverride.T0.plusSeconds(210));
    long searchId = startAndFinish(2);
    awaitQuoted(searchId);
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"));
  }

  // ---------------------------------------------------------------- 검색과 기한

  @Test
  void 검색이_실패하거나_취소되면_자동_결제도_끝난다() throws Exception {
    autoMandate();
    long failed = searchId(start(travelers(2)));
    fixtures.finishSearch(failed, SearchStatus.FAILED);
    assertSkipped(failed, "SEARCH_FAILED");

    long canceled = searchId(start(travelers(2)));
    mockMvc
        .perform(
            post("/searches/" + canceled + "/versions/1/cancel")
                .header("Authorization", session.bearer()))
        .andExpect(status().isOk());
    state(canceled)
        .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value("SEARCH_CANCELED"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false))
        .andExpect(jsonPath("$.result.autoPayment.finishedAt").value("2026-12-01T00:00:00Z"));
    mine().andExpect(jsonPath("$.result.pending").value(nullValue()));
  }

  @Test
  void 검색이_끝나고_2분_안에_메일을_보내지_못하면_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = searchId(start(travelers(2)));
    clock.advance(Duration.ofMinutes(5));
    watcher.watch();
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING")); // 검색하는 시간은 세지 않는다.

    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    awaitQuoted(searchId);
    clock.advance(Duration.ofSeconds(119));
    watcher.watch();
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("PREPARING"));
    clock.advance(Duration.ofSeconds(1));
    watcher.watch();
    assertSkipped(searchId, "NOTICE_NOT_SENT");
  }

  // ---------------------------------------------------------------- 도우미

  private void passengers(int count) {
    given(searchQueryService.selectedTrip(eq(userId), anyLong(), anyInt()))
        .willAnswer(call -> AutoPaymentFixtures.tokyo(call.getArgument(1), count));
  }

  private long autoMandate() {
    return fixtures.mandate(userId, cardId, 1_000_000, 2_000_000, "AUTO_AFTER_NOTICE");
  }

  private void revoke(long mandateId) {
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE id = ?", mandateId);
  }

  private List<Long> travelers(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> fixtures.traveler(userId, VALID_PASSPORT))
        .toList();
  }

  private ResultActions start(List<Long> travelerIds) throws Exception {
    return startRaw(
        travelerIds == null
            ? "null"
            : "{\"travelerIds\":" + travelerIds + ",\"personalInfoAgreed\":true}");
  }

  private ResultActions startRaw(String autoPayment) throws Exception {
    return mockMvc.perform(
        post("/searches")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"flightSentence\":\"도쿄 2박\",\"staySentence\":\"\",\"experienceSentence\":\"\","
                    + "\"autoPayment\":"
                    + autoPayment
                    + "}"));
  }

  private void refuse(List<Long> travelerIds, int status, String code) throws Exception {
    start(travelerIds).andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    assertThat(searches()).as("검색도 저장하지 않는다").isZero();
  }

  private int searches() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM searches WHERE user_id = ?", Integer.class, userId);
  }

  private long startAndFinish(int travelers) throws Exception {
    long searchId = searchId(start(travelers(travelers)).andExpect(status().isOk()));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    return searchId;
  }

  private static long searchId(ResultActions started) throws Exception {
    Number id =
        JsonPath.read(started.andReturn().getResponse().getContentAsString(), "$.result.searchId");
    return id.longValue();
  }

  private ResultActions state(long searchId) throws Exception {
    return mockMvc.perform(
        get("/searches/" + searchId + "/versions/1/auto-payment")
            .header("Authorization", session.bearer()));
  }

  private ResultActions mine() throws Exception {
    return mockMvc.perform(get("/auto-payments/me").header("Authorization", session.bearer()));
  }

  private void assertSkipped(long searchId, String reason) throws Exception {
    await(
        "SELECT count(*) FROM auto_payments WHERE search_id = ? AND status = 'SKIPPED'", searchId);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value(reason))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false));
  }

  /** 견적과 조건 확인이 끝날 때까지 기다린다. 확인이 견적을 적은 바로 뒤라, 조금 더 기다려 그 결과까지 본다. */
  private void awaitQuoted(long searchId) throws Exception {
    await(
        "SELECT count(*) FROM auto_payments WHERE search_id = ? AND amount IS NOT NULL", searchId);
    Thread.sleep(100);
  }

  private void await(String sql, long searchId) throws Exception {
    for (int i = 0; i < 100; i++) {
      if (jdbc.queryForObject(sql, Integer.class, searchId) == 1) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError(
        "not reached: "
            + jdbc.queryForList("SELECT * FROM auto_payments WHERE search_id = ?", searchId));
  }
}
