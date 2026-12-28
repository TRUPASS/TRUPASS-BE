package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.PriceWatchFixtures;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

/** 조건부 자동 결제 흐름 테스트의 공통 준비. 다시 하는 검색은 저장만 하고 돌리지 않는다(끝난 결과를 직접 저장한다). */
@Import(PriceWatchFixtures.class)
abstract class PriceWatchFlowSupport extends AutoPaymentFlowSupport {
  static final long TARGET = 500_000;

  private static final Path AUDIT_DIR = auditDir();

  /** 이 회원의 패스키. */
  PasskeyTestAuthenticator device;

  @DynamicPropertySource
  static void auditDir(DynamicPropertyRegistry registry) {
    registry.add("trupass.audit.local-dir", AUDIT_DIR::toString);
  }

  private static Path auditDir() {
    try {
      return Files.createTempDirectory("price-watch-audit");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired PriceWatchFixtures watchFixtures;
  @Autowired PriceWatchRunner runner;
  @MockitoSpyBean PriceWatchPolicy watchPolicy;

  /** 회차가 오전 · 오후 9시 정각이 되게 한다. */
  @BeforeEach
  void onTheHour() {
    willReturn(0).given(watchPolicy).pickMinute();
  }

  /** 첫 패스키를 등록하면 있던 카드와 결제 권한이 폐기되므로 카드를 그 뒤에 다시 등록한다. */
  @Override
  @BeforeEach
  void setUp() throws Exception {
    super.setUp();
    device = new PasskeyTestAuthenticator();
    stepUp.registerPasskey(session, device, null);
    cardId = fixtures.card(userId);
  }

  /** 패스키를 등록했다는 안내 메일은 세지 않는다. */
  @Override
  void mailWorks() {
    willAnswer(
            call -> {
              MailClientReqDTO.Mail mail = call.getArgument(0);
              if (mail.subject().contains("자동 결제")) {
                mails.add(mail);
              }
              return new MailClientResDTO.Accepted("m-" + mails.size(), true);
            })
        .given(mailClient)
        .send(any());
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

  /** 서명을 준비하고, 이 회원의 패스키로 서명해 건다. 준비에서 거절하면 그 응답을 돌려준다. */
  ResultActions register(
      long searchId, long target, String deadline, List<Long> travelerIds, String options)
      throws Exception {
    ResultActions prepared = prepare(searchId, target, deadline, travelerIds, options);
    String body = body(prepared);
    if (prepared.andReturn().getResponse().getStatus() != 200) {
      return prepared;
    }
    return submit(body, device.assertWith(body));
  }

  /** {@code options}는 {@code ,"이름":값} 꼴로 더 고른 조건이다. */
  ResultActions prepare(
      long searchId, long target, String deadline, List<Long> travelerIds, String options)
      throws Exception {
    return mockMvc.perform(
        post("/price-watches/signing-options")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {"searchId":%d,"versionNo":1,"targetAmount":%d,"deadline":"%s","travelerIds":%s,
                 "personalInfoAgreed":true%s}
                """
                    .formatted(searchId, target, deadline, travelerIds, options)));
  }

  /** 서명 준비 응답의 서명 요청에 이 서명을 붙여 건다. */
  ResultActions submit(String prepared, String credential) throws Exception {
    return mockMvc.perform(
        post("/price-watches")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"signingRequestId\":\"%s\",\"credential\":%s}"
                    .formatted(JsonPath.read(prepared, "$.result.signingRequestId"), credential)));
  }

  static String body(ResultActions response) throws Exception {
    return response.andReturn().getResponse().getContentAsString();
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
