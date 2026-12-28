package com.trupass.core.support;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.domain.passkey.service.StepUpTokenStore;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 패스키 재확인이 걸린 요청을 테스트에서 보내기 위한 도우미. 테스트 클래스에 {@code @Import(StepUpTestSupport.class)}를 붙여 주입받는다.
 * 테스트 클래스에는 {@code @AutoConfigureMockMvc}와 {@code @MockitoBean GoogleAuthClient}가 있어야 한다.
 *
 * <ul>
 *   <li>{@link #tokenFor}: 패스키 서명 과정을 건너뛰고 재확인 토큰을 바로 발급한다. 재확인 자체가 관심사가 아닌 테스트(탈퇴 · 결제수단)에서 쓴다.
 *   <li>{@link #verifiedLogin}: "검증된 최근 로그인"이 되는 Google 로그인을 한다(방금 발급된 ID 토큰을 처음 제출).
 *   <li>{@link #registerPasskey} · {@link #stepUp}: 가짜 인증기({@link PasskeyTestAuthenticator})로 실제 등록
 *       · 재확인 API를 끝까지 탄다. 패스키 흐름 자체를 보는 테스트에서 쓴다.
 * </ul>
 */
@TestComponent
public class StepUpTestSupport {
  /** 재확인 토큰을 싣는 요청 헤더 이름. */
  public static final String HEADER = StepUpService.HEADER;

  private final MockMvc mockMvc;
  private final GoogleAuthClient googleAuthClient;
  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final StepUpTokenStore stepUpTokenStore;
  private final Clock clock;

  public StepUpTestSupport(
      MockMvc mockMvc,
      GoogleAuthClient googleAuthClient,
      PasskeyCredentialRepository passkeyCredentialRepository,
      StepUpTokenStore stepUpTokenStore,
      Clock clock) {
    this.mockMvc = mockMvc;
    this.googleAuthClient = googleAuthClient;
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.stepUpTokenStore = stepUpTokenStore;
    this.clock = clock;
  }

  /**
   * 로그인 한 번으로 생긴 세션.
   *
   * @param authTime 세션 시작 시각(access token의 {@code auth_time}, epoch 초)
   * @param sessionId 세션 식별자(access token의 {@code sid}). 로그인마다 다르다
   */
  public record Session(
      Long userId, String accessToken, String refreshToken, long authTime, String sessionId) {
    /** {@code Authorization} 헤더 값. */
    public String bearer() {
      return "Bearer " + accessToken;
    }
  }

  /**
   * 이 요청 한 번에 쓸 재확인 토큰({@code X-Step-Up-Token} 헤더 값). 사용자에게 패스키가 없으면 가짜 패스키 행을 하나 넣고, 있으면 가장 먼저 등록한
   * 패스키로 재확인한 것으로 친다. 토큰은 한 번만 쓸 수 있으므로 요청마다 새로 받는다.
   *
   * @param sessionId 요청에 쓸 access token의 {@code sid}
   * @param targetId 동작 대상의 id. 대상이 없는 동작이면 null
   */
  public String tokenFor(
      Long userId, String sessionId, StepUpAction action, @Nullable String targetId) {
    List<PasskeyCredential> passkeys =
        passkeyCredentialRepository.findAllByUserIdOrderByIdAsc(userId);
    PasskeyCredential passkey =
        passkeys.isEmpty()
            ? passkeyCredentialRepository.save(dummyPasskey(userId))
            : passkeys.get(0);
    return stepUpTokenStore.issue(
        new StepUpTokenStore.Grant(userId, action, targetId, sessionId, passkey.getId()));
  }

  /** {@link #tokenFor(Long, String, StepUpAction, String)}와 같다. */
  public String tokenFor(Session session, StepUpAction action, @Nullable String targetId) {
    return tokenFor(session.userId(), session.sessionId(), action, targetId);
  }

  /** {@link #tokenFor(Long, String, StepUpAction, String)}와 같다. 사용자와 세션은 access token에서 읽는다. */
  public String tokenFor(String accessToken, StepUpAction action, @Nullable String targetId) {
    return tokenFor(userIdOf(accessToken), sessionIdOf(accessToken), action, targetId);
  }

  /**
   * 서명 검증에는 쓸 수 없는 자리 채우기용 패스키 행을 넣고 passkeyId를 돌려준다. "패스키가 있는 사용자"라는 상태만 필요하고 Redis를 쓸 수 없는 테스트에서
   * 쓴다.
   */
  public long seedPasskey(Long userId) {
    return passkeyCredentialRepository.save(dummyPasskey(userId)).getId();
  }

  /** "검증된 최근 로그인"이 되는 로그인. ID 토큰의 발급 시각은 지금이고 토큰 식별자는 매번 새 값이다. */
  public Session verifiedLogin(String sub) throws Exception {
    return login(
        new GoogleAuthClientResDTO.IdToken(
            sub,
            sub + "@example.com",
            true,
            "여행자",
            null,
            clock.instant(),
            UUID.randomUUID().toString()));
  }

  /** Google 검증이 이 클레임을 돌려주는 것으로 하고 {@code POST /auth/google}을 부른다. ID 토큰 문자열로는 {@code sub}를 보낸다. */
  public Session login(GoogleAuthClientResDTO.IdToken idToken) throws Exception {
    given(googleAuthClient.verifyIdToken(idToken.sub())).willReturn(idToken);
    String body =
        mockMvc
            .perform(
                post("/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"idToken\":\"" + idToken.sub() + "\"}"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return sessionOf(body);
  }

  /** {@code POST /passkeys/registration/options}. 재확인 토큰이 없으면 헤더를 붙이지 않는다. */
  public ResultActions registrationOptions(Session session, @Nullable String stepUpToken)
      throws Exception {
    MockHttpServletRequestBuilder request =
        post("/passkeys/registration/options").header("Authorization", session.bearer());
    if (stepUpToken != null) {
      request.header(HEADER, stepUpToken);
    }
    return mockMvc.perform(request);
  }

  /** {@code POST /passkeys/registration/verify}. 인증기가 돌려준 credential JSON을 그대로 싣는다. */
  public ResultActions registrationVerify(Session session, String credentialJson) throws Exception {
    return mockMvc.perform(
        post("/passkeys/registration/verify")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"credential\":" + credentialJson + "}"));
  }

  /**
   * 이 기기로 패스키를 등록하고 passkeyId를 돌려준다. 첫 패스키면 검증된 최근 로그인 세션이어야 하고, 두 번째부터는 {@code PASSKEY_REGISTER}
   * 재확인 토큰을 넘겨야 한다.
   */
  public long registerPasskey(
      Session session, PasskeyTestAuthenticator device, @Nullable String stepUpToken)
      throws Exception {
    String options =
        registrationOptions(session, stepUpToken)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String registered =
        registrationVerify(session, device.register(options))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return ((Number) JsonPath.read(registered, "$.result.passkeyId")).longValue();
  }

  /** {@link #registrationVerify(Session, String)}에 기기 이름을 더해 보낸다. */
  public ResultActions registrationVerify(Session session, String credentialJson, String deviceName)
      throws Exception {
    return mockMvc.perform(
        post("/passkeys/registration/verify")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"credential\":" + credentialJson + ",\"deviceName\":\"" + deviceName + "\"}"));
  }

  /** {@code POST /step-up/options}. */
  public ResultActions stepUpOptions(
      Session session, StepUpAction action, @Nullable String targetId) throws Exception {
    String target = targetId == null ? "" : ",\"targetId\":\"" + targetId + "\"";
    return mockMvc.perform(
        post("/step-up/options")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"action\":\"" + action.name() + "\"" + target + "}"));
  }

  /** {@code POST /step-up/verify}. 인증기가 돌려준 credential JSON을 그대로 싣는다. */
  public ResultActions stepUpVerify(Session session, String credentialJson) throws Exception {
    return mockMvc.perform(
        post("/step-up/verify")
            .header("Authorization", session.bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"credential\":" + credentialJson + "}"));
  }

  /** 이 기기의 패스키로 재확인을 끝까지 하고 재확인 토큰을 돌려준다(options → 서명 → verify). */
  public String stepUp(
      Session session,
      PasskeyTestAuthenticator device,
      StepUpAction action,
      @Nullable String targetId)
      throws Exception {
    String options =
        stepUpOptions(session, action, targetId)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String verified =
        stepUpVerify(session, device.assertWith(options))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(verified, "$.result.stepUpToken");
  }

  /** {@code POST /auth/google} 응답 본문에서 세션을 읽는다. */
  public static Session sessionOf(String loginResponse) {
    String accessToken = JsonPath.read(loginResponse, "$.result.tokens.accessToken");
    String refreshToken = JsonPath.read(loginResponse, "$.result.tokens.refreshToken");
    return new Session(
        userIdOf(accessToken),
        accessToken,
        refreshToken,
        authTimeOf(accessToken),
        sessionIdOf(accessToken));
  }

  /** access token의 세션 식별자({@code sid}). 서명은 보지 않고 claim만 읽는다. */
  public static String sessionIdOf(String accessToken) {
    return JsonPath.read(claims(accessToken), "$.sid");
  }

  /** access token의 {@code auth_time}(epoch 초). 서명은 보지 않고 claim만 읽는다. */
  public static long authTimeOf(String accessToken) {
    return ((Number) JsonPath.read(claims(accessToken), "$.auth_time")).longValue();
  }

  /** access token의 사용자 id({@code sub}). */
  public static Long userIdOf(String accessToken) {
    return Long.valueOf(JsonPath.<String>read(claims(accessToken), "$.sub"));
  }

  private static String claims(String accessToken) {
    return new String(
        Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]), StandardCharsets.UTF_8);
  }

  /** 서명 검증에는 쓸 수 없는 자리 채우기용 패스키. 재확인 토큰이 가리킬 행이 필요해서 넣는다. */
  private PasskeyCredential dummyPasskey(Long userId) {
    return new PasskeyCredential(
        userId,
        "test-credential-" + UUID.randomUUID(),
        "dGVzdC11c2VyLWhhbmRsZQ",
        "AAAA",
        0,
        true,
        false,
        false,
        List.of(),
        null,
        clock.instant());
  }
}
