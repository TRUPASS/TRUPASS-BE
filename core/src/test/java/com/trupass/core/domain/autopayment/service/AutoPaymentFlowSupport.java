package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.checkout.service.FakeMerchant;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SearchRunner;
import com.trupass.core.support.AutoPaymentFixtures;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 자동 결제 흐름 테스트의 공통 준비. 검색은 저장만 하고 돌리지 않으며(끝났다고 직접 알린다), 판매자는 {@link FakeMerchant}, 메일은 {@link
 * #mails}에 모은다. DB는 실제다.
 */
@Import({
  StepUpTestSupport.class,
  ClockOverride.class,
  BookedTripTestSupport.class,
  AutoPaymentFixtures.class,
  AutoPaymentFlowSupport.FakeMerchantConfig.class
})
abstract class AutoPaymentFlowSupport {

  @TestConfiguration(proxyBeanMethods = false)
  static class FakeMerchantConfig {
    @Bean
    @Primary
    MerchantClient fakeMerchant() {
      return new FakeMerchant();
    }
  }

  static final LocalDate VALID_PASSPORT = LocalDate.of(2032, 5, 31);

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
  @MockitoBean MailClient mailClient;

  /** 보낸 메일. */
  final List<MailClientReqDTO.Mail> mails = new CopyOnWriteArrayList<>();

  FakeMerchant merchant;
  StepUpTestSupport.Session session;
  long userId;
  long cardId;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    merchant = (FakeMerchant) merchantClient;
    merchant.reset();
    session = stepUp.verifiedLogin("auto-payment-" + UUID.randomUUID());
    userId = session.userId();
    cardId = fixtures.card(userId);
    passengers(2);
    mailWorks();
  }

  void mailWorks() {
    willAnswer(
            call -> {
              mails.add(call.getArgument(0));
              return new MailClientResDTO.Accepted("m-" + mails.size(), true);
            })
        .given(mailClient)
        .send(any());
  }

  // ---------------------------------------------------------------- 도우미

  void passengers(int count) {
    given(searchQueryService.selectedTrip(eq(userId), anyLong(), anyInt()))
        .willAnswer(call -> AutoPaymentFixtures.tokyo(call.getArgument(1), count));
  }

  long autoMandate() {
    return fixtures.mandate(userId, cardId, 1_000_000, 2_000_000, "AUTO_AFTER_NOTICE");
  }

  void revoke(long mandateId) {
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE id = ?", mandateId);
  }

  List<Long> travelers(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> fixtures.traveler(userId, VALID_PASSPORT))
        .toList();
  }

  ResultActions start(List<Long> travelerIds) throws Exception {
    return startRaw(
        travelerIds == null
            ? "null"
            : "{\"travelerIds\":" + travelerIds + ",\"personalInfoAgreed\":true}");
  }

  ResultActions startRaw(String autoPayment) throws Exception {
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

  void refuse(List<Long> travelerIds, int status, String code) throws Exception {
    start(travelerIds).andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    assertThat(searches()).as("검색도 저장하지 않는다").isZero();
  }

  int searches() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM searches WHERE user_id = ?", Integer.class, userId);
  }

  long startAndFinish(int travelers) throws Exception {
    long searchId = searchId(start(travelers(travelers)).andExpect(status().isOk()));
    fixtures.finishSearch(searchId, SearchStatus.COMPLETED);
    return searchId;
  }

  static long searchId(ResultActions started) throws Exception {
    Number id =
        JsonPath.read(started.andReturn().getResponse().getContentAsString(), "$.result.searchId");
    return id.longValue();
  }

  ResultActions state(long searchId) throws Exception {
    return mockMvc.perform(
        get("/searches/" + searchId + "/versions/1/auto-payment")
            .header("Authorization", session.bearer()));
  }

  ResultActions mine() throws Exception {
    return mockMvc.perform(get("/auto-payments/me").header("Authorization", session.bearer()));
  }

  void assertSkipped(long searchId, String reason) throws Exception {
    await(
        "SELECT count(*) FROM auto_payments WHERE search_id = ? AND status = 'SKIPPED'", searchId);
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value(reason))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false));
  }

  void await(String sql, long searchId) throws Exception {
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

  /** 견적을 받고 안내 메일을 보내 3분을 세기 시작한 자동 결제의 검색 번호. */
  long scheduled() throws Exception {
    long searchId = startAndFinish(2);
    awaitStatus(searchId, "SCHEDULED");
    return searchId;
  }

  void awaitStatus(long searchId, String status) throws Exception {
    await(
        "SELECT count(*) FROM auto_payments WHERE status = '" + status + "' AND search_id = ?",
        searchId);
  }

  long autoPaymentId(long searchId) {
    return jdbc.queryForObject(
        "SELECT id FROM auto_payments WHERE search_id = ?", Long.class, searchId);
  }

  /** 안내 메일의 멈추기 링크에 있는 토큰. */
  static String cancelToken(MailClientReqDTO.Mail mail) {
    Matcher link =
        Pattern.compile("https://trupass\\.test/auto-payment/stop#token=(\\S+)")
            .matcher(mail.text());
    assertThat(link.find()).as("멈추기 링크").isTrue();
    return link.group(1);
  }

  ResultActions cancel(long autoPaymentId) throws Exception {
    return mockMvc.perform(
        post("/auto-payments/" + autoPaymentId + "/cancel")
            .header("Authorization", session.bearer()));
  }

  ResultActions cancelByToken(String token) throws Exception {
    return mockMvc.perform(
        post("/auto-payments/cancel-by-token")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"token\":\"" + token + "\"}"));
  }
}
