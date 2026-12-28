package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.support.PriceWatchFixtures;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

/** 조건부 자동 결제 흐름 테스트의 공통 준비. 다시 하는 검색은 저장만 하고 돌리지 않는다(끝난 결과를 직접 저장한다). */
@Import(PriceWatchFixtures.class)
abstract class PriceWatchFlowSupport extends AutoPaymentFlowSupport {
  static final long TARGET = 500_000;

  @Autowired PriceWatchFixtures watchFixtures;
  @Autowired PriceWatchRunner runner;
  @MockitoSpyBean PriceWatchPolicy watchPolicy;

  /** 회차가 오전 · 오후 9시 정각이 되게 한다. */
  @BeforeEach
  void onTheHour() {
    willReturn(0).given(watchPolicy).pickMinute();
  }

  /** 앞 테스트가 남긴 예약과 검색이 검색 자리를 차지하지 않게 한다. */
  @BeforeEach
  void noWatchesLeft() {
    jdbc.update(
        "UPDATE price_watches SET status = 'CANCELLED', next_check_at = NULL WHERE finished_at IS NULL");
    jdbc.update(
        "UPDATE search_versions SET status = 'CANCELED', completed_at = now()"
            + " WHERE origin = 'WATCH' AND status = 'IN_PROGRESS'");
  }

  /** 지금 60만 원인 검색에 목표가 50만 원, 기한 12월 10일로 건다. */
  long registered() throws Exception {
    return registered("");
  }

  /** {@code options}는 {@code ,"이름":값} 꼴로 더 고른 조건이다. */
  long registered(String options) throws Exception {
    autoMandate();
    long searchId = watchFixtures.source(userId, 380_000, 220_000);
    String body =
        register(searchId, TARGET, "2026-12-10", travelers(2), options)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return ((Number) JsonPath.read(body, "$.result.priceWatchId")).longValue();
  }

  ResultActions register(long searchId, long target, String deadline, List<Long> travelerIds)
      throws Exception {
    return register(searchId, target, deadline, travelerIds, "");
  }

  ResultActions register(
      long searchId, long target, String deadline, List<Long> travelerIds, String options)
      throws Exception {
    return register(
        searchId,
        target,
        deadline,
        travelerIds,
        stepUp.tokenFor(session, StepUpAction.PRICE_WATCH_REGISTER, String.valueOf(searchId)),
        options);
  }

  /** {@code options}는 {@code ,"이름":값} 꼴로 더 보낼 값이다. */
  ResultActions register(
      long searchId,
      long target,
      String deadline,
      List<Long> travelerIds,
      String stepUpToken,
      String options)
      throws Exception {
    return mockMvc.perform(
        post("/price-watches")
            .header("Authorization", session.bearer())
            .header(StepUpTestSupport.HEADER, stepUpToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {"searchId":%d,"versionNo":1,"targetAmount":%d,"deadline":"%s","travelerIds":%s,
                 "personalInfoAgreed":true%s}
                """
                    .formatted(searchId, target, deadline, travelerIds, options)));
  }

  ResultActions watches() throws Exception {
    return mockMvc.perform(get("/price-watches").header("Authorization", session.bearer()));
  }

  ResultActions cancelWatch(long watchId) throws Exception {
    return mockMvc.perform(
        post("/price-watches/" + watchId + "/cancel").header("Authorization", session.bearer()));
  }

  Map<String, Object> watch(long watchId) {
    return jdbc.queryForMap("SELECT * FROM price_watches WHERE id = ?", watchId);
  }

  String watchStatus(long watchId) {
    return (String) watch(watchId).get("status");
  }

  void awaitWatch(long watchId, String status) throws Exception {
    for (int i = 0; i < 100 && !watchStatus(watchId).equals(status); i++) {
      Thread.sleep(50);
    }
    assertThat(watch(watchId)).containsEntry("status", status);
  }

  /** 차례가 돼 다시 검색하기 시작했다. */
  void startRound(long watchId) {
    clock.advance(Duration.ofHours(12));
    merchant.quoteExpiresAt(clock.instant().plus(Duration.ofMinutes(15)));
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("SEARCHING");
  }

  long roundSearch(long watchId) {
    return (Long) watch(watchId).get("round_search_id");
  }

  int autoPayments() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM auto_payments WHERE user_id = ?", Integer.class, userId);
  }

  List<String> notifications() {
    return jdbc.queryForList(
        "SELECT notification_type FROM notifications WHERE user_id = ? ORDER BY id",
        String.class,
        userId);
  }
}
