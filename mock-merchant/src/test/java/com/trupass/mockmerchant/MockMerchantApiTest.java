package com.trupass.mockmerchant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
class MockMerchantApiTest {
  private static final String DEFAULT_OFFER = "A-ICN-KIX-001";

  @Autowired MockMvc mockMvc;

  @Autowired MutableClock clock;

  @BeforeEach
  void resetClock() {
    clock.set(Instant.parse("2026-01-01T00:00:00Z"));
  }

  @Test
  void 판매자별_오퍼를_조회한다() throws Exception {
    mockMvc
        .perform(get("/merchants/A/offers"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].merchantId").value("A"));
    mockMvc.perform(get("/merchants/Z/offers")).andExpect(status().isNotFound());
  }

  @Test
  void X_Mock_Fail_SOLD_OUT으로_hold를_요청하면_409가_온다() throws Exception {
    hold(null, "SOLD_OUT", DEFAULT_OFFER)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SOLD_OUT"));
  }

  @Test
  void 같은_Idempotency_Key로_두_번_hold하면_같은_응답이_온다() throws Exception {
    String key = newKey();
    String first =
        hold(key).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    String second =
        hold(key)
            .andExpect(status().isCreated())
            .andExpect(header().string(IdempotencyFilter.REPLAYED_HEADER, "true"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(second).isEqualTo(first);

    String otherKey = hold(newKey()).andReturn().getResponse().getContentAsString();
    assertThat(otherKey).as("다른 키는 새 hold를 만든다").isNotEqualTo(first);
  }

  @Test
  void 첫_응답이_SOLD_OUT이면_같은_키_재요청도_SOLD_OUT을_재생한다() throws Exception {
    String key = newKey();
    hold(key, "SOLD_OUT", DEFAULT_OFFER).andExpect(status().isConflict());
    hold(key).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOLD_OUT"));
  }

  @Test
  void _5xx는_저장하지_않아_같은_키로_재시도하면_성공한다() throws Exception {
    String key = newKey();
    hold(key, "ERROR_500", DEFAULT_OFFER).andExpect(status().isInternalServerError());
    hold(key).andExpect(status().isCreated());
  }

  @Test
  void 같은_키를_다른_요청에_쓰면_422() throws Exception {
    String key = newKey();
    hold(key, null, "A-ICN-KIX-001").andExpect(status().isCreated());
    hold(key, null, "A-ICN-FUK-001")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
  }

  @Test
  void hold_pay_confirm_cancel_정상_흐름() throws Exception {
    String holdId = extract(hold(newKey()), "holdId");
    mockMvc
        .perform(payRequest(holdId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"));
    String bookingId = extract(mockMvc.perform(post("/holds/" + holdId + "/confirm")), "bookingId");
    mockMvc
        .perform(post("/bookings/" + bookingId + "/cancel"))
        .andExpect(jsonPath("$.status").value("CANCELLED"))
        .andExpect(jsonPath("$.refundAmount").value(320_000));
  }

  @Test
  void 확정하고_24시간까지는_전액을_돌려주고_그_뒤에는_10퍼센트를_뗀다() throws Exception {
    String bookingId = booking();
    clock.set(clock.instant().plus(Duration.ofHours(24)));
    mockMvc
        .perform(get("/bookings/" + bookingId + "/cancellation"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.refundAmount").value(320_000))
        .andExpect(jsonPath("$.feeAmount").value(0))
        .andExpect(jsonPath("$.freeUntil").value("2026-01-02T00:00:00Z"));

    clock.set(clock.instant().plusSeconds(1));
    mockMvc
        .perform(get("/bookings/" + bookingId + "/cancellation"))
        .andExpect(jsonPath("$.refundAmount").value(288_000))
        .andExpect(jsonPath("$.feeAmount").value(32_000));
    mockMvc
        .perform(post("/bookings/" + bookingId + "/cancel"))
        .andExpect(jsonPath("$.refundAmount").value(288_000));
    mockMvc
        .perform(get("/bookings/" + bookingId + "/cancellation"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("BOOKING_CANCELLED"));
  }

  @Test
  void 서버를_다시_띄워_예약을_잃어도_예약번호로_취소할_수_있다() throws Exception {
    MockMerchantProperties defaults =
        new MockMerchantProperties(
            Duration.ofMinutes(10),
            Duration.ofSeconds(30),
            Duration.ofMinutes(15),
            Duration.ofHours(24),
            10);
    String bookingId = booking();
    clock.set(clock.instant().plus(Duration.ofDays(3)));

    MerchantStore restarted = new MerchantStore(clock, defaults);
    assertThat(restarted.quoteCancellation(bookingId).feeAmount()).isEqualTo(32_000);
    assertThat(restarted.cancelBooking(bookingId).refundAmount()).isEqualTo(288_000);
    assertThat(restarted.cancelBooking(bookingId).refundAmount())
        .as("두 번 취소해도 처음 결과다")
        .isEqualTo(288_000);
  }

  @Test
  void 없는_예약은_취소하지_못한다() throws Exception {
    for (String unknown : new String[] {"bk_unknown", "bk_Z_KRW_6ywk_t7x0a1_9f3b21c0"}) {
      mockMvc
          .perform(get("/bookings/" + unknown + "/cancellation"))
          .andExpect(status().isNotFound());
      mockMvc
          .perform(post("/bookings/" + unknown + "/cancel"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }
  }

  /** 32만 원짜리 예약 하나를 확정한다. */
  private String booking() throws Exception {
    String holdId = extract(hold(newKey()), "holdId");
    mockMvc.perform(payRequest(holdId)).andExpect(status().isOk());
    return extract(mockMvc.perform(post("/holds/" + holdId + "/confirm")), "bookingId");
  }

  @Test
  void hold는_10분_뒤_만료되어_pay할_수_없고_release는_여전히_성공한다() throws Exception {
    String holdId = extract(hold(newKey()), "holdId");
    clock.set(clock.instant().plus(Duration.ofMinutes(10)));

    mockMvc
        .perform(payRequest(holdId))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.code").value("HOLD_EXPIRED"));
    mockMvc
        .perform(post("/holds/" + holdId + "/release"))
        .andExpect(jsonPath("$.status").value("RELEASED"));
  }

  @Test
  void 견적을_내면_그_금액으로_hold를_잡고_견적이_만료되면_잡지_못한다() throws Exception {
    ResultActions quote =
        mockMvc
            .perform(
                post("/merchants/B/quotes")
                    .header(IdempotencyFilter.HEADER, "co_q:B:QUOTE")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"title\":\"도쿄 신주쿠 호텔 2박\",\"amount\":412000,\"currency\":\"KRW\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.merchantId").value("B"))
            .andExpect(jsonPath("$.category").value("STAY"))
            .andExpect(jsonPath("$.amount").value(412000))
            .andExpect(jsonPath("$.expiresAt").value("2026-01-01T00:15:00Z"));
    String offerId = extract(quote, "offerId");

    mockMvc
        .perform(
            post("/merchants/B/holds")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"offerId\":\"" + offerId + "\",\"quantity\":1}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.amount").value(412000));
    hold(newKey(), null, offerId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("OFFER_NOT_FOUND"));

    clock.set(clock.instant().plus(Duration.ofMinutes(15)));
    mockMvc
        .perform(
            post("/merchants/B/holds")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"offerId\":\"" + offerId + "\",\"quantity\":1}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("OFFER_NOT_FOUND"));
  }

  @Test
  void 견적_요청이_올바르지_않거나_없는_판매자면_거절한다() throws Exception {
    mockMvc
        .perform(
            post("/merchants/B/quotes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"\",\"amount\":0,\"currency\":\"krw\"}"))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            post("/merchants/Z/quotes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\",\"amount\":1,\"currency\":\"KRW\"}"))
        .andExpect(status().isNotFound());
  }

  private ResultActions hold(String key) throws Exception {
    return hold(key, null, DEFAULT_OFFER);
  }

  private ResultActions hold(String key, String fail, String offerId) throws Exception {
    MockHttpServletRequestBuilder request =
        post("/merchants/A/holds")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"offerId\":\"" + offerId + "\",\"quantity\":1}");
    if (key != null) {
      request.header(IdempotencyFilter.HEADER, key);
    }
    if (fail != null) {
      request.header(FailureInjectionFilter.FAIL_HEADER, fail);
    }
    return mockMvc.perform(request);
  }

  private static MockHttpServletRequestBuilder payRequest(String holdId) {
    return post("/holds/" + holdId + "/pay")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"amount\":320000,\"currency\":\"KRW\"}");
  }

  private static String extract(ResultActions result, String field) throws Exception {
    String body = result.andReturn().getResponse().getContentAsString();
    Matcher matcher = Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(body);
    assertThat(matcher.find()).as("%s in %s", field, body).isTrue();
    return matcher.group(1);
  }

  private static String newKey() {
    return "co_" + UUID.randomUUID() + ":A:HOLD";
  }

  @TestConfiguration
  static class ClockConfig {
    @Bean
    @Primary
    MutableClock mutableClock() {
      return new MutableClock();
    }
  }
}
