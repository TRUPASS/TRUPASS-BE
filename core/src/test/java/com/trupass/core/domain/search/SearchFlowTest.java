package com.trupass.core.domain.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.service.StaleSearchCleaner;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.dto.AgentClientReqDTO;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import com.trupass.core.global.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * FE 흐름 그대로: 로그인 → 검색 시작 → 진행 상태 폴링 → 요청 표 · 후보 · 조합 → 조합 변경. AI · Duffel · LiteAPI만 가짜로 바꾸고 실제 DB
 * · Redis를 쓴다.
 */
@SpringBootTest(properties = "trupass.search.daily-limit=3")
@AutoConfigureMockMvc
@Testcontainers
class SearchFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final long BUDGET = 1_000_000L;
  private static final String START =
      """
      {"flightSentence":"다음 달 오사카 2박 3일, 2명, 100만 원",
       "staySentence":"역 근처 조식 포함",
       "experienceSentence":""}
      """;

  @Autowired MockMvc mockMvc;
  @Autowired StaleSearchCleaner staleSearchCleaner;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean AgentClient agentClient;
  @MockitoBean FlightSearchClient flightSearchClient;
  @MockitoBean StaySearchClient staySearchClient;

  /** 문장 해석을 붙잡아 두는 테스트용. 끝날 때 꼭 풀어서 뒤에서 도는 검색이 남지 않게 한다. */
  private final CountDownLatch planGate = new CountDownLatch(1);

  @BeforeEach
  void stubSearch() {
    given(agentClient.plan(any())).willReturn(plan());
    // 가짜 Duffel은 요청한 출발일의 편만 준다. 앞뒤 날짜로 넓혀 찾으면 빈 결과다.
    List<SearchClientResDTO.FlightOffer> flights =
        List.of(flight("NH", "NH862", 420_000), flight("KE", "KE703", 380_000));
    given(flightSearchClient.search(any()))
        .willAnswer(invocation -> {
          SearchClientReqDTO.Flight request = invocation.getArgument(0);
          return flights.stream()
              .filter(offer ->
                  offer
                      .slices()
                      .getFirst()
                      .departingAt()
                      .toLocalDate()
                      .equals(request.departureDate()))
              .toList();
        });
    given(staySearchClient.search(any()))
        .willReturn(
            List.of(
                stay("lp1", 300_000, "BI", "Breakfast Included"),
                stay("lp2", 250_000, "RO", "Room Only")));
    // AI는 받은 후보 중 첫 항공 · 첫 숙소를 고른다
    given(agentClient.recommend(any()))
        .willAnswer(invocation -> {
          AgentClientReqDTO.Recommend request = invocation.getArgument(0);
          return new AgentClientResDTO.Recommend(
              "오사카 2박 조합입니다.",
              List.of(
                  new AgentClientResDTO.Option(
                      request.flights().getFirst().key(),
                      request.stays().getFirst().key(),
                      "가성비 조합",
                      "가장 싼 항공과 숙소입니다.")),
              true,
              100,
              20);
        });
  }

  @AfterEach
  void releasePlan() {
    planGate.countDown();
  }

  @Test
  void 검색을_시작하면_뒤에서_돌고_끝나면_요청_표_후보_조합을_볼_수_있다() throws Exception {
    String token = accessToken("sub-search-flow");

    String started =
        start(token, START)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.versionNo").value(1))
            .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.result.progressStep").value("PARSING"))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long searchId = ((Number) JsonPath.read(started, "$.result.searchId")).longValue();

    DocumentContext progress = awaitFinished(token, searchId);
    assertThat(progress.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    assertThat(progress.read("$.result.originCity", String.class)).isEqualTo("서울");
    assertThat(progress.read("$.result.destinationCity", String.class)).isEqualTo("오사카");
    assertThat(progress.read("$.result.destinationCountry", String.class)).isEqualTo("일본");
    assertThat(progress.read("$.result.destinationCountryCode", String.class)).isEqualTo("JP");
    assertThat(progress.read("$.result.adultCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.nights", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.flightOfferCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.stayOfferCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.providerNames", List.class).isEmpty()).isTrue();
    assertThat(progress.read("$.result.failureCode", String.class)).isNull();
    assertThat(progress.read("$.result.experienceSentence", String.class)).isEmpty();

    version(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.latest").value(true))
        .andExpect(jsonPath("$.result.status").value("COMPLETED"))
        .andExpect(jsonPath("$.result.budgetAmount").value(BUDGET))
        .andExpect(jsonPath("$.result.conditions[0].label").value("구간"))
        .andExpect(jsonPath("$.result.conditions[0].value").value("인천, 김포 → 오사카 (간사이, 이타미)"))
        .andExpect(jsonPath("$.result.conditions[*].label").value(hasItem("예산")));

    // 후보는 원화 가격이 싼 순서
    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.status").value("COMPLETED"))
            .andExpect(jsonPath("$.result.summary").value("오사카 2박 조합입니다."))
            .andExpect(jsonPath("$.result.currency").value("KRW"))
            .andExpect(jsonPath("$.result.dataNotice").isNotEmpty())
            .andExpect(jsonPath("$.result.options.length()").value(1))
            .andExpect(jsonPath("$.result.options[0].rank").value(1))
            .andExpect(
                jsonPath("$.result.flights[*].priceAmount").value(contains(380_000, 420_000)))
            .andExpect(jsonPath("$.result.flights[0].outbound.flightNo").value("KE 703"))
            .andExpect(jsonPath("$.result.stays[*].priceAmount").value(contains(250_000, 300_000)))
            .andExpect(jsonPath("$.result.stays[1].breakfastIncluded").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long optionFlightId = id(offers, "$.result.options[0].flightOfferId");
    long optionStayId = id(offers, "$.result.options[0].stayOfferId");
    long optionTotal = id(offers, "$.result.options[0].totalAmount");

    // 검색이 끝나면 1순위 추천이 기본 조합이다
    combination(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(optionFlightId))
        .andExpect(jsonPath("$.result.stay.stayOfferId").value(optionStayId))
        .andExpect(jsonPath("$.result.totalAmount").value(optionTotal))
        .andExpect(jsonPath("$.result.budgetGap").value(BUDGET - optionTotal))
        .andExpect(jsonPath("$.result.addons").value(empty()))
        .andExpect(jsonPath("$.result.currency").value("KRW"));

    // 비싼 항공 · 조식 숙소로 바꾸면 서버가 후보 금액으로 다시 계산한다
    long nhId = id(offers, "$.result.flights[1].flightOfferId");
    long breakfastStayId = id(offers, "$.result.stays[1].stayOfferId");
    String change = "{\"flightOfferId\":" + nhId + ",\"stayOfferId\":" + breakfastStayId + "}";
    changeCombination(token, searchId, change)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(nhId))
        .andExpect(jsonPath("$.result.flight.airlineName").value("NH Airways"))
        .andExpect(jsonPath("$.result.flight.outboundFlightNo").value("NH 862"))
        .andExpect(jsonPath("$.result.flight.inboundFlightNo").value("NH 862R"))
        .andExpect(jsonPath("$.result.stay.breakfastIncluded").value(true))
        .andExpect(jsonPath("$.result.flightAmount").value(420_000))
        .andExpect(jsonPath("$.result.stayAmount").value(300_000))
        .andExpect(jsonPath("$.result.addonAmount").value(0))
        .andExpect(jsonPath("$.result.totalAmount").value(720_000))
        .andExpect(jsonPath("$.result.budgetGap").value(BUDGET - 720_000));
    combination(token, searchId).andExpect(jsonPath("$.result.totalAmount").value(720_000));

    // 이 검색의 후보가 아니면 거절한다
    changeCombination(
            token, searchId, "{\"flightOfferId\":999999,\"stayOfferId\":" + breakfastStayId + "}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMBINATION400_1"));
    changeCombination(token, searchId, "{\"flightOfferId\":" + nhId + ",\"stayOfferId\":999999}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMBINATION400_2"));
    changeCombination(
            token,
            searchId,
            "{\"flightOfferId\":"
                + nhId
                + ",\"stayOfferId\":"
                + breakfastStayId
                + ",\"addonIds\":[1]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMBINATION400_3"));
    changeCombination(token, searchId, "{\"stayOfferId\":" + breakfastStayId + "}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));

    // 끝난 검색은 취소할 수 없다
    cancel(token, searchId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_2"));
  }

  @Test
  void 결과_화면은_항공_순위마다_그_일정의_숙소_순위를_주고_기본_선택은_1순위끼리다() throws Exception {
    // 요청일 항공 2개로는 3순위를 못 채워 하루 뒤 JL도 찾는다(가장 싸지만 날짜가 달라 3순위)
    List<SearchClientResDTO.FlightOffer> flights =
        List.of(
            flight("NH", "NH862", 420_000),
            flight("KE", "KE703", 380_000),
            flight("JL", "JL96", 300_000, 31));
    willAnswer(
            invocation -> {
              SearchClientReqDTO.Flight request = invocation.getArgument(0);
              return flights.stream()
                  .filter(offer ->
                      offer
                          .slices()
                          .getFirst()
                          .departingAt()
                          .toLocalDate()
                          .equals(request.departureDate()))
                  .toList();
            })
        .given(flightSearchClient)
        .search(any());
    LocalDate day = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);
    String token = accessToken("sub-search-results");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    String results =
        results(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.status").value("COMPLETED"))
            .andExpect(jsonPath("$.result.adultCount").value(2))
            .andExpect(jsonPath("$.result.budgetAmount").value(BUDGET))
            .andExpect(jsonPath("$.result.currency").value("KRW"))
            .andExpect(jsonPath("$.result.flights[*].rank").value(contains(1, 2, 3)))
            .andExpect(
                jsonPath("$.result.flights[*].priceAmount")
                    .value(contains(380_000, 420_000, 300_000)))
            .andExpect(jsonPath("$.result.flights[0].tag").value("RECOMMENDED"))
            .andExpect(jsonPath("$.result.flights[2].tag").value("CHEAPEST"))
            .andExpect(jsonPath("$.result.flights[0].fitText").isNotEmpty())
            .andExpect(jsonPath("$.result.flights[0].checkedBags").value(1))
            .andExpect(jsonPath("$.result.flights[0].outbound.flightNo").value("KE 703"))
            .andExpect(jsonPath("$.result.flights[0].outbound.originAirportName").value("김포"))
            .andExpect(jsonPath("$.result.flights[0].outbound.destinationAirportName").value("간사이"))
            .andExpect(jsonPath("$.result.flights[0].checkinDate").value(day.toString()))
            .andExpect(
                jsonPath("$.result.flights[0].checkoutDate").value(day.plusDays(2).toString()))
            .andExpect(jsonPath("$.result.flights[0].nights").value(2))
            // 숙소는 평점이 같으면 싼 곳이 먼저
            .andExpect(jsonPath("$.result.flights[0].stays[*].rank").value(contains(1, 2)))
            .andExpect(
                jsonPath("$.result.flights[0].stays[*].hotelId").value(contains("lp2", "lp1")))
            .andExpect(jsonPath("$.result.flights[0].stays[0].tag").value("RECOMMENDED"))
            .andExpect(
                jsonPath("$.result.flights[0].stays[0].photoUrl")
                    .value("https://static.example.com/lp2.jpg"))
            .andExpect(jsonPath("$.result.flights[0].stays[0].checkinDate").value(day.toString()))
            // 하루 늦은 항공의 숙소는 그 일정에 맞춘다
            .andExpect(
                jsonPath("$.result.flights[2].checkinDate").value(day.plusDays(1).toString()))
            .andExpect(
                jsonPath("$.result.flights[2].stays[0].checkinDate")
                    .value(day.plusDays(1).toString()))
            .andExpect(
                jsonPath("$.result.flights[2].stays[0].checkoutDate")
                    .value(day.plusDays(3).toString()))
            .andExpect(jsonPath("$.result.selection.flightAmount").value(380_000))
            .andExpect(jsonPath("$.result.selection.stayAmount").value(250_000))
            .andExpect(jsonPath("$.result.selection.totalAmount").value(630_000))
            .andExpect(jsonPath("$.result.selection.budgetGap").value(BUDGET - 630_000))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long keId = id(results, "$.result.flights[0].flightOfferId");
    long jlId = id(results, "$.result.flights[2].flightOfferId");
    long jlStayId = id(results, "$.result.flights[2].stays[0].stayOfferId");
    assertThat(id(results, "$.result.selection.flightOfferId")).isEqualTo(keId);
    assertThat(id(results, "$.result.selection.stayOfferId"))
        .isEqualTo(id(results, "$.result.flights[0].stays[0].stayOfferId"));

    // 앞뒤 날짜로 넓혀 찾았다고 요청 표의 출발 칸에 표시한다
    version(token, searchId)
        .andExpect(
            jsonPath("$.result.conditions[?(@.label == '출발')].note").value(contains("앞뒤 1일로 넓힘")));

    // 다른 일정의 숙소는 고를 수 없다
    changeCombination(
            token, searchId, "{\"flightOfferId\":" + keId + ",\"stayOfferId\":" + jlStayId + "}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMBINATION400_4"));
    changeCombination(
            token, searchId, "{\"flightOfferId\":" + jlId + ",\"stayOfferId\":" + jlStayId + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.totalAmount").value(550_000));
    results(token, searchId)
        .andExpect(jsonPath("$.result.selection.flightOfferId").value(jlId))
        .andExpect(jsonPath("$.result.selection.stayOfferId").value(jlStayId));
  }

  @Test
  void 남의_검색은_없는_검색처럼_404다() throws Exception {
    String owner = accessToken("sub-search-owner");
    long searchId = startedId(owner);
    awaitFinished(owner, searchId);

    String other = accessToken("sub-search-other");
    progress(other, searchId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
    offers(other, searchId).andExpect(jsonPath("$.code").value("SEARCH404_1"));
    combination(other, searchId).andExpect(jsonPath("$.code").value("SEARCH404_1"));
    changeCombination(other, searchId, "{\"flightOfferId\":1,\"stayOfferId\":1}")
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
    cancel(other, searchId).andExpect(jsonPath("$.code").value("SEARCH404_1"));

    mockMvc
        .perform(
            get("/searches/" + searchId + "/versions/2/progress")
                .header("Authorization", "Bearer " + owner))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_2"));
  }

  @Test
  void 진행_중이면_새_검색은_409이고_취소하면_다시_시작할_수_있다() throws Exception {
    holdPlan();
    String token = accessToken("sub-search-cancel");
    long searchId = startedId(token);

    start(token, START)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_1"));
    progress(token, searchId)
        .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.result.progressStep").value("PARSING"))
        .andExpect(jsonPath("$.result.destinationCity").isEmpty());

    cancel(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("CANCELED"));
    cancel(token, searchId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_2"));

    // 뒤에서 돌던 검색은 다음 단계를 저장하려다 멈춘다
    planGate.countDown();
    Thread.sleep(300);
    progress(token, searchId)
        .andExpect(jsonPath("$.result.status").value("CANCELED"))
        .andExpect(jsonPath("$.result.flightOfferCount").isEmpty());
    combination(token, searchId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("COMBINATION404_1"));
    changeCombination(token, searchId, "{\"flightOfferId\":1,\"stayOfferId\":1}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("COMBINATION409_1"));
    offers(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("CANCELED"))
        .andExpect(jsonPath("$.result.flights").value(empty()));

    given(agentClient.plan(any())).willReturn(plan());
    long again = startedId(token);
    assertThat(awaitFinished(token, again).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");
  }

  @Test
  void 항공_결과가_없으면_실패하고_실패_이유를_알려_준다() throws Exception {
    willReturn(List.of()).given(flightSearchClient).search(any());
    String token = accessToken("sub-search-fail");
    long searchId = startedId(token);

    DocumentContext progress = awaitFinished(token, searchId);
    assertThat(progress.read("$.result.status", String.class)).isEqualTo("FAILED");
    assertThat(progress.read("$.result.failureCode", String.class))
        .isEqualTo(SearchErrorCode.NO_FLIGHT_FOUND.getCode());
    assertThat(progress.read("$.result.failureReason", String.class))
        .isEqualTo(SearchErrorCode.NO_FLIGHT_FOUND.getMessage());
    assertThat(progress.read("$.result.completedAt", String.class)).isNotNull();

    offers(token, searchId)
        .andExpect(jsonPath("$.result.status").value("FAILED"))
        .andExpect(jsonPath("$.result.options").value(empty()));
    results(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("FAILED"))
        .andExpect(jsonPath("$.result.flights").value(empty()))
        .andExpect(jsonPath("$.result.selection").doesNotExist());
    combination(token, searchId).andExpect(jsonPath("$.code").value("COMBINATION404_1"));
  }

  @Test
  void 하루_검색_횟수를_넘으면_429다() throws Exception {
    String token = accessToken("sub-search-limit");
    for (int i = 0; i < 3; i++) {
      awaitFinished(token, startedId(token));
    }

    start(token, START)
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("SEARCH429_1"));
  }

  @Test
  void 문장이_틀리거나_로그인하지_않으면_거절한다() throws Exception {
    String token = accessToken("sub-search-invalid");
    start(token, "{\"flightSentence\":\"  \",\"staySentence\":\"\",\"experienceSentence\":\"\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    start(token, "{\"flightSentence\":\"오사카\",\"experienceSentence\":\"\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    start(
            token,
            "{\"flightSentence\":\""
                + "가".repeat(501)
                + "\",\"staySentence\":\"\",\"experienceSentence\":\"\"}")
        .andExpect(status().isBadRequest());

    mockMvc
        .perform(post("/searches").contentType(MediaType.APPLICATION_JSON).content(START))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void 서버가_다시_뜨면_멈춰_있던_검색은_실패로_바뀐다() throws Exception {
    holdPlan();
    String token = accessToken("sub-search-stale");
    long searchId = startedId(token);

    staleSearchCleaner.failInterruptedSearches();

    progress(token, searchId)
        .andExpect(jsonPath("$.result.status").value("FAILED"))
        .andExpect(jsonPath("$.result.failureCode").value("SEARCH500_2"))
        .andExpect(jsonPath("$.result.failureReason").isNotEmpty());
    planGate.countDown();
    Thread.sleep(300);
    progress(token, searchId).andExpect(jsonPath("$.result.status").value("FAILED"));
  }

  // ---- 가짜 데이터 ----

  private void holdPlan() {
    given(agentClient.plan(any()))
        .willAnswer(invocation -> {
          planGate.await(10, TimeUnit.SECONDS);
          return plan();
        });
  }

  private static AgentClientResDTO.Plan plan() {
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);
    return new AgentClientResDTO.Plan(
        "prompt_1",
        new AgentClientResDTO.Requirements(
            "서울",
            "오사카",
            departure,
            departure.plusDays(2),
            2,
            BUDGET,
            "휴식",
            "맛집",
            "편하게",
            null,
            List.of("역 근처"),
            List.of(),
            null,
            List.of()),
        true,
        100,
        20);
  }

  private static SearchClientResDTO.FlightOffer flight(String owner, String number, long krw) {
    return flight(owner, number, krw, 30);
  }

  /** {@code daysLater}일 뒤 09:00 GMP → KIX, 이틀 뒤 18:00 KIX → GMP 직항 왕복. */
  private static SearchClientResDTO.FlightOffer flight(
      String owner, String number, long krw, int daysLater) {
    LocalDateTime out = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(daysLater).atTime(9, 0);
    LocalDateTime back = out.plusDays(2).withHour(18);
    return new SearchClientResDTO.FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        owner,
        owner + " Airways",
        Money.krw(krw),
        null,
        List.of(slice("GMP", "KIX", number, out), slice("KIX", "GMP", number + "R", back)),
        1);
  }

  private static SearchClientResDTO.FlightSlice slice(
      String from, String to, String number, LocalDateTime departs) {
    LocalDateTime arrives = departs.plusMinutes(110);
    return new SearchClientResDTO.FlightSlice(
        from,
        to,
        departs,
        arrives,
        Duration.ofMinutes(110),
        List.of(
            new SearchClientResDTO.FlightSegment(number, "Carrier", from, to, departs, arrives)));
  }

  private static SearchClientResDTO.StayOffer stay(
      String hotelId, long krw, String boardType, String boardName) {
    return new SearchClientResDTO.StayOffer(
        "LITEAPI_SANDBOX",
        hotelId,
        "offer_" + hotelId,
        "Hotel " + hotelId,
        4,
        8.6,
        120,
        "Osaka " + hotelId,
        34.66,
        135.50,
        "Double Room",
        boardType,
        boardName,
        true,
        true,
        Money.krw(krw),
        "https://static.example.com/" + hotelId + ".jpg",
        null);
  }

  // ---- 요청 ----

  private DocumentContext awaitFinished(String token, long searchId) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (true) {
      String body =
          progress(token, searchId)
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString(StandardCharsets.UTF_8);
      DocumentContext doc = JsonPath.parse(body);
      if (!"IN_PROGRESS".equals(doc.read("$.result.status", String.class))) {
        return doc;
      }
      if (System.nanoTime() > deadline) {
        throw new AssertionError("search did not finish: " + body);
      }
      Thread.sleep(50);
    }
  }

  private long startedId(String token) throws Exception {
    String body =
        start(token, START)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    return id(body, "$.result.searchId");
  }

  private static long id(String json, String path) {
    return ((Number) JsonPath.read(json, path)).longValue();
  }

  private ResultActions start(String token, String body) throws Exception {
    return mockMvc.perform(
        post("/searches")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions progress(String token, long searchId) throws Exception {
    return mockMvc.perform(
        get(versionPath(searchId) + "/progress").header("Authorization", "Bearer " + token));
  }

  private ResultActions version(String token, long searchId) throws Exception {
    return mockMvc.perform(get(versionPath(searchId)).header("Authorization", "Bearer " + token));
  }

  private ResultActions offers(String token, long searchId) throws Exception {
    return mockMvc.perform(
        get(versionPath(searchId) + "/offers").header("Authorization", "Bearer " + token));
  }

  private ResultActions results(String token, long searchId) throws Exception {
    return mockMvc.perform(
        get(versionPath(searchId) + "/results").header("Authorization", "Bearer " + token));
  }

  private ResultActions combination(String token, long searchId) throws Exception {
    return mockMvc.perform(
        get(versionPath(searchId) + "/combination").header("Authorization", "Bearer " + token));
  }

  private ResultActions changeCombination(String token, long searchId, String body)
      throws Exception {
    return mockMvc.perform(
        put(versionPath(searchId) + "/combination")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions cancel(String token, long searchId) throws Exception {
    return mockMvc.perform(
        post(versionPath(searchId) + "/cancel").header("Authorization", "Bearer " + token));
  }

  private static String versionPath(long searchId) {
    return "/searches/" + searchId + "/versions/1";
  }

  private String accessToken(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    String login =
        mockMvc
            .perform(
                post("/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"idToken\":\"" + sub + "\"}"))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    return JsonPath.read(login, "$.result.tokens.accessToken");
  }
}
