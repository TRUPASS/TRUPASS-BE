package com.trupass.core.domain.traveler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.traveler.dto.TravelerReqDTO;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 여행자 등록 · 목록 · 수정 · 여권 · 삭제 · 탈퇴. Google 검증만 가짜로 바꾸고 실제 DB를 쓴다. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class})
class TravelerFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired TransactionTemplate tx;
  @Autowired TravelerService travelerService;
  @Autowired UserService userService;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void 등록하면_201이고_여권번호는_암호화해_저장하고_끝_4자리만_준다() throws Exception {
    Login login = login("sub-traveler-create");

    create(
            login.accessToken(),
            traveler(
                true, " hong ", " gil  dong ", "1994-03-22", passport("m12345678", "2032-05-31")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.code").value("COMMON201"))
        .andExpect(jsonPath("$.result.travelerId").isNumber())
        .andExpect(jsonPath("$.result.self").value(true))
        .andExpect(jsonPath("$.result.nameKo").value("홍길동"))
        .andExpect(jsonPath("$.result.familyName").value("HONG"))
        .andExpect(jsonPath("$.result.givenName").value("GIL DONG"))
        .andExpect(jsonPath("$.result.birthDate").value("1994-03-22"))
        .andExpect(jsonPath("$.result.gender").value("FEMALE"))
        .andExpect(jsonPath("$.result.nationality").value("KR"))
        .andExpect(jsonPath("$.result.passport.numberMasked").value("*****5678"))
        .andExpect(jsonPath("$.result.passport.expiresOn").value("2032-05-31"))
        .andExpect(jsonPath("$.result.passport.issuingCountry").value("KR"))
        .andExpect(jsonPath("$.result.passport.number").doesNotExist());

    String stored =
        jdbc.queryForObject(
            "SELECT passport_number FROM travelers WHERE user_id = ?",
            String.class,
            login.userId());
    assertThat(stored).startsWith("v1:").doesNotContain("M12345678");
  }

  @Test
  void 여권_없이_등록할_수_있고_목록은_본인_먼저_나머지는_등록_순이다() throws Exception {
    Login login = login("sub-traveler-list");
    list(login.accessToken())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.maxCount").value(10))
        .andExpect(jsonPath("$.result.travelers.length()").value(0));

    create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.result.passport").value((Object) null));
    create(login.accessToken(), traveler(false, "LEE", "JIWOO", "2015-01-01", null))
        .andExpect(status().isCreated());
    create(login.accessToken(), traveler(true, "HONG", "GILDONG", "1994-03-22", null))
        .andExpect(status().isCreated());

    list(login.accessToken())
        .andExpect(jsonPath("$.result.travelers.length()").value(3))
        .andExpect(jsonPath("$.result.travelers[0].familyName").value("HONG"))
        .andExpect(jsonPath("$.result.travelers[0].self").value(true))
        .andExpect(jsonPath("$.result.travelers[1].familyName").value("KIM"))
        .andExpect(jsonPath("$.result.travelers[2].familyName").value("LEE"));
  }

  @Test
  void 본인은_한_명만_둘_수_있다() throws Exception {
    Login login = login("sub-traveler-self");
    long self =
        travelerId(
            create(login.accessToken(), traveler(true, "HONG", "GILDONG", "1994-03-22", null)));
    long companion =
        travelerId(
            create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null)));

    create(login.accessToken(), traveler(true, "PARK", "SEOYEON", "1990-01-01", null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TRAVELER409_1"));
    update(login.accessToken(), companion, profile(true, "KIM", "MINSU", "1993-07-09"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TRAVELER409_1"));

    // 본인을 고칠 때는 자기 자신과 겹치지 않는다
    update(login.accessToken(), self, profile(true, "HONG", "GILDONG", "1994-03-23"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.birthDate").value("1994-03-23"));
    // 기존 본인을 내리면 다른 사람을 본인으로 올릴 수 있다
    update(login.accessToken(), self, profile(false, "HONG", "GILDONG", "1994-03-23"))
        .andExpect(status().isOk());
    update(login.accessToken(), companion, profile(true, "KIM", "MINSU", "1993-07-09"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.self").value(true));
  }

  @Test
  void 기본_정보를_고쳐도_여권은_그대로고_여권은_따로_바꾸고_지운다() throws Exception {
    Login login = login("sub-traveler-passport");
    long id =
        travelerId(
            create(
                login.accessToken(),
                traveler(
                    true, "HONG", "GILDONG", "1994-03-22", passport("M12345678", "2032-05-31"))));

    update(login.accessToken(), id, profile(true, "HONG", "GILSOON", "1994-03-22"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.givenName").value("GILSOON"))
        .andExpect(jsonPath("$.result.passport.numberMasked").value("*****5678"));

    putPassport(login.accessToken(), id, passport("m98765432", "2035-01-31"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passport.numberMasked").value("*****5432"))
        .andExpect(jsonPath("$.result.passport.expiresOn").value("2035-01-31"));

    deletePassport(login.accessToken(), id)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passport").value((Object) null));
    // 이미 없어도 성공한다
    deletePassport(login.accessToken(), id).andExpect(status().isOk());

    Integer remaining =
        jdbc.queryForObject(
            "SELECT count(*) FROM travelers WHERE id = ? AND passport_number IS NULL"
                + " AND passport_expires_on IS NULL AND passport_issuing_country IS NULL",
            Integer.class,
            id);
    assertThat(remaining).isEqualTo(1);
  }

  @Test
  void 생년월일이_범위_밖이거나_여권이_만료됐으면_400() throws Exception {
    Login login = login("sub-traveler-dates");
    LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);

    create(
            login.accessToken(),
            traveler(false, "HONG", "GILDONG", today.plusDays(1).toString(), null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TRAVELER400_1"));
    create(login.accessToken(), traveler(false, "HONG", "GILDONG", "1899-12-31", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TRAVELER400_1"));
    create(
            login.accessToken(),
            traveler(
                false,
                "HONG",
                "GILDONG",
                "1994-03-22",
                passport("M12345678", today.minusDays(1).toString())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TRAVELER400_2"));

    // 만료일 당일까지는 유효하다
    long id =
        travelerId(
            create(
                login.accessToken(),
                traveler(
                    false,
                    "HONG",
                    "GILDONG",
                    "1994-03-22",
                    passport("M12345678", today.toString()))));
    putPassport(login.accessToken(), id, passport("M12345678", today.minusDays(1).toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TRAVELER400_2"));
  }

  @Test
  void 칸이_틀리면_COMMON400_1이고_칸별_메시지를_준다() throws Exception {
    Login login = login("sub-traveler-invalid");

    create(login.accessToken(), traveler(false, "홍", "GILDONG", "1994-03-22", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$.result.familyName").isString());
    create(
            login.accessToken(),
            traveler(false, "HONG", "GILDONG", "1994-03-22", passport("M1-23", "2032-05-31")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$['result']['passport.number']").isString());
  }

  @Test
  void 남의_여행자는_없는_것으로_보고_404() throws Exception {
    Login owner = login("sub-traveler-owner");
    Login other = login("sub-traveler-other");
    long id =
        travelerId(
            create(
                owner.accessToken(),
                traveler(
                    true, "HONG", "GILDONG", "1994-03-22", passport("M12345678", "2032-05-31"))));

    update(other.accessToken(), id, profile(false, "HACK", "ER", "1990-01-01"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRAVELER404_1"));
    putPassport(other.accessToken(), id, passport("X99999999", "2032-05-31"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRAVELER404_1"));
    deletePassport(other.accessToken(), id)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRAVELER404_1"));
    deleteTraveler(other.accessToken(), id)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRAVELER404_1"));
    list(other.accessToken()).andExpect(jsonPath("$.result.travelers.length()").value(0));

    list(owner.accessToken())
        .andExpect(jsonPath("$.result.travelers[0].familyName").value("HONG"))
        .andExpect(jsonPath("$.result.travelers[0].passport.numberMasked").value("*****5678"));
  }

  @Test
  void 삭제하면_목록에서_빠지고_다시_지우면_404() throws Exception {
    Login login = login("sub-traveler-delete");
    long id =
        travelerId(
            create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null)));

    deleteTraveler(login.accessToken(), id)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.isSuccess").value(true));
    list(login.accessToken()).andExpect(jsonPath("$.result.travelers.length()").value(0));
    deleteTraveler(login.accessToken(), id)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TRAVELER404_1"));
  }

  @Test
  void 최대_인원을_채우면_409() throws Exception {
    Login login = login("sub-traveler-limit");
    for (int i = 0; i < 10; i++) {
      create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null))
          .andExpect(status().isCreated());
    }

    create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TRAVELER409_2"));
  }

  @Test
  void 탈퇴하면_여행자를_모두_지운다() throws Exception {
    Login login = login("sub-traveler-withdraw");
    create(
            login.accessToken(),
            traveler(true, "HONG", "GILDONG", "1994-03-22", passport("M12345678", "2032-05-31")))
        .andExpect(status().isCreated());
    create(login.accessToken(), traveler(false, "KIM", "MINSU", "1993-07-09", null))
        .andExpect(status().isCreated());

    mockMvc
        .perform(
            delete("/users/me")
                .header("Authorization", "Bearer " + login.accessToken())
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(login.accessToken(), StepUpAction.USER_WITHDRAW, null)))
        .andExpect(status().isOk());

    Integer remaining =
        jdbc.queryForObject(
            "SELECT count(*) FROM travelers WHERE user_id = ?", Integer.class, login.userId());
    assertThat(remaining).isZero();
  }

  @BeforeEach
  void resetClock() {
    // 서비스와 테스트가 같은 고정 시계로 오늘 날짜를 구한다(자정을 넘겨도 어긋나지 않게).
    clock.set(ClockOverride.T0);
  }

  @Test
  void 등록이_회원_행을_잡고_있으면_탈퇴는_기다렸다가_새_여행자까지_지운다() throws Exception {
    Login login = login("sub-traveler-race-create");
    CountDownLatch created = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> creating =
          pool.submit(() ->
              tx.executeWithoutResult(status -> {
                travelerService.create(login.userId(), companionRequest());
                created.countDown();
                awaitQuietly(release);
              }));
      assertThat(created.await(10, TimeUnit.SECONDS)).isTrue();

      Future<?> withdrawing = pool.submit(() -> userService.withdraw(login.userId()));
      // 등록 트랜잭션이 회원 행을 잡고 있어 탈퇴는 커밋을 기다린다
      assertThatThrownBy(() -> withdrawing.get(500, TimeUnit.MILLISECONDS))
          .isInstanceOf(TimeoutException.class);

      release.countDown();
      creating.get(10, TimeUnit.SECONDS);
      withdrawing.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    Integer remaining =
        jdbc.queryForObject(
            "SELECT count(*) FROM travelers WHERE user_id = ?", Integer.class, login.userId());
    assertThat(remaining).isZero();
  }

  @Test
  void 탈퇴가_회원_행을_잡고_있으면_등록은_기다렸다가_USER401_1로_거절된다() throws Exception {
    Login login = login("sub-traveler-race-withdraw");
    CountDownLatch withdrew = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> withdrawing =
          pool.submit(() ->
              tx.executeWithoutResult(status -> {
                userService.withdraw(login.userId());
                withdrew.countDown();
                awaitQuietly(release);
              }));
      assertThat(withdrew.await(10, TimeUnit.SECONDS)).isTrue();

      Future<?> creating =
          pool.submit(() -> travelerService.create(login.userId(), companionRequest()));
      // 탈퇴 트랜잭션이 회원 행을 잡고 있어 등록은 커밋을 기다린다
      assertThatThrownBy(() -> creating.get(500, TimeUnit.MILLISECONDS))
          .isInstanceOf(TimeoutException.class);

      release.countDown();
      withdrawing.get(10, TimeUnit.SECONDS);
      assertThatThrownBy(() -> creating.get(10, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .cause()
          .isInstanceOf(GeneralException.class)
          .extracting(e -> ((GeneralException) e).getErrorCode().getCode())
          .isEqualTo("USER401_1");
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    Integer remaining =
        jdbc.queryForObject(
            "SELECT count(*) FROM travelers WHERE user_id = ?", Integer.class, login.userId());
    assertThat(remaining).isZero();
  }

  @Test
  void 로그인하지_않으면_401() throws Exception {
    mockMvc
        .perform(get("/travelers"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401"));
  }

  /** FE는 /v3/api-docs로 타입을 만든다. 로그인 사용자 ID가 파라미터로 새거나 스키마 이름이 다른 도메인과 겹치면 FE 타입이 틀어진다. */
  @Test
  void OpenAPI_스펙이_FE_타입_생성에_맞다() throws Exception {
    String spec =
        mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    DocumentContext doc =
        JsonPath.using(Configuration.defaultConfiguration().addOptions(Option.SUPPRESS_EXCEPTIONS))
            .parse(spec);

    List<String> listParams = doc.read("$.paths['/travelers'].get.parameters[*].name");
    List<String> updateParams =
        doc.read("$.paths['/travelers/{travelerId}'].put.parameters[*].name");
    assertThat(listParams).doesNotContain("userId");
    assertThat(updateParams).containsExactly("travelerId");

    List<String> createRequired = doc.read("$.components.schemas.CreateTraveler.required");
    assertThat(createRequired)
        .containsExactlyInAnyOrder("familyName", "givenName", "birthDate", "gender", "nationality");
    List<String> updateRequired = doc.read("$.components.schemas.UpdateTraveler.required");
    assertThat(updateRequired)
        .containsExactlyInAnyOrder("familyName", "givenName", "birthDate", "gender", "nationality");
    List<String> passportRequired = doc.read("$.components.schemas.TravelerPassport.required");
    assertThat(passportRequired).containsExactlyInAnyOrder("number", "expiresOn", "issuingCountry");
    Map<String, Object> passportInfo = doc.read("$.components.schemas.PassportInfo.properties");
    assertThat(passportInfo).containsOnlyKeys("numberMasked", "expiresOn", "issuingCountry");
    Map<String, Object> travelerInfo = doc.read("$.components.schemas.TravelerInfo.properties");
    assertThat(travelerInfo)
        .containsKeys("travelerId", "self", "passport")
        .doesNotContainKey("userId");
  }

  private ResultActions list(String accessToken) throws Exception {
    return mockMvc.perform(get("/travelers").header("Authorization", "Bearer " + accessToken));
  }

  private ResultActions create(String accessToken, String body) throws Exception {
    return mockMvc.perform(
        post("/travelers")
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions update(String accessToken, long travelerId, String body) throws Exception {
    return mockMvc.perform(
        put("/travelers/{id}", travelerId)
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions putPassport(String accessToken, long travelerId, String body)
      throws Exception {
    return mockMvc.perform(
        put("/travelers/{id}/passport", travelerId)
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions deletePassport(String accessToken, long travelerId) throws Exception {
    return mockMvc.perform(
        delete("/travelers/{id}/passport", travelerId)
            .header("Authorization", "Bearer " + accessToken));
  }

  private ResultActions deleteTraveler(String accessToken, long travelerId) throws Exception {
    return mockMvc.perform(
        delete("/travelers/{id}", travelerId).header("Authorization", "Bearer " + accessToken));
  }

  private static long travelerId(ResultActions created) throws Exception {
    String body =
        created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    Number id = JsonPath.read(body, "$.result.travelerId");
    return id.longValue();
  }

  /** 등록 요청 본문. passport는 {@link #passport}가 만든 JSON이거나 null. */
  private static String traveler(
      boolean self, String familyName, String givenName, String birthDate, String passport) {
    return """
    {"self":%s,"nameKo":"홍길동","familyName":"%s","givenName":"%s","birthDate":"%s",
     "gender":"FEMALE","nationality":"kr","passport":%s}
    """
        .formatted(self, familyName, givenName, birthDate, passport);
  }

  /** 기본 정보 수정 요청 본문. */
  private static String profile(
      boolean self, String familyName, String givenName, String birthDate) {
    return """
    {"self":%s,"familyName":"%s","givenName":"%s","birthDate":"%s",
     "gender":"MALE","nationality":"KR"}
    """
        .formatted(self, familyName, givenName, birthDate);
  }

  private static String passport(String number, String expiresOn) {
    return """
    {"number":"%s","expiresOn":"%s","issuingCountry":"kr"}\
    """
        .formatted(number, expiresOn);
  }

  private static TravelerReqDTO.CreateTraveler companionRequest() {
    return new TravelerReqDTO.CreateTraveler(
        false, null, "KIM", "MINSU", LocalDate.of(1993, 7, 9), TravelerGender.MALE, "KR", null);
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private Login login(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    String body =
        mockMvc
            .perform(
                post("/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"idToken\":\"" + sub + "\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Number userId = JsonPath.read(body, "$.result.user.userId");
    return new Login(userId.longValue(), JsonPath.read(body, "$.result.tokens.accessToken"));
  }

  private record Login(Long userId, String accessToken) {}
}
