package com.trupass.core.domain.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.mandate.service.MandateRevokeService;
import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 패스키를 모두 잃은 사용자의 초기화(U303). 메일이 실제로 나가는 설정(ses)에서 발송만 가짜로 바꾼다. mock 설정에서 닫히는 것은 {@link
 * PasskeyFlowTest}가 본다.
 */
@SpringBootTest(
    properties = {
      "trupass.clients.mail=ses",
      // 테스트는 local 프로필로 떠서, 운영 값을 다시 적는다
      "trupass.passkey.reset.wait-time=72h",
      "trupass.passkey.reset.mail-required=true"
    })
@AutoConfigureMockMvc
@Testcontainers
@Import({ClockOverride.class, StepUpTestSupport.class})
class PasskeyResetFlowTest {
  private static final Path AUDIT_DIR = tempDir();

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @DynamicPropertySource
  static void auditDir(DynamicPropertyRegistry registry) {
    registry.add("trupass.audit.local-dir", AUDIT_DIR::toString);
  }

  @Autowired MockMvc mockMvc;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired UserService userService;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean MailClient mailClient;
  @MockitoSpyBean PaymentClient paymentClient;
  @MockitoSpyBean MandateRevokeService mandateRevokeService;
  @MockitoSpyBean WebAuthnVerifier webAuthnVerifier;

  private final PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
  private String sub;
  private Session session;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    reset(mailClient);
    given(mailClient.send(any())).willReturn(new MailClientResDTO.Accepted("mail-1", true));
    sub = "reset-" + UUID.randomUUID();
    session = stepUp.verifiedLogin(sub);
    stepUp.registerPasskey(session, device, null);
  }

  @Test
  void 메일로_알리고_72시간_뒤에_패스키와_카드와_결제_권한을_모두_없앤다() throws Exception {
    long cardId = registerCard("bln_reset_ok");
    long mandateId = registerMandate(cardId);

    request()
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.available").value(true))
        .andExpect(jsonPath("$.result.status").value("WAITING"))
        .andExpect(jsonPath("$.result.requestedAt").value("2026-12-01T00:00:00Z"))
        .andExpect(jsonPath("$.result.availableAt").value("2026-12-04T00:00:00Z"))
        .andExpect(jsonPath("$.result.expiresAt").value("2026-12-11T00:00:00Z"));
    ArgumentCaptor<MailClientReqDTO.Mail> mail =
        ArgumentCaptor.forClass(MailClientReqDTO.Mail.class);
    verify(mailClient).send(mail.capture());
    assertThat(mail.getValue().to()).isEqualTo(sub + "@example.com");
    assertThat(mail.getValue().subject()).isEqualTo("[Trupass] 패스키 초기화를 요청했습니다");
    assertThat(mail.getValue().text()).contains("2026년 12월 4일 09:00부터", "취소");
    assertThat(notices()).containsExactly("PASSKEY_RESET_REQUESTED");

    // 다시 눌러도 요청은 하나이고 메일도 다시 가지 않는다
    clock.advance(Duration.ofMinutes(5));
    request().andExpect(jsonPath("$.result.availableAt").value("2026-12-04T00:00:00Z"));
    verify(mailClient, times(1)).send(any());
    expectError(complete(), 409, "PASSKEY409_3");

    clock.set(ClockOverride.T0.plus(Duration.ofHours(72)).minusSeconds(1));
    session = stepUp.verifiedLogin(sub);
    state().andExpect(jsonPath("$.result.status").value("WAITING"));
    expectError(complete(), 409, "PASSKEY409_3");
    assertThat(passkeys()).isEqualTo(1);
    assertThat(mandateStatus(mandateId)).isEqualTo("ACTIVE");

    clock.advance(Duration.ofSeconds(1));
    state().andExpect(jsonPath("$.result.status").value("READY"));
    complete().andExpect(status().isOk());

    assertThat(passkeys()).isZero();
    assertThat(mandateStatus(mandateId)).isEqualTo("REVOKED");
    assertThat(paymentMethodService.activeCardIds(session.userId())).isEmpty();
    verify(paymentClient).revokeBillingKey(any());
    verify(mailClient, times(2)).send(any());
    assertThat(notices()).containsExactly("PASSKEY_RESET_REQUESTED", "PASSKEY_RESET_COMPLETED");
    mockMvc
        .perform(get("/notifications").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.items[0].type").value("PASSKEY_RESET_COMPLETED"))
        .andExpect(jsonPath("$.result.items[0].checkoutId").isEmpty());
    state().andExpect(jsonPath("$.result.status").value("NONE"));
    expectError(complete(), 404, "PASSKEY404_2");
    // 이어서 새 패스키를 등록한다
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);
    assertThat(passkeys()).isEqualTo(1);
  }

  @Test
  void 기다리는_동안_패스키를_쓰면_요청이_취소된다() throws Exception {
    request().andExpect(status().isOk());

    stepUp.stepUp(session, device, StepUpAction.PASSKEY_REGISTER, null);

    state().andExpect(jsonPath("$.result.status").value("NONE"));
    assertThat(closed()).containsExactly("CANCELLED/PASSKEY_USED");
    clock.advance(Duration.ofHours(72));
    session = stepUp.verifiedLogin(sub);
    expectError(complete(), 404, "PASSKEY404_2");
    assertThat(passkeys()).isEqualTo(1);
  }

  @Test
  void 어느_세션에서든_취소할_수_있고_하루에_세_번까지_요청한다() throws Exception {
    for (int i = 0; i < 3; i++) {
      request().andExpect(status().isOk());
      session = stepUp.verifiedLogin(sub);
      cancel().andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("NONE"));
    }
    // 요청이 없어도 취소는 성공이다
    cancel().andExpect(status().isOk());
    expectError(request(), 429, "PASSKEY429_1");
    assertThat(closed()).containsExactly("CANCELLED/USER", "CANCELLED/USER", "CANCELLED/USER");

    clock.advance(Duration.ofHours(24).plusSeconds(1));
    session = stepUp.verifiedLogin(sub);
    request().andExpect(status().isOk());
  }

  @Test
  void 방금_로그인한_세션이_아니면_요청도_완료도_할_수_없다() throws Exception {
    Session old = session;
    clock.advance(Duration.ofMinutes(11));
    expectError(request(), 403, "PASSKEY403_7");
    verify(mailClient, never()).send(any());

    session = stepUp.verifiedLogin(sub);
    request().andExpect(status().isOk());
    session = old;
    expectError(request(), 403, "PASSKEY403_7");

    clock.advance(Duration.ofHours(72));
    session = stepUp.verifiedLogin(sub);
    clock.advance(Duration.ofMinutes(11));
    expectError(complete(), 403, "PASSKEY403_7");
    assertThat(passkeys()).isEqualTo(1);
  }

  @Test
  void 메일을_보내지_못하면_요청을_남기지_않는다() throws Exception {
    willThrow(new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE))
        .given(mailClient)
        .send(any());

    expectError(request(), 503, "PASSKEY503_4");

    state().andExpect(jsonPath("$.result.status").value("NONE"));
    assertThat(notices()).isEmpty();
  }

  @Test
  void 기한이_지나면_요청이_사라지고_다시_요청할_수_있다() throws Exception {
    request().andExpect(status().isOk());

    clock.advance(Duration.ofHours(72).plusDays(7));
    session = stepUp.verifiedLogin(sub);
    state().andExpect(jsonPath("$.result.status").value("NONE"));
    expectError(complete(), 404, "PASSKEY404_2");
    request().andExpect(jsonPath("$.result.status").value("WAITING"));
    assertThat(closed()).containsExactly("CANCELLED/EXPIRED", "REQUESTED/null");
  }

  @Test
  void 결제사에서_카드를_지우지_못하면_패스키가_남고_다시_부르면_끝난다() throws Exception {
    registerCard("bln_reset_pg");
    request().andExpect(status().isOk());
    clock.advance(Duration.ofHours(72));
    session = stepUp.verifiedLogin(sub);
    willThrow(new GeneralException(PaymentErrorCode.PG_UNAVAILABLE))
        .given(paymentClient)
        .revokeBillingKey(any());

    complete().andExpect(status().is5xxServerError());
    assertThat(passkeys()).isEqualTo(1);
    state().andExpect(jsonPath("$.result.status").value("READY"));

    reset(paymentClient);
    complete().andExpect(status().isOk());
    assertThat(passkeys()).isZero();
  }

  @Test
  void 패스키가_없으면_요청할_수_없고_탈퇴하면_요청을_닫는다() throws Exception {
    request().andExpect(status().isOk());
    userService.withdraw(session.userId());
    assertThat(closed()).containsExactly("CANCELLED/WITHDRAWN");

    session = stepUp.verifiedLogin("reset-none-" + UUID.randomUUID());
    expectError(request(), 403, "PASSKEY403_1");
  }

  // ---------------------------------------------------------------- 마지막 패스키를 지운 뒤 첫 등록

  @Test
  void 마지막_패스키를_지우고_새로_등록하면_예전_카드와_결제_권한을_없애고_메일로_알린다() throws Exception {
    long cardId = registerCard("bln_last_ok");
    long mandateId = registerMandate(cardId);
    deleteEveryPasskey();
    assertThat(paymentMethodService.activeCardIds(session.userId())).containsExactly(cardId);

    // Google 계정만 있으면 누구나 여기까지 온다. 새 패스키로 예전 카드를 쓸 수 없어야 한다.
    session = stepUp.verifiedLogin(sub);
    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);

    assertThat(passkeys()).isEqualTo(1);
    assertThat(mandateStatus(mandateId)).isEqualTo("REVOKED");
    assertThat(paymentMethodService.activeCardIds(session.userId())).isEmpty();
    verify(paymentClient).revokeBillingKey(any());
    ArgumentCaptor<MailClientReqDTO.Mail> mail =
        ArgumentCaptor.forClass(MailClientReqDTO.Mail.class);
    verify(mailClient).send(mail.capture());
    assertThat(mail.getValue().to()).isEqualTo(sub + "@example.com");
    assertThat(mail.getValue().subject()).isEqualTo("[Trupass] 예전 카드를 지웠습니다");
    assertThat(mail.getValue().text())
        .contains("새 패스키를 등록하면", "결제 권한을 폐기합니다", "2026년 12월 1일 09:00", "비밀번호를 바꿔 주세요");
  }

  @Test
  void 결제사에서_예전_카드를_지우지_못하면_새_패스키를_만들지_않는다() throws Exception {
    long cardId = registerCard("bln_last_pg");
    deleteEveryPasskey();
    session = stepUp.verifiedLogin(sub);
    willThrow(new GeneralException(PaymentErrorCode.PG_UNAVAILABLE))
        .given(paymentClient)
        .revokeBillingKey(any());
    PasskeyTestAuthenticator phone = new PasskeyTestAuthenticator();

    String options =
        stepUp.registrationOptions(session, null).andReturn().getResponse().getContentAsString();
    expectError(stepUp.registrationVerify(session, phone.register(options)), 502, "PAYMENT502_1");
    assertThat(passkeys()).isZero();
    assertThat(paymentMethodService.activeCardIds(session.userId())).containsExactly(cardId);
    verify(mailClient, never()).send(any());

    reset(paymentClient);
    stepUp.registerPasskey(session, phone, null);
    assertThat(passkeys()).isEqualTo(1);
    assertThat(paymentMethodService.activeCardIds(session.userId())).isEmpty();
  }

  @Test
  void 카드를_지우는_사이_다른_등록이_끝나면_거절하고_카드를_지운_것은_메일로_알린다() throws Exception {
    registerCard("bln_last_late");
    deleteEveryPasskey();
    session = stepUp.verifiedLogin(sub);
    willAnswer(
            invocation -> {
              stepUp.seedPasskey(session.userId());
              return invocation.callRealMethod();
            })
        .given(paymentClient)
        .revokeBillingKey(any());

    String options =
        stepUp.registrationOptions(session, null).andReturn().getResponse().getContentAsString();
    expectError(
        stepUp.registrationVerify(session, new PasskeyTestAuthenticator().register(options)),
        400,
        "PASSKEY400_1");

    assertThat(passkeys()).as("최근 로그인으로는 첫 패스키만 만든다").isEqualTo(1);
    assertThat(paymentMethodService.activeCardIds(session.userId())).isEmpty();
    ArgumentCaptor<MailClientReqDTO.Mail> mail =
        ArgumentCaptor.forClass(MailClientReqDTO.Mail.class);
    verify(mailClient).send(mail.capture());
    assertThat(mail.getValue().subject()).isEqualTo("[Trupass] 예전 카드를 지웠습니다");
  }

  @Test
  void 먼저_끝난_등록_뒤에_새로_등록한_카드는_늦은_등록이_지우지_않는다() throws Exception {
    registerCard("bln_last_old");
    deleteEveryPasskey();
    session = stepUp.verifiedLogin(sub);
    String options =
        stepUp.registrationOptions(session, null).andReturn().getResponse().getContentAsString();

    AtomicReference<Future<List<Long>>> faster = new AtomicReference<>();
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      // 늦은 등록이 지울 카드를 고르기 직전에, 다른 탭에서 등록을 마치고 새 카드까지 등록한다.
      willAnswer(
              invocation -> {
                if (faster.get() == null) {
                  faster.set(pool.submit(() -> registerPasskeyAndCard("bln_last_new")));
                  waitBriefly(faster.get());
                }
                return invocation.callRealMethod();
              })
          .given(mandateRevokeService)
          .revokeActive(anyLong());

      stepUp.registrationVerify(session, new PasskeyTestAuthenticator().register(options));

      List<Long> newCards = faster.get().get(10, TimeUnit.SECONDS);
      assertThat(passkeys()).as("둘 중 하나만 등록된다").isEqualTo(1);
      assertThat(paymentMethodService.activeCardIds(session.userId()))
          .as("새 패스키로 등록한 카드만 남는다")
          .isEqualTo(newCards);
    }
  }

  @Test
  void 재확인한_뒤에_패스키가_모두_지워지면_새_패스키를_만들지_않는다() throws Exception {
    long cardId = registerCard("bln_step_up");
    String options =
        stepUp
            .registrationOptions(
                session, stepUp.tokenFor(session, StepUpAction.PASSKEY_REGISTER, null))
            .andReturn()
            .getResponse()
            .getContentAsString();
    // 저장해 둔 challenge는 패스키를 지울 때 버린다. 이미 꺼낸 뒤에 지워진 경우다.
    willAnswer(
            invocation -> {
              jdbc.update("DELETE FROM passkey_credentials WHERE user_id = ?", session.userId());
              return invocation.callRealMethod();
            })
        .given(webAuthnVerifier)
        .verifyRegistration(any(), any());

    expectError(
        stepUp.registrationVerify(session, new PasskeyTestAuthenticator().register(options)),
        400,
        "PASSKEY400_1");

    assertThat(passkeys()).isZero();
    assertThat(paymentMethodService.activeCardIds(session.userId())).containsExactly(cardId);
  }

  @Test
  void 메일을_보내지_못해도_등록은_끝난다() throws Exception {
    registerCard("bln_last_mail");
    deleteEveryPasskey();
    session = stepUp.verifiedLogin(sub);
    given(mailClient.send(any()))
        .willThrow(new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE));

    stepUp.registerPasskey(session, new PasskeyTestAuthenticator(), null);

    assertThat(passkeys()).isEqualTo(1);
    assertThat(paymentMethodService.activeCardIds(session.userId())).isEmpty();
  }

  @Test
  void 카드가_없는_첫_등록과_재확인한_추가_등록은_카드를_건드리지_않는다() throws Exception {
    // setUp에서 카드 없이 첫 패스키를 등록했다.
    verify(paymentClient, never()).revokeBillingKey(any());
    long cardId = registerCard("bln_second");
    long mandateId = registerMandate(cardId);

    stepUp.registerPasskey(
        session,
        new PasskeyTestAuthenticator(),
        stepUp.tokenFor(session, StepUpAction.PASSKEY_REGISTER, null));

    assertThat(passkeys()).isEqualTo(2);
    assertThat(mandateStatus(mandateId)).isEqualTo("ACTIVE");
    assertThat(paymentMethodService.activeCardIds(session.userId())).containsExactly(cardId);
    verify(paymentClient, never()).revokeBillingKey(any());
    verify(mailClient, never()).send(any());
  }

  /** 첫 패스키를 등록하고, 되면 새 카드도 등록한다. 등록한 카드를 돌려준다. */
  private List<Long> registerPasskeyAndCard(String authKey) throws Exception {
    String options =
        stepUp.registrationOptions(session, null).andReturn().getResponse().getContentAsString();
    int result =
        stepUp
            .registrationVerify(session, new PasskeyTestAuthenticator().register(options))
            .andReturn()
            .getResponse()
            .getStatus();
    return result == 201 ? List.of(registerCard(authKey)) : List.of();
  }

  /** 끝나기를 잠깐만 기다린다. 앞선 요청의 잠금에 막혀 있으면 그대로 두고 넘어간다. */
  private static void waitBriefly(Future<?> future) throws Exception {
    try {
      future.get(1, TimeUnit.SECONDS);
    } catch (TimeoutException e) {
      // 잠금에 막혔다.
    }
  }

  private void deleteEveryPasskey() throws Exception {
    for (Long passkeyId :
        jdbc.queryForList(
            "SELECT id FROM passkey_credentials WHERE user_id = ?", Long.class, session.userId())) {
      mockMvc
          .perform(
              delete("/passkeys/" + passkeyId)
                  .header("Authorization", session.bearer())
                  .header(
                      StepUpTestSupport.HEADER,
                      stepUp.tokenFor(
                          session, StepUpAction.PASSKEY_DELETE, String.valueOf(passkeyId))))
          .andExpect(status().isOk());
    }
    assertThat(passkeys()).isZero();
  }

  private ResultActions state() throws Exception {
    return mockMvc.perform(get("/passkeys/reset").header("Authorization", session.bearer()));
  }

  private ResultActions request() throws Exception {
    return mockMvc.perform(post("/passkeys/reset").header("Authorization", session.bearer()));
  }

  private ResultActions cancel() throws Exception {
    return mockMvc.perform(delete("/passkeys/reset").header("Authorization", session.bearer()));
  }

  private ResultActions complete() throws Exception {
    return mockMvc.perform(
        post("/passkeys/reset/complete").header("Authorization", session.bearer()));
  }

  private static void expectError(ResultActions result, int httpStatus, String code)
      throws Exception {
    result.andExpect(status().is(httpStatus)).andExpect(jsonPath("$.code").value(code));
  }

  private int passkeys() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM passkey_credentials WHERE user_id = ?",
        Integer.class,
        session.userId());
  }

  private String mandateStatus(long mandateId) {
    return jdbc.queryForObject("SELECT status FROM mandates WHERE id = ?", String.class, mandateId);
  }

  private List<String> notices() {
    return jdbc.queryForList(
        "SELECT notification_type FROM notifications WHERE user_id = ? ORDER BY id",
        String.class,
        session.userId());
  }

  private List<String> closed() {
    return jdbc.queryForList(
        "SELECT status || '/' || coalesce(close_reason, 'null') FROM passkey_resets"
            + " WHERE user_id = ? ORDER BY id",
        String.class,
        session.userId());
  }

  private long registerCard(String authKey) {
    String customerKey = paymentMethodService.customerKey(session.userId());
    return paymentMethodService
        .register(session.userId(), new PaymentMethodReqDTO.Register(authKey, customerKey))
        .paymentMethodId();
  }

  private long registerMandate(long cardId) throws Exception {
    String options =
        mockMvc
            .perform(
                post("/mandates/signing-options")
                    .header("Authorization", session.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"paymentMethodId\":"
                            + cardId
                            + ",\"perPaymentLimit\":300000,\"monthlyLimit\":1000000"
                            + ",\"allowFlight\":true,\"allowStay\":true,\"allowExperience\":false"
                            + ",\"termType\":\"ONE_YEAR\",\"approvalMode\":\"PASSKEY_EVERY_PAYMENT\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String registered =
        mockMvc
            .perform(
                post("/mandates")
                    .header("Authorization", session.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"signingRequestId\":\""
                            + JsonPath.read(options, "$.result.signingRequestId")
                            + "\",\"credential\":"
                            + device.assertWith(options)
                            + "}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return ((Number) JsonPath.read(registered, "$.result.mandateId")).longValue();
  }

  private static Path tempDir() {
    try {
      return Files.createTempDirectory("trupass-audit-");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
