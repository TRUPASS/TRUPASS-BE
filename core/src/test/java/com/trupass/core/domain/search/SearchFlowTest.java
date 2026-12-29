package com.trupass.core.domain.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
import com.trupass.core.domain.search.client.StayGeocodeClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchActivityRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SearchWatchService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.search.service.StaleSearchCleaner;
import com.trupass.core.domain.search.service.UnansweredSearchExpirer;
import com.trupass.core.domain.trip.client.AgentClient;
import com.trupass.core.domain.trip.client.dto.AgentClientReqDTO;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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

/**
 * FE 흐름 그대로: 로그인 → 검색 시작 → 진행 상태 폴링 → 요청 표 · 후보 · 조합 → 조합 변경. AI · Duffel · LiteAPI만 가짜로 바꾸고 실제 DB
 * · Redis를 쓴다.
 */
@SpringBootTest(
    properties = {
      "trupass.search.daily-limit=3",
      "trupass.search.ignav.enabled=false",
      "trupass.search.serpapi.enabled=false",
      "trupass.search.fx.enabled=false",
      "trupass.search.mofa.service-key=",
      // 검색이 끝나기 전에 주기 작업이 자동 결제를 끝내지 않게 한다.
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h"
    })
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
  @Autowired UnansweredSearchExpirer unansweredSearchExpirer;
  @Autowired SearchQueryService searchQueryService;
  @Autowired SearchWatchService searchWatchService;
  @Autowired TransactionTemplate transaction;
  @Autowired SearchFlightOfferRepository flightOfferRepository;
  @Autowired SearchActivityRepository activityRepository;
  @Autowired JdbcTemplate jdbc;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean AgentClient agentClient;
  @MockitoBean FlightSearchClient flightSearchClient;
  @MockitoBean StaySearchClient staySearchClient;
  @MockitoBean StayGeocodeClient stayGeocodeClient;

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
    // FE 문서대로 초 없이 "HH:mm"
    assertThat(progress.read("$.result.departTimeFrom", String.class)).isEqualTo("06:00");
    assertThat(progress.read("$.result.departTimeTo", String.class)).isEqualTo("12:00");
    assertThat(progress.read("$.result.flightOfferCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.stayOfferCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.providerNames", List.class).isEmpty()).isTrue();
    assertThat(progress.read("$.result.failureCode", String.class)).isNull();
    assertThat(progress.read("$.result.experienceSentence", String.class)).isEmpty();
    // 넓힌 날짜에서 항공을 찾지 못했어도 찾아 본 범위를 알린다
    assertThat(progress.<List<String>>read("$.result.activities[*].text"))
        .contains("요청한 날짜의 항공편이 적어 앞뒤 3일까지 넓혀 찾았습니다.");

    version(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.latest").value(true))
        .andExpect(jsonPath("$.result.status").value("COMPLETED"))
        .andExpect(jsonPath("$.result.budgetAmount").value(BUDGET))
        .andExpect(jsonPath("$.result.conditions[0].label").value("구간"))
        .andExpect(jsonPath("$.result.conditions[0].value").value("인천, 김포 → 오사카 (간사이, 이타미)"))
        .andExpect(jsonPath("$.result.conditions[*].label").value(hasItem("예산")))
        // 외교부 키를 비워 두었으므로 여행 정보는 없다
        .andExpect(jsonPath("$.result.destinationInfo").isEmpty());

    // 결과 화면: 항공 순위마다 그 일정의 숙소 순위. 첫 검색이라 isNew는 비어 있다.
    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.status").value("COMPLETED"))
            .andExpect(jsonPath("$.result.versionNo").value(1))
            .andExpect(jsonPath("$.result.currency").value("KRW"))
            .andExpect(jsonPath("$.result.budgetAmount").value(BUDGET))
            .andExpect(jsonPath("$.result.dataNotice").isNotEmpty())
            .andExpect(
                jsonPath("$.result.flights[*].priceAmount").value(contains(380_000, 420_000)))
            .andExpect(jsonPath("$.result.flights[0].source").value("Duffel"))
            .andExpect(jsonPath("$.result.flights[0].tags").value(contains("추천")))
            .andExpect(jsonPath("$.result.flights[0].baggage").value("위탁 수하물 1개 포함"))
            .andExpect(jsonPath("$.result.flights[0].passengerCount").value(2))
            .andExpect(jsonPath("$.result.flights[0].outbound.flightNo").value("KE 703"))
            .andExpect(jsonPath("$.result.flights[0].stayFromAmount").value(250_000))
            .andExpect(jsonPath("$.result.flights[0].addons").value(empty()))
            .andExpect(
                jsonPath("$.result.flights[0].stays[*].priceAmount")
                    .value(contains(250_000, 300_000)))
            .andExpect(jsonPath("$.result.flights[0].stays[0].source").value("LiteAPI"))
            .andExpect(jsonPath("$.result.flights[0].stays[0].tags").value(contains("추천")))
            .andExpect(jsonPath("$.result.flights[0].stays[0].isNew").isEmpty())
            .andExpect(jsonPath("$.result.flights[0].stays[0].addons").value(empty()))
            .andExpect(jsonPath("$.result.flights[0].stays[1].breakfastIncluded").value(true))
            .andExpect(
                jsonPath("$.result.flights[1].stays[*].hotelId").value(contains("lp2", "lp1")))
            // 후보가 추천 칸보다 적으면 더보기는 빈 배열이다
            .andExpect(jsonPath("$.result.moreFlights").value(empty()))
            .andExpect(jsonPath("$.result.flights[0].moreStays").value(empty()))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long firstFlightId = id(offers, "$.result.flights[0].flightOfferId");
    long firstStayId = id(offers, "$.result.flights[0].stays[0].stayOfferId");

    // 검색이 끝나면 항공 1순위 + 그 항공의 숙소 1순위가 기본 조합이다
    combination(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(firstFlightId))
        .andExpect(jsonPath("$.result.stay.stayOfferId").value(firstStayId))
        // 공급사가 준 좌표를 그대로 준다
        .andExpect(jsonPath("$.result.stay.latitude").value(34.66))
        .andExpect(jsonPath("$.result.stay.longitude").value(135.50))
        .andExpect(jsonPath("$.result.stay.address").value("Osaka lp2"))
        .andExpect(jsonPath("$.result.totalAmount").value(630_000))
        .andExpect(jsonPath("$.result.budgetGap").value(BUDGET - 630_000))
        .andExpect(jsonPath("$.result.addons").value(empty()))
        .andExpect(jsonPath("$.result.currency").value("KRW"));

    // 자동 결제가 기다리는 중이면, 같은 조합을 다시 보낸 것으로는 멈추지 않고 다른 조합으로 바꾸면 멈춘다
    long autoPayment = autoPayment(searchId);
    changeCombination(
            token,
            searchId,
            "{\"flightOfferId\":" + firstFlightId + ",\"stayOfferId\":" + firstStayId + "}")
        .andExpect(status().isOk());
    assertThat(autoPaymentStatus(autoPayment)).isEqualTo("PREPARING");

    // 비싼 항공 · 그 항공의 조식 숙소로 바꾸면 서버가 후보 금액으로 다시 계산한다
    long nhId = id(offers, "$.result.flights[1].flightOfferId");
    long breakfastStayId = id(offers, "$.result.flights[1].stays[1].stayOfferId");
    String change = "{\"flightOfferId\":" + nhId + ",\"stayOfferId\":" + breakfastStayId + "}";
    changeCombination(token, searchId, change)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(nhId))
        .andExpect(jsonPath("$.result.flight.airlineName").value("전일본공수"))
        .andExpect(jsonPath("$.result.flight.outboundFlightNo").value("NH 862"))
        .andExpect(jsonPath("$.result.flight.inboundFlightNo").value("NH 862R"))
        .andExpect(jsonPath("$.result.stay.breakfastIncluded").value(true))
        .andExpect(jsonPath("$.result.flightAmount").value(420_000))
        .andExpect(jsonPath("$.result.stayAmount").value(300_000))
        .andExpect(jsonPath("$.result.addonAmount").value(0))
        .andExpect(jsonPath("$.result.totalAmount").value(720_000))
        .andExpect(jsonPath("$.result.budgetGap").value(BUDGET - 720_000));
    combination(token, searchId).andExpect(jsonPath("$.result.totalAmount").value(720_000));
    assertThat(autoPaymentStatus(autoPayment)).isEqualTo("CANCELLED COMBINATION_CHANGED");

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
  void 회원_정보를_입력한_회원이면_연령대와_관심사를_조합_추천_요청에_싣는다() throws Exception {
    String token = accessToken("sub-search-profile");
    mockMvc
        .perform(
            put("/users/me/profile")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"nickname":"도쿄여행자","birthYear":1994,"interests":["ARCHITECTURE","CULTURE"],
                     "agreements":{"termsOfService":true,"privacyCollection":true}}
                    """))
        .andExpect(status().isOk());

    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    ArgumentCaptor<AgentClientReqDTO.Recommend> sent =
        ArgumentCaptor.forClass(AgentClientReqDTO.Recommend.class);
    verify(agentClient, atLeastOnce()).recommend(sent.capture());
    AgentClientReqDTO.TravelerProfile profile = sent.getValue().trip().travelerProfile();
    assertThat(profile).isNotNull();
    assertThat(profile.ageGroup()).isNotNull();
    assertThat(profile.interests()).containsExactly("문화 · 예술", "건축 · 도시 산책");
  }

  @Test
  void AI가_고른_취향_숙소는_저장하고_조합으로_고를_수_있지만_화면_순위에는_넣지_않는다() throws Exception {
    // 온천 료칸은 평점도 가격도 뒤라서 추천 · 더보기 10곳에 들지 못한다. 관심사가 휴양이라 취향 후보로만 넘어간다.
    List<SearchClientResDTO.StayOffer> stays = new ArrayList<>();
    for (int i = 1; i <= 40; i++) {
      stays.add(stay("lp" + i, 200_000 + 1_000L * i, "RO", "Room Only"));
    }
    stays.add(renamed(stay("ryokan", 500_000, "HB", "Half Board"), "숲 온천 료칸"));
    willReturn(stays).given(staySearchClient).search(any());
    willAnswer(
            invocation -> {
              AgentClientReqDTO.Recommend request = invocation.getArgument(0);
              return new AgentClientResDTO.Recommend(
                  "쉬기 좋은 조합입니다.",
                  List.of(
                      new AgentClientResDTO.Option(
                          request.flights().getFirst().key(),
                          request.stays().getLast().key(),
                          "온천형",
                          "온천에서 쉬기 좋습니다.")),
                  true,
                  100,
                  20);
            })
        .given(agentClient)
        .recommend(any());
    String token = accessToken("sub-search-taste");
    mockMvc
        .perform(
            put("/users/me/profile")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"nickname":"온천여행자","birthYear":1994,"interests":["RELAXATION"],
                     "agreements":{"termsOfService":true,"privacyCollection":true}}
                    """))
        .andExpect(status().isOk());

    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    ArgumentCaptor<AgentClientReqDTO.Recommend> sent =
        ArgumentCaptor.forClass(AgentClientReqDTO.Recommend.class);
    verify(agentClient, atLeastOnce()).recommend(sent.capture());
    assertThat(sent.getValue().stays()).hasSize(11);
    assertThat(sent.getValue().stays().getLast().name()).isEqualTo("숲 온천 료칸");

    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    DocumentContext result = JsonPath.parse(offers);
    List<String> rankedHotels = result.read("$.result.flights..hotelId");
    assertThat(rankedHotels).contains("lp1").doesNotContain("ryokan");
    assertThat(result.read("$.result.aiPicks.combinations[0].stay.hotelName", String.class))
        .isEqualTo("숲 온천 료칸");
    long flightId = id(offers, "$.result.flights[0].flightOfferId");
    combination(token, searchId)
        .andExpect(
            jsonPath("$.result.stay.stayOfferId")
                .value(id(offers, "$.result.flights[0].stays[0].stayOfferId")));

    long ryokanId = id(offers, "$.result.aiPicks.combinations[0].stay.stayOfferId");
    changeCombination(
            token,
            searchId,
            "{\"flightOfferId\":" + flightId + ",\"stayOfferId\":" + ryokanId + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.stayAmount").value(500_000))
        .andExpect(
            jsonPath("$.result.totalAmount")
                .value(id(offers, "$.result.aiPicks.combinations[0].totalAmount")));
  }

  private static SearchClientResDTO.StayOffer renamed(
      SearchClientResDTO.StayOffer offer, String name) {
    return new SearchClientResDTO.StayOffer(
        offer.source(),
        offer.hotelId(),
        offer.offerId(),
        name,
        offer.stars(),
        offer.reviewScore(),
        offer.reviewCount(),
        offer.address(),
        offer.latitude(),
        offer.longitude(),
        offer.roomName(),
        offer.boardType(),
        offer.boardName(),
        offer.refundable(),
        offer.taxesIncluded(),
        offer.price(),
        offer.photoUrl(),
        null);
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
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.notices").value(not(hasItem(containsString("AI 추천")))))
            .andExpect(jsonPath("$.result.status").value("COMPLETED"))
            .andExpect(jsonPath("$.result.adultCount").value(2))
            .andExpect(jsonPath("$.result.budgetAmount").value(BUDGET))
            .andExpect(jsonPath("$.result.currency").value("KRW"))
            .andExpect(jsonPath("$.result.flights[*].rank").value(contains(1, 2, 3)))
            .andExpect(
                jsonPath("$.result.flights[*].priceAmount")
                    .value(contains(380_000, 420_000, 300_000)))
            .andExpect(jsonPath("$.result.flights[0].tags").value(contains("추천")))
            .andExpect(jsonPath("$.result.flights[1].tags").value(empty()))
            .andExpect(jsonPath("$.result.flights[2].tags").value(contains("최저가")))
            .andExpect(jsonPath("$.result.flights[0].fit").isNotEmpty())
            .andExpect(jsonPath("$.result.flights[0].baggage").value("위탁 수하물 1개 포함"))
            .andExpect(jsonPath("$.result.flights[0].outbound.flightNo").value("KE 703"))
            .andExpect(jsonPath("$.result.flights[0].outbound.origin").value("GMP"))
            .andExpect(jsonPath("$.result.flights[0].outbound.destination").value("KIX"))
            .andExpect(jsonPath("$.result.flights[0].outbound.stops").value(0))
            .andExpect(jsonPath("$.result.flights[0].inbound.flightNo").value("KE 703R"))
            // 숙소는 평점이 같으면 싼 곳이 먼저
            .andExpect(jsonPath("$.result.flights[0].stays[*].rank").value(contains(1, 2)))
            .andExpect(
                jsonPath("$.result.flights[0].stays[*].hotelId").value(contains("lp2", "lp1")))
            .andExpect(jsonPath("$.result.flights[0].stays[0].tags").value(contains("추천")))
            .andExpect(
                jsonPath("$.result.flights[0].stays[0].imageUrl")
                    .value("https://static.example.com/lp2.jpg"))
            .andExpect(jsonPath("$.result.flights[0].stays[0].refundable").value(true))
            .andExpect(jsonPath("$.result.flights[0].stays[0].checkIn").value(day.toString()))
            .andExpect(
                jsonPath("$.result.flights[0].stays[0].checkOut").value(day.plusDays(2).toString()))
            .andExpect(jsonPath("$.result.flights[0].stays[0].nights").value(2))
            // 하루 늦은 항공의 숙소는 그 일정에 맞춘다
            .andExpect(
                jsonPath("$.result.flights[2].stays[0].checkIn").value(day.plusDays(1).toString()))
            .andExpect(
                jsonPath("$.result.flights[2].stays[0].checkOut").value(day.plusDays(3).toString()))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long keId = id(results, "$.result.flights[0].flightOfferId");
    long jlId = id(results, "$.result.flights[2].flightOfferId");
    long jlStayId = id(results, "$.result.flights[2].stays[0].stayOfferId");
    combination(token, searchId)
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(keId))
        .andExpect(
            jsonPath("$.result.stay.stayOfferId")
                .value(id(results, "$.result.flights[0].stays[0].stayOfferId")))
        .andExpect(jsonPath("$.result.flightAmount").value(380_000))
        .andExpect(jsonPath("$.result.stayAmount").value(250_000))
        .andExpect(jsonPath("$.result.totalAmount").value(630_000))
        .andExpect(jsonPath("$.result.budgetGap").value(BUDGET - 630_000));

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
    combination(token, searchId)
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(jlId))
        .andExpect(jsonPath("$.result.stay.stayOfferId").value(jlStayId));
  }

  @Test
  void 후보가_많으면_추천_3건_뒤에_더보기_항공과_항공마다_다른_추천_숙소와_더보기_숙소를_준다() throws Exception {
    // 요청일 항공 6편. 한국 출발이라 한국 항공사 3편이 추천이고 나머지 3편이 더보기(4–6번)다.
    // 7C 편은 Hahn Air가 판 운임이지만 화면에는 실제로 타는 제주항공으로 보인다.
    willReturn(
            List.of(
                soldBy("HR", "Hahn Air", "7C1302", "Jeju Air", 350_000),
                flight("KE", "KE703", 380_000),
                flight("OZ", "OZ112", 400_000),
                flight("MM", "MM101", 330_000),
                flight("NH", "NH862", 420_000),
                flight("JL", "JL122", 450_000)))
        .given(flightSearchClient)
        .search(any());
    // 평점이 모두 같아 숙소는 싼 순으로 고른다
    willReturn(
            List.of(
                stay("lp1", 300_000, "RO", "Room Only"),
                stay("lp2", 250_000, "RO", "Room Only"),
                stay("lp3", 200_000, "RO", "Room Only"),
                stay("lp4", 350_000, "RO", "Room Only"),
                stay("lp5", 280_000, "RO", "Room Only"),
                stay("lp6", 320_000, "RO", "Room Only"),
                stay("lp7", 260_000, "RO", "Room Only"),
                stay("lp8", 400_000, "RO", "Room Only")))
        .given(staySearchClient)
        .search(any());
    String token = accessToken("sub-search-more");
    long searchId = startedId(token);
    DocumentContext progress = awaitFinished(token, searchId);
    assertThat(progress.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    assertThat(progress.read("$.result.flightOfferCount", Integer.class)).isEqualTo(6);
    assertThat(progress.read("$.result.stayOfferCount", Integer.class)).isEqualTo(8);

    String results =
        offers(token, searchId)
            .andExpect(status().isOk())
            // 테스트 · 샌드박스 요금뿐이면 안내 문구는 그대로다
            .andExpect(
                jsonPath("$.result.dataNotice")
                    .value("항공은 Duffel 테스트 모드, 숙소는 LiteAPI 샌드박스 데이터라 가격이 실제 판매가가 아닙니다."))
            .andExpect(jsonPath("$.result.flights[*].rank").value(contains(1, 2, 3)))
            .andExpect(
                jsonPath("$.result.flights[*].outbound.flightNo")
                    .value(contains("7C 1302", "KE 703", "OZ 112")))
            .andExpect(
                jsonPath("$.result.flights[*].priceAmount")
                    .value(contains(350_000, 380_000, 400_000)))
            .andExpect(jsonPath("$.result.flights[0].airlineCode").value("7C"))
            .andExpect(jsonPath("$.result.flights[0].airlineName").value("제주항공"))
            .andExpect(jsonPath("$.result.flights[0].tags").value(contains("추천")))
            .andExpect(jsonPath("$.result.flights[2].tags").value(empty()))
            // 더보기 항공: 추천 다음 번호, 태그 없음, 같은 순서 규칙(한국 항공사 다음 싼 순)
            .andExpect(jsonPath("$.result.moreFlights[*].rank").value(contains(4, 5, 6)))
            .andExpect(
                jsonPath("$.result.moreFlights[*].outbound.flightNo")
                    .value(contains("MM 101", "NH 862", "JL 122")))
            .andExpect(
                jsonPath("$.result.moreFlights[*].priceAmount")
                    .value(contains(330_000, 420_000, 450_000)))
            .andExpect(jsonPath("$.result.moreFlights[0].tags").value(empty()))
            .andExpect(jsonPath("$.result.moreFlights[0].moreStays").value(hasSize(5)))
            // 1순위 항공: 추천 3곳 + 나머지 5곳이 더보기. 숙소 최저가는 추천 3곳으로만 정한다.
            .andExpect(
                jsonPath("$.result.flights[0].stays[*].hotelId")
                    .value(contains("lp3", "lp2", "lp7")))
            .andExpect(jsonPath("$.result.flights[0].stayFromAmount").value(200_000))
            .andExpect(
                jsonPath("$.result.flights[0].moreStays[*].hotelId")
                    .value(contains("lp5", "lp1", "lp6", "lp4", "lp8")))
            .andExpect(
                jsonPath("$.result.flights[0].moreStays[*].rank").value(contains(4, 5, 6, 7, 8)))
            .andExpect(jsonPath("$.result.flights[0].moreStays[0].tags").value(empty()))
            // 날짜가 같은 항공이라도 앞 항공이 추천한 숙소는 빼고 고른다. 모자라면 다시 넣는다.
            .andExpect(
                jsonPath("$.result.flights[1].stays[*].hotelId")
                    .value(contains("lp5", "lp1", "lp6")))
            .andExpect(
                jsonPath("$.result.flights[2].stays[*].hotelId")
                    .value(contains("lp4", "lp8", "lp3")))
            .andExpect(jsonPath("$.result.flights[2].stays[2].tags").value(contains("최저가")))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    // 더보기 항공 · 더보기 숙소도 조합으로 고를 수 있다
    long moreFlightId = id(results, "$.result.moreFlights[0].flightOfferId");
    long moreStayId = id(results, "$.result.moreFlights[0].moreStays[0].stayOfferId");
    changeCombination(
            token,
            searchId,
            "{\"flightOfferId\":" + moreFlightId + ",\"stayOfferId\":" + moreStayId + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.flight.flightOfferId").value(moreFlightId))
        .andExpect(jsonPath("$.result.stay.stayOfferId").value(moreStayId))
        .andExpect(jsonPath("$.result.flightAmount").value(330_000))
        .andExpect(jsonPath("$.result.stayAmount").value(280_000))
        .andExpect(jsonPath("$.result.totalAmount").value(610_000));
  }

  @Test
  void 외화_요금이_섞이면_결과_안내에_환율_문장을_덧붙인다() throws Exception {
    // 합성 데이터: 항공은 USD 300.00, 숙소는 원화. 실시간 환율이 꺼져 있어 고정 환율(1400)로 바꾼다.
    List<SearchClientResDTO.FlightOffer> flights =
        List.of(flight("KE", "KE703", new Money(30_000, "USD"), 30));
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
    willReturn(List.of(stay("lp1", 380_000, "RO", "Room Only")))
        .given(staySearchClient)
        .search(any());
    String token = accessToken("sub-search-fx");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    String body =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.flights[*].priceAmount").value(contains(420_000)))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    String notice = JsonPath.read(body, "$.result.dataNotice");
    assertThat(notice).endsWith(" 외화 요금은 환율을 적용해 원화로 바꾼 참고 금액입니다.");
  }

  @Test
  void 좌표가_없는_숙소는_조합을_읽을_때_이름으로_위치를_찾아_채운다() throws Exception {
    given(staySearchClient.search(any()))
        .willReturn(
            List.of(
                unlocated(stay("lp1", 300_000, "BI", "Breakfast Included")),
                unlocated(stay("lp2", 250_000, "RO", "Room Only"))));
    given(stayGeocodeClient.enabled()).willReturn(true);
    given(stayGeocodeClient.geocode("Hotel lp2 Osaka", "JP"))
        .willReturn(Optional.of(new SearchClientResDTO.StayLocation(34.6687, 135.5013)));
    given(stayGeocodeClient.geocode("Hotel lp1 Osaka", "JP")).willReturn(Optional.empty());
    String token = accessToken("sub-search-geocode");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");
    verify(stayGeocodeClient, never()).geocode(anyString(), any());

    combination(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.stay.hotelName").value("Hotel lp2"))
        .andExpect(jsonPath("$.result.stay.latitude").value(34.6687))
        .andExpect(jsonPath("$.result.stay.longitude").value(135.5013))
        .andExpect(jsonPath("$.result.stay.address").doesNotExist());
    // 찾은 좌표는 숙소 행에 적지 않으므로(Google 약관) 다시 읽으면 다시 찾는다. 운영에서는 유료 캐시(30일)가 받는다
    combination(token, searchId).andExpect(jsonPath("$.result.stay.latitude").value(34.6687));
    verify(stayGeocodeClient, times(2)).geocode("Hotel lp2 Osaka", "JP");

    // 주문에 복사할 여행에는 찾은 좌표를 담지 않는다(오래 저장하는 값이라 약관에 걸린다)
    SelectedTrip selected = searchQueryService.selectedTrip(userId(token), searchId, 1);
    assertThat(selected.combination().stay().hotelName()).isEqualTo("Hotel lp2");
    assertThat(selected.combination().stay().latitude()).isNull();
    verify(stayGeocodeClient, times(2)).geocode("Hotel lp2 Osaka", "JP");

    // 조합을 바꿀 때도 찾는다. 못 찾으면 좌표 없이 그대로 준다
    String offers =
        offers(token, searchId)
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long flightId = id(offers, "$.result.flights[0].flightOfferId");
    long lp1Id = id(offers, "$.result.flights[0].stays[1].stayOfferId");
    changeCombination(
            token, searchId, "{\"flightOfferId\":" + flightId + ",\"stayOfferId\":" + lp1Id + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.stay.hotelName").value("Hotel lp1"))
        .andExpect(jsonPath("$.result.stay.latitude").doesNotExist())
        .andExpect(jsonPath("$.result.stay.longitude").doesNotExist());
    // 못 찾은 숙소는 한동안 다시 부르지 않는다
    combination(token, searchId).andExpect(jsonPath("$.result.stay.hotelName").value("Hotel lp1"));
    verify(stayGeocodeClient, times(1)).geocode("Hotel lp1 Osaka", "JP");
  }

  @Test
  void 주문에_복사할_여행은_고른_조합과_그_항공_숙소_일정이다() throws Exception {
    String token = accessToken("sub-search-selected-trip");
    long searchId = startedId(token);
    awaitFinished(token, searchId);
    DocumentContext offers =
        JsonPath.parse(
            offers(token, searchId)
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));

    SelectedTrip trip = searchQueryService.selectedTrip(userId(token), searchId, 1);

    Number flightId = offers.read("$.result.flights[0].flightOfferId");
    assertThat(trip.combination().flight().flightOfferId()).isEqualTo(flightId.longValue());
    assertThat(trip.outbound().departingAt())
        .isEqualTo(LocalDateTime.parse(offers.read("$.result.flights[0].outbound.departingAt")));
    assertThat(trip.outbound().flightNo())
        .isEqualTo(offers.read("$.result.flights[0].outbound.flightNo"));
    assertThat(trip.inbound().destination())
        .isEqualTo(offers.read("$.result.flights[0].inbound.destination"));
    assertThat(trip.checkIn().toString())
        .isEqualTo(offers.read("$.result.flights[0].stays[0].checkIn"));
    assertThat(trip.checkOut().toString())
        .isEqualTo(offers.read("$.result.flights[0].stays[0].checkOut"));
    assertThat(trip.destinationName()).isEqualTo("오사카");
    assertThat(trip.domestic()).as("서울 → 오사카").isFalse();
    assertThat(trip.endsOn()).isEqualTo(trip.inbound().arrivingAt().toLocalDate());
    assertThatThrownBy(() ->
            searchQueryService.selectedTrip(
                userId(accessToken("sub-search-selected-other")), searchId, 1))
        .isInstanceOf(GeneralException.class);
  }

  @Test
  void 출발과_도착이_같은_나라면_국내_여행이다() throws Exception {
    AgentClientResDTO.Plan base = plan();
    AgentClientResDTO.Requirements r = base.requirements();
    given(agentClient.plan(any()))
        .willReturn(
            new AgentClientResDTO.Plan(
                base.promptId(),
                new AgentClientResDTO.Requirements(
                    r.origin(),
                    "제주",
                    r.departureDate(),
                    r.returnDate(),
                    r.travelers(),
                    r.budgetKrw(),
                    r.purpose(),
                    r.coreTravelGoal(),
                    r.desiredSatisfaction(),
                    r.minTravelerRating(),
                    r.accommodationPreferences(),
                    r.transportPreferences(),
                    r.departurePeriod(),
                    r.additionalCities()),
                base.geminiCalled(),
                base.promptTokens(),
                base.outputTokens()));
    String token = accessToken("sub-search-domestic");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    SelectedTrip trip = searchQueryService.selectedTrip(userId(token), searchId, 1);

    assertThat(trip.destinationCityCode()).isEqualTo("CJU");
    assertThat(trip.domestic()).isTrue();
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
    versions(other, searchId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
    revise(other, searchId, "{\"revisionRequest\":\"하루 늦게\"}")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));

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
        // 취소한 뒤에는 과정을 더 적지 않는다
        .andExpect(
            jsonPath("$.result.activities[?(@.text != '문장에서 여행 조건을 찾는 중입니다.')]").value(empty()))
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
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("FAILED"))
        .andExpect(jsonPath("$.result.flights").value(empty()));
    combination(token, searchId).andExpect(jsonPath("$.code").value("COMBINATION404_1"));
  }

  @Test
  void AI_조합_추천이_실패해도_기본_추천으로_검색을_끝내고_안내한다() throws Exception {
    willThrow(new GeneralException(TripErrorCode.AGENT_TIMEOUT))
        .given(agentClient)
        .recommend(any());
    String token = accessToken("sub-search-no-ai-pick");
    holdPlan();
    long searchId = startedId(token);
    long autoPaymentId = autoPayment(searchId);
    planGate.countDown();

    assertCompletedWithoutAiPick(token, searchId);
    // 자동 결제에도 실패가 아니라 완료로 알린다(이 서버는 기능을 꺼 두어 견적 없이 끝난다).
    assertThat(awaitAutoPayment(autoPaymentId)).isEqualTo("SKIPPED FEATURE_OFF true");
  }

  @Test
  void AI가_후보에_없는_조합만_고르거나_예상_못한_오류가_나도_검색을_끝낸다() throws Exception {
    String token = accessToken("sub-search-bad-ai-pick");
    willReturn(
            new AgentClientResDTO.Recommend(
                "없는 조합입니다.",
                List.of(new AgentClientResDTO.Option("F99", "S99", "없는 조합", "-")),
                true,
                100,
                20))
        .given(agentClient)
        .recommend(any());
    assertCompletedWithoutAiPick(token, startedId(token));

    willThrow(new IllegalStateException("bug")).given(agentClient).recommend(any());
    assertCompletedWithoutAiPick(token, startedId(token));
  }

  @Test
  void AI_추천_조합은_이유와_합계를_주고_끝나기_전에는_없다() throws Exception {
    // 숙소를 비싸게 해서 예산 100만 원을 넘긴다
    willReturn(List.of(stay("lp1", 700_000, "BI", "Breakfast Included")))
        .given(staySearchClient)
        .search(any());
    String token = accessToken("sub-search-ai-picks");
    holdPlan();
    long searchId = startedId(token);
    offers(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.aiPicks").value(nullValue()));
    planGate.countDown();
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    String offers =
        offers(token, searchId)
            .andExpect(jsonPath("$.result.aiPicks.status").value("READY"))
            .andExpect(jsonPath("$.result.aiPicks.summary").value("오사카 2박 조합입니다."))
            .andExpect(jsonPath("$.result.aiPicks.combinations.length()").value(1))
            .andExpect(jsonPath("$.result.aiPicks.combinations[0].rank").value(1))
            .andExpect(jsonPath("$.result.aiPicks.combinations[0].title").value("가성비 조합"))
            .andExpect(jsonPath("$.result.aiPicks.combinations[0].reason").value("가장 싼 항공과 숙소입니다."))
            .andExpect(
                jsonPath("$.result.aiPicks.combinations[0].stay.breakfastIncluded").value(true))
            .andExpect(jsonPath("$.result.aiPicks.combinations[0].totalAmount").value(1_080_000))
            .andExpect(jsonPath("$.result.aiPicks.combinations[0].budgetGap").value(-80_000))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(id(offers, "$.result.aiPicks.combinations[0].flightOfferId"))
        .isEqualTo(id(offers, "$.result.flights[0].flightOfferId"));

    // 상태 칸이 생기기 전에 끝난 버전은 저장된 조합으로 상태를 정한다
    jdbc.update("UPDATE search_versions SET ai_pick_status = NULL WHERE search_id = ?", searchId);
    offers(token, searchId).andExpect(jsonPath("$.result.aiPicks.status").value("READY"));
    jdbc.update(
        "DELETE FROM search_options WHERE search_version_id IN"
            + " (SELECT id FROM search_versions WHERE search_id = ?)",
        searchId);
    offers(token, searchId).andExpect(jsonPath("$.result.aiPicks.status").value("FAILED"));
  }

  @Test
  void 취향_정보가_없으면_AI를_부르지_않고_나중에_관심사를_등록해도_상태가_그대로다() throws Exception {
    given(agentClient.plan(any())).willReturn(plan(null, null, null, List.of()));
    String token = accessToken("sub-search-no-taste");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    verify(agentClient, never()).recommend(any());
    offers(token, searchId)
        .andExpect(jsonPath("$.result.flights.length()").value(2))
        .andExpect(jsonPath("$.result.notices").value(not(hasItem(containsString("AI 추천")))))
        .andExpect(jsonPath("$.result.aiPicks.status").value("NO_TASTE"))
        .andExpect(jsonPath("$.result.aiPicks.combinations").value(empty()));
    combination(token, searchId).andExpect(status().isOk());

    mockMvc
        .perform(
            put("/users/me/profile")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"nickname":"나중여행자","birthYear":1994,"interests":["RELAXATION"],
                     "agreements":{"termsOfService":true,"privacyCollection":true}}
                    """))
        .andExpect(status().isOk());
    offers(token, searchId).andExpect(jsonPath("$.result.aiPicks.status").value("NO_TASTE"));
  }

  /** 요청한 날은 예산(100만 원)을 넘고, 하루 뒤에 떠나면 40만 원짜리 항공이 있다. 요청한 날 항공이 셋이라 날짜를 넓혀 찾지는 않는다. */
  private void overBudgetUntilNextDay() {
    List<SearchClientResDTO.FlightOffer> flights =
        List.of(
            flight("NH", "NH862", 920_000),
            flight("KE", "KE703", 900_000),
            flight("OZ", "OZ112", 910_000),
            flight("LJ", "LJ201", 400_000, 31));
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
  }

  @Test
  void 예산을_넘으면_하루_옮긴_대안을_주고_고르면_조합이_바뀐다() throws Exception {
    overBudgetUntilNextDay();
    given(agentClient.nextActions(any()))
        .willThrow(new GeneralException(TripErrorCode.AGENT_UNAVAILABLE));
    String token = accessToken("sub-search-alternative");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(31);
    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            // 대안은 순위 목록에 섞이지 않는다
            .andExpect(jsonPath("$.result.flights.length()").value(3))
            .andExpect(jsonPath("$.result.moreFlights").value(empty()))
            .andExpect(jsonPath("$.result.alternatives.length()").value(1))
            .andExpect(jsonPath("$.result.alternativesNotice").value(containsString("날짜를 조정하면")))
            // 모두 예산을 넘으면 가장 싼 숙소가 1순위다
            .andExpect(jsonPath("$.result.flights[0].stays[0].hotelId").value("lp2"))
            .andExpect(jsonPath("$.result.alternatives[0].rank").value(1))
            .andExpect(jsonPath("$.result.alternatives[0].kind").value("DEPART_LATER"))
            .andExpect(jsonPath("$.result.alternatives[0].title").value("하루 늦게 떠나면 예산 안입니다."))
            .andExpect(
                jsonPath("$.result.alternatives[0].flight.outbound.flightNo").value("LJ 201"))
            .andExpect(jsonPath("$.result.alternatives[0].flight.priceAmount").value(400_000))
            .andExpect(
                jsonPath("$.result.alternatives[0].stay.checkIn").value(departure.toString()))
            .andExpect(jsonPath("$.result.alternatives[0].stay.nights").value(2))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    long total = id(offers, "$.result.alternatives[0].totalAmount");
    assertThat(total)
        .isEqualTo(400_000 + id(offers, "$.result.alternatives[0].stay.priceAmount"))
        .isLessThanOrEqualTo(BUDGET);
    assertThat(id(offers, "$.result.alternatives[0].budgetGap")).isEqualTo(BUDGET - total);

    // 고르기 전에는 요청한 날짜의 1순위가 기본 조합이다
    combination(token, searchId)
        .andExpect(
            jsonPath("$.result.flight.flightOfferId")
                .value(id(offers, "$.result.flights[0].flightOfferId")));
    changeCombination(
            token,
            searchId,
            "{\"flightOfferId\":"
                + id(offers, "$.result.alternatives[0].flight.flightOfferId")
                + ",\"stayOfferId\":"
                + id(offers, "$.result.alternatives[0].stay.stayOfferId")
                + "}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.totalAmount").value(total));
  }

  @Test
  void 검색하는_동안_한_일을_진행_상태로_차례로_준다() throws Exception {
    overBudgetUntilNextDay();
    given(agentClient.nextActions(any()))
        .willReturn(new AgentClientResDTO.NextActions(List.of("DEPART_LATER")));
    String token = accessToken("sub-search-activity");
    DocumentContext done = awaitFinished(token, startedId(token));

    List<String> texts = done.read("$.result.activities[*].text");
    assertThat(texts)
        .startsWith("문장에서 여행 조건을 찾는 중입니다.")
        .containsSubsequence(
            "항공편 3개를 찾았습니다. 숙소를 확인하는 중입니다.",
            "예산 안 조합이 없어 날짜를 바꿔도 되는지 확인하는 중입니다.",
            "하루 늦게 떠나는 일정을 찾는 중입니다.",
            "날짜를 바꿔 예산 안 조합 1개를 찾았습니다.")
        .contains("AI가 취향에 맞는 조합을 고르는 중입니다.");
    assertThat(texts.get(1)).endsWith("까지 항공과 숙소를 찾는 중입니다.");
    List<String> times = done.read("$.result.activities[*].at");
    assertThat(times).hasSameSizeAs(texts).doesNotContainNull();
  }

  @Test
  void 과정을_읽지_못해도_진행_상태는_준다() throws Exception {
    String token = accessToken("sub-search-activity-unreadable");
    long searchId = startedId(token);
    awaitFinished(token, searchId);

    jdbc.execute("ALTER TABLE search_activities RENAME TO search_activities_hidden");
    try {
      progress(token, searchId)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.result.status").value("COMPLETED"))
          .andExpect(jsonPath("$.result.destinationCity").value("오사카"))
          .andExpect(jsonPath("$.result.activities").value(empty()));
    } finally {
      jdbc.execute("ALTER TABLE search_activities_hidden RENAME TO search_activities");
    }
  }

  @Test
  void 취소와_겹친_과정은_취소가_끝난_뒤_저장하지_않는다() throws Exception {
    holdPlan();
    long searchId = startedId(accessToken("sub-search-activity-cancel"));
    Long versionId =
        jdbc.queryForObject(
            "SELECT id FROM search_versions WHERE search_id = ?", Long.class, searchId);

    CompletableFuture<Integer> inserting;
    try (Connection cancel = jdbc.getDataSource().getConnection();
        Statement statement = cancel.createStatement()) {
      cancel.setAutoCommit(false);
      statement.execute("SELECT 1 FROM search_versions WHERE id = " + versionId + " FOR UPDATE");
      statement.execute(
          "UPDATE search_versions SET status = 'CANCELED', completed_at = now() WHERE id = "
              + versionId);
      inserting =
          CompletableFuture.supplyAsync(
              () -> activityRepository.insertIfInProgress(versionId, "늦은 과정", Instant.now()));
      Thread.sleep(300);
      assertThat(inserting).isNotDone();
      cancel.commit();
      cancel.setAutoCommit(true);
    }

    assertThat(inserting.get(5, TimeUnit.SECONDS)).isZero();
  }

  @Test
  void AI가_날짜를_바꾸면_안_된다고_하면_대안을_주지_않는다() throws Exception {
    overBudgetUntilNextDay();
    given(agentClient.nextActions(any())).willReturn(new AgentClientResDTO.NextActions(List.of()));
    String token = accessToken("sub-search-alternative-fixed");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    offers(token, searchId)
        .andExpect(jsonPath("$.result.flights.length()").value(3))
        .andExpect(jsonPath("$.result.alternatives").value(empty()));

    ArgumentCaptor<AgentClientReqDTO.NextActions> request =
        ArgumentCaptor.forClass(AgentClientReqDTO.NextActions.class);
    verify(agentClient).nextActions(request.capture());
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);
    assertThat(request.getValue().prompt()).isNotBlank();
    assertThat(request.getValue().departureDate()).isEqualTo(departure.toString());
    assertThat(request.getValue().options())
        .extracting(
            AgentClientReqDTO.ActionOption::action, AgentClientReqDTO.ActionOption::departureDate)
        .containsExactly(
            tuple("DEPART_EARLIER", departure.minusDays(1).toString()),
            tuple("DEPART_LATER", departure.plusDays(1).toString()),
            tuple("ONE_NIGHT_LESS", departure.toString()));
  }

  @Test
  void 자동_결제를_켠_검색은_예산을_넘어도_대안을_찾지_않는다() throws Exception {
    overBudgetUntilNextDay();
    holdPlan();
    String token = accessToken("sub-search-alternative-auto");
    long searchId = startedId(token);
    autoPayment(searchId);
    planGate.countDown();
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    offers(token, searchId)
        .andExpect(jsonPath("$.result.flights.length()").value(3))
        .andExpect(jsonPath("$.result.alternatives").value(empty()))
        .andExpect(jsonPath("$.result.alternativesNotice").value(nullValue()));
  }

  /** 순위와 기본 조합은 AI가 성공했을 때와 같고, AI 추천 조합과 요약만 없다. */
  private void assertCompletedWithoutAiPick(String token, long searchId) throws Exception {
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");
    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.flights.length()").value(2))
            .andExpect(jsonPath("$.result.notices").value(hasItem(containsString("AI 추천을 만들지 못해"))))
            .andExpect(jsonPath("$.result.aiPicks.status").value("FAILED"))
            .andExpect(jsonPath("$.result.aiPicks.summary").value(nullValue()))
            .andExpect(jsonPath("$.result.aiPicks.combinations").value(empty()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    combination(token, searchId)
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.result.flight.flightOfferId")
                .value(id(offers, "$.result.flights[0].flightOfferId")))
        .andExpect(
            jsonPath("$.result.stay.stayOfferId")
                .value(id(offers, "$.result.flights[0].stays[0].stayOfferId")));
    assertThat(
            jdbc.queryForObject(
                """
                SELECT (SELECT count(*) FROM search_options o WHERE o.search_version_id = v.id)
                       || ' ' || (v.summary IS NULL)::text
                FROM search_versions v WHERE v.search_id = ?
                """,
                String.class,
                searchId))
        .isEqualTo("0 true");
  }

  @Test
  void 검색이_끝나거나_실패하면_켜_둔_자동_결제에_알린다() throws Exception {
    String token = accessToken("sub-search-auto-payment");
    holdPlan();
    long completed = startedId(token);
    long first = autoPayment(completed);
    planGate.countDown();
    awaitFinished(token, completed);
    // 이 서버는 기능을 꺼 두었다(기본값). 견적을 받지 않고 끝낸다.
    assertThat(awaitAutoPayment(first)).isEqualTo("SKIPPED FEATURE_OFF true");
    mockMvc
        .perform(
            get("/searches/" + completed + "/versions/1/auto-payment")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.autoPayment.reason").value("FEATURE_OFF"));
    mockMvc
        .perform(
            get("/searches/" + completed + "/versions/2/auto-payment")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_2"));

    CountDownLatch gate = new CountDownLatch(1);
    given(agentClient.plan(any()))
        .willAnswer(invocation -> {
          gate.await(10, TimeUnit.SECONDS);
          return plan();
        });
    willReturn(List.of()).given(flightSearchClient).search(any());
    long failed = startedId(token);
    long second = autoPayment(failed);
    gate.countDown();
    awaitFinished(token, failed);
    assertThat(awaitAutoPayment(second)).isEqualTo("SKIPPED SEARCH_FAILED false");
  }

  /** 켜기 확인을 거치지 않고, 그 검색에 자동 결제를 켠 것처럼 행을 넣는다. */
  private long autoPayment(long searchId) {
    return jdbc.queryForObject(
        """
        INSERT INTO auto_payments (user_id, search_id, search_version_no, status, charge,
            traveler_ids, personal_info_agreed_at, created_at, updated_at)
        SELECT user_id, id, 1, 'PREPARING', 'NONE', '{1,2}', now(), now(), now()
        FROM searches WHERE id = ? RETURNING id
        """,
        Long.class,
        searchId);
  }

  private String autoPaymentStatus(long id) {
    return jdbc.queryForObject(
        "SELECT concat_ws(' ', status, reason) FROM auto_payments WHERE id = ?", String.class, id);
  }

  private String awaitAutoPayment(long id) throws Exception {
    String now = null;
    for (int i = 0; i < 100; i++) {
      now =
          jdbc.queryForObject(
              "SELECT concat_ws(' ', status, reason, (notice_deadline_at IS NOT NULL)::text)"
                  + " FROM auto_payments WHERE id = ?",
              String.class,
              id);
      if (!now.startsWith("PREPARING")) {
        return now;
      }
      Thread.sleep(50);
    }
    return now;
  }

  @Test
  void 캐시에서_꺼낸_요금이_섞이면_요금_조회_시각은_그중_가장_오래된_시각이다() throws Exception {
    // 합성 데이터: KE 요금만 5시간 전에 조회해 캐시에 있던 것처럼 조회 시각을 붙인다
    Instant cachedAt = Instant.now().minus(Duration.ofHours(5)).truncatedTo(ChronoUnit.SECONDS);
    List<SearchClientResDTO.FlightOffer> flights =
        List.of(
            flight("NH", "NH862", 420_000), flight("KE", "KE703", 380_000).withFetchedAt(cachedAt));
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
    String token = accessToken("sub-search-cached-fare");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    String versionBody =
        version(token, searchId)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(Instant.parse(JsonPath.read(versionBody, "$.result.priceCheckedAt")))
        .isEqualTo(cachedAt);
    String offers =
        offers(token, searchId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.flights[0].outbound.flightNo").value("KE 703"))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(Instant.parse(JsonPath.read(offers, "$.result.priceCheckedAt"))).isEqualTo(cachedAt);
    long keId = id(offers, "$.result.flights[0].flightOfferId");
    long nhId = id(offers, "$.result.flights[1].flightOfferId");
    assertThat(flightOfferRepository.findById(keId).orElseThrow().getFetchedAt())
        .isEqualTo(cachedAt);
    assertThat(flightOfferRepository.findById(nhId).orElseThrow().getFetchedAt()).isAfter(cachedAt);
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

  @Test
  void 수정_요청으로_다시_찾으면_새_버전에서_바뀐_줄과_새로_찾은_숙소를_표시한다() throws Exception {
    String token = accessToken("sub-search-revise");
    long searchId = startedId(token);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    // 두 번째 검색: 예산이 80만 원으로 바뀌고, 숙소 셋(lp3 · lp4 · lp5)이 새로 나온다. 가장 비싼 lp5는 더보기 숙소다.
    AgentClientResDTO.Plan base = plan();
    AgentClientResDTO.Requirements r = base.requirements();
    AgentClientResDTO.Plan revised =
        new AgentClientResDTO.Plan(
            base.promptId(),
            new AgentClientResDTO.Requirements(
                r.origin(),
                r.destination(),
                r.departureDate(),
                r.returnDate(),
                r.travelers(),
                800_000L,
                r.purpose(),
                r.coreTravelGoal(),
                r.desiredSatisfaction(),
                r.minTravelerRating(),
                r.accommodationPreferences(),
                r.transportPreferences(),
                r.departurePeriod(),
                r.additionalCities()),
            base.geminiCalled(),
            base.promptTokens(),
            base.outputTokens());
    given(agentClient.plan(any()))
        .willAnswer(invocation -> {
          planGate.await(10, TimeUnit.SECONDS);
          return revised;
        });
    given(staySearchClient.search(any()))
        .willReturn(
            List.of(
                stay("lp2", 250_000, "RO", "Room Only"),
                stay("lp3", 200_000, "RO", "Room Only"),
                stay("lp4", 270_000, "RO", "Room Only"),
                stay("lp5", 290_000, "RO", "Room Only")));

    revise(token, searchId, "{\"revisionRequest\":\"  예산 80만 원으로  \"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.searchId").value(searchId))
        .andExpect(jsonPath("$.result.versionNo").value(2))
        .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"));

    // 돌고 있는 동안에는 또 보낼 수 없다
    revise(token, searchId, "{\"revisionRequest\":\"하루 늦게\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_1"));
    start(token, START)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_1"));
    versions(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result[*].versionNo").value(contains(2, 1)))
        .andExpect(jsonPath("$.result[0].status").value("IN_PROGRESS"))
        .andExpect(jsonPath("$.result[0].revisionRequest").value("예산 80만 원으로"))
        .andExpect(jsonPath("$.result[1].status").value("COMPLETED"))
        .andExpect(jsonPath("$.result[1].revisionRequest").isEmpty());

    planGate.countDown();
    assertThat(awaitFinished(token, searchId, 2).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");

    // AI 문장 해석에는 처음 문장 뒤에 수정 요청이 붙어 간다
    ArgumentCaptor<AgentClientReqDTO.Plan> sent =
        ArgumentCaptor.forClass(AgentClientReqDTO.Plan.class);
    verify(agentClient, atLeastOnce()).plan(sent.capture());
    assertThat(sent.getValue().prompt())
        .startsWith("다음 달 오사카 2박 3일, 2명, 100만 원")
        .endsWith("\n1. 예산 80만 원으로");
    assertThat(sent.getValue().accommodationPrompt()).isEqualTo("역 근처 조식 포함");

    // 요청 표: 예산 줄만 바뀌었다
    mockMvc
        .perform(
            get("/searches/" + searchId + "/versions/2").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.latest").value(true))
        .andExpect(jsonPath("$.result.revisionRequest").value("예산 80만 원으로"))
        .andExpect(
            jsonPath("$.result.changeSummary")
                .value("바꾼 조건: 예산 항공 + 숙소 1,000,000원 이하 → 항공 + 숙소 800,000원 이하"))
        .andExpect(
            jsonPath("$.result.conditions[?(@.label == '예산')].changed").value(contains(true)))
        .andExpect(
            jsonPath("$.result.conditions[?(@.label == '구간')].changed").value(contains(false)))
        .andExpect(jsonPath("$.result.conditions[?(@.changed == true)]").value(hasSize(1)));
    version(token, searchId).andExpect(jsonPath("$.result.latest").value(false));

    // 결과 화면: 추천 자리에서는 앞 버전 추천에 없던 호텔만 새로 찾음. 더보기 숙소는 판단하지 않아 비어 있다.
    mockMvc
        .perform(
            get("/searches/" + searchId + "/versions/2/offers")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.versionNo").value(2))
        .andExpect(jsonPath("$.result.budgetAmount").value(800_000))
        .andExpect(
            jsonPath("$.result.flights[0].stays[*].hotelId").value(contains("lp3", "lp2", "lp4")))
        .andExpect(
            jsonPath("$.result.flights[0].stays[*].isNew").value(contains(true, false, true)))
        .andExpect(jsonPath("$.result.flights[0].moreStays[*].hotelId").value(contains("lp5")))
        .andExpect(jsonPath("$.result.flights[0].moreStays[0].isNew").isEmpty());

    versions(token, searchId).andExpect(jsonPath("$.result[0].status").value("COMPLETED"));
    revise(token, searchId, "{\"revisionRequest\":\" \"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  // ---- 가짜 데이터 ----

  private void holdPlan() {
    given(agentClient.plan(any()))
        .willAnswer(invocation -> {
          planGate.await(10, TimeUnit.SECONDS);
          return plan();
        });
  }

  /** 목적지와 날짜, 인원을 말하지 않은 문장의 해석. */
  private static AgentClientResDTO.Plan vaguePlan() {
    return new AgentClientResDTO.Plan(
        "prompt_1",
        new AgentClientResDTO.Requirements(
            "서울", null, null, null, null, BUDGET, "휴식", null, null, null, null, null, null, null),
        true,
        100,
        20);
  }

  private static AgentClientResDTO.Plan plan() {
    return plan("휴식", "맛집", "편하게", List.of("역 근처"));
  }

  private static AgentClientResDTO.Plan plan(
      String purpose, String goal, String satisfaction, List<String> stayPreferences) {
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
            purpose,
            goal,
            satisfaction,
            null,
            stayPreferences,
            List.of(),
            "morning",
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
    return flight(owner, number, Money.krw(krw), daysLater);
  }

  private static SearchClientResDTO.FlightOffer flight(
      String owner, String number, Money price, int daysLater) {
    LocalDateTime out = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(daysLater).atTime(9, 0);
    LocalDateTime back = out.plusDays(2).withHour(18);
    return new SearchClientResDTO.FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        owner,
        owner + " Airways",
        price,
        null,
        List.of(slice("GMP", "KIX", number, out), slice("KIX", "GMP", number + "R", back)),
        1);
  }

  /**
   * 운항 항공사가 아닌 회사가 판 운임(예: Hahn Air가 판 제주항공 편). {@code number} 앞 두 글자가 편명 · 운항 항공사다. 일정은 {@link
   * #flight(String, String, long)}와 같다.
   */
  private static SearchClientResDTO.FlightOffer soldBy(
      String owner, String ownerName, String number, String carrierName, long krw) {
    LocalDateTime out = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30).atTime(9, 0);
    LocalDateTime back = out.plusDays(2).withHour(18);
    return new SearchClientResDTO.FlightOffer(
        "DUFFEL_TEST",
        "off_" + number,
        owner,
        ownerName,
        Money.krw(krw),
        null,
        List.of(
            operatedSlice("GMP", "KIX", number, carrierName, out),
            operatedSlice("KIX", "GMP", number + "R", carrierName, back)),
        1);
  }

  private static SearchClientResDTO.FlightSlice operatedSlice(
      String from, String to, String number, String carrierName, LocalDateTime departs) {
    LocalDateTime arrives = departs.plusMinutes(110);
    String carrier = number.substring(0, 2);
    return new SearchClientResDTO.FlightSlice(
        from,
        to,
        departs,
        arrives,
        Duration.ofMinutes(110),
        List.of(
            new SearchClientResDTO.FlightSegment(
                number, carrier, carrierName, carrier, carrierName, from, to, departs, arrives)));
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

  /** 좌표·주소를 주지 않는 공급사(SerpApi 등)처럼 만든다. */
  private static SearchClientResDTO.StayOffer unlocated(SearchClientResDTO.StayOffer offer) {
    return new SearchClientResDTO.StayOffer(
        offer.source(),
        offer.hotelId(),
        offer.offerId(),
        offer.name(),
        offer.stars(),
        offer.reviewScore(),
        offer.reviewCount(),
        null,
        null,
        null,
        offer.roomName(),
        offer.boardType(),
        offer.boardName(),
        offer.refundable(),
        offer.taxesIncluded(),
        offer.price(),
        offer.photoUrl(),
        offer.freeCancelUntil(),
        offer.fetchedAt());
  }

  // ---- 되묻기 ----

  private static final String ASK_BACK_START =
      """
      {"flightSentence":"여행 가고 싶어","staySentence":"","experienceSentence":"","askBack":true}
      """;

  private long askedSearch(String token) throws Exception {
    given(agentClient.plan(any())).willReturn(vaguePlan());
    long searchId = startedId(token, ASK_BACK_START);
    assertThat(awaitFinished(token, searchId).read("$.result.status", String.class))
        .isEqualTo("NEEDS_INPUT");
    return searchId;
  }

  @Test
  void 되묻기를_켜면_부족한_조건을_질문하고_검색하지_않는다() throws Exception {
    String token = accessToken("ask-back");
    long searchId = askedSearch(token);

    progress(token, searchId)
        .andExpect(jsonPath("$.result.progressStep").value("PARSING"))
        .andExpect(jsonPath("$.result.failureCode").value(nullValue()))
        .andExpect(jsonPath("$.result.completedAt").value(nullValue()))
        .andExpect(jsonPath("$.result.providerNames").value(empty()))
        .andExpect(
            jsonPath("$.result.questions[*].kind")
                .value(contains("DESTINATION", "DATES", "TRAVELERS")))
        .andExpect(jsonPath("$.result.questions[0].choices[*].destinationCityCode", hasItem("OSA")))
        .andExpect(jsonPath("$.result.questions[1].choices", hasSize(3)))
        .andExpect(jsonPath("$.result.questions[1].choices[0].departureDate").isNotEmpty())
        .andExpect(jsonPath("$.result.questions[2].choices[1].travelers").value(2));
    offers(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("NEEDS_INPUT"))
        .andExpect(jsonPath("$.result.flights").value(empty()));
    verify(flightSearchClient, never()).search(any());
    verify(agentClient, never()).recommend(any());
    assertThat(
            jdbc.queryForObject(
                "SELECT pending_requirements FROM search_versions WHERE search_id = ?",
                String.class,
                searchId))
        .contains("휴식");
  }

  @Test
  void 되묻기를_켜지_않으면_지금처럼_실패로_끝난다() throws Exception {
    String token = accessToken("ask-back-off");
    given(agentClient.plan(any())).willReturn(vaguePlan());
    DocumentContext progress = awaitFinished(token, startedId(token));

    assertThat(progress.read("$.result.status", String.class)).isEqualTo("FAILED");
    assertThat(progress.read("$.result.failureCode", String.class))
        .isEqualTo(SearchErrorCode.DESTINATION_REQUIRED.getCode());
    assertThat(progress.read("$.result.questions.length()", Integer.class)).isZero();
  }

  @Test
  void 되묻기를_켜도_조건이_충분하면_바로_검색한다() throws Exception {
    String token = accessToken("ask-back-enough");
    long searchId = startedId(token, ASK_BACK_START);
    DocumentContext progress = awaitFinished(token, searchId);

    assertThat(progress.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    assertThat(progress.read("$.result.questions.length()", Integer.class)).isZero();
  }

  @Test
  void 답을_기다리는_검색은_취소할_수_있고_서버가_다시_떠도_남는다() throws Exception {
    String token = accessToken("ask-back-cancel");
    long searchId = askedSearch(token);

    staleSearchCleaner.failInterruptedSearches();
    progress(token, searchId).andExpect(jsonPath("$.result.status").value("NEEDS_INPUT"));

    cancel(token, searchId)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.status").value("CANCELED"));
    progress(token, searchId).andExpect(jsonPath("$.result.questions").value(empty()));
    cancel(token, searchId).andExpect(jsonPath("$.code").value("SEARCH409_2"));
  }

  @Test
  void 답을_기다리는_동안_새_검색을_시작할_수_있고_수정_요청을_보내면_기다리던_버전은_취소된다() throws Exception {
    String token = accessToken("ask-back-revise");
    long searchId = askedSearch(token);

    given(agentClient.plan(any())).willReturn(plan());
    assertThat(awaitFinished(token, startedId(token)).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");
    progress(token, searchId).andExpect(jsonPath("$.result.status").value("NEEDS_INPUT"));

    revise(token, searchId, "{\"revisionRequest\":\"오사카로 다음 달에\"}").andExpect(status().isOk());
    assertThat(awaitFinished(token, searchId, 2).read("$.result.status", String.class))
        .isEqualTo("COMPLETED");
    progress(token, searchId).andExpect(jsonPath("$.result.status").value("CANCELED"));
  }

  // ---- 되묻기 답변 ----

  @Test
  void 답하면_문장을_다시_해석하지_않고_같은_버전으로_검색을_끝낸다() throws Exception {
    String token = accessToken("answer");
    long searchId = askedSearch(token);
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);

    answer(token, searchId, answerBody("OSA", departure, departure.plusDays(2), 2))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.versionNo").value(1))
        .andExpect(jsonPath("$.result.status").value("IN_PROGRESS"));
    DocumentContext progress = awaitFinished(token, searchId);
    assertThat(progress.<List<String>>read("$.result.activities[*].text"))
        .startsWith("문장에서 여행 조건을 찾는 중입니다.", "답해 주신 조건으로 검색을 이어 갑니다.");

    assertThat(progress.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    assertThat(progress.read("$.result.destinationCity", String.class)).isEqualTo("오사카");
    assertThat(progress.read("$.result.adultCount", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.questions.length()", Integer.class)).isZero();
    offers(token, searchId).andExpect(jsonPath("$.result.budgetAmount").value(BUDGET));
    verify(agentClient, times(1)).plan(any());

    answer(token, searchId, answerBody("OSA", departure, null, 2))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SEARCH409_3"));
  }

  @Test
  void 답이_틀리면_거절하고_계속_기다린다() throws Exception {
    String token = accessToken("answer-invalid");
    long searchId = askedSearch(token);
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    LocalDate departure = today.plusDays(30);

    refuseAnswer(token, searchId, "{}", "SEARCH422_4");
    refuseAnswer(token, searchId, answerBody("PAR", departure, null, 2), "SEARCH422_1");
    refuseAnswer(token, searchId, answerBody("SEL", departure, null, 2), "SEARCH422_5");
    refuseAnswer(token, searchId, answerBody("OSA", null, null, 2), "SEARCH422_2");
    refuseAnswer(token, searchId, answerBody("OSA", today.minusDays(1), null, 2), "SEARCH422_3");
    refuseAnswer(token, searchId, answerBody("OSA", departure, departure, 2), "SEARCH422_3");
    refuseAnswer(token, searchId, answerBody("OSA", departure, null, 10), "SEARCH422_6");
    refuseAnswer(token, searchId, answerBody("OSA", departure, null, 0), "COMMON400_1");

    progress(token, searchId)
        .andExpect(jsonPath("$.result.status").value("NEEDS_INPUT"))
        .andExpect(jsonPath("$.result.questions", hasSize(3)));
    answer(accessToken("answer-other"), searchId, answerBody("OSA", departure, null, 2))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
  }

  @Test
  void 다른_검색이_진행_중이면_답할_수_없다() throws Exception {
    String token = accessToken("answer-busy");
    long searchId = askedSearch(token);
    willAnswer(
            invocation -> {
              planGate.await(10, TimeUnit.SECONDS);
              return plan();
            })
        .given(agentClient)
        .plan(any());
    long running = startedId(token);

    refuseAnswer(
        token,
        searchId,
        answerBody("OSA", LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30), null, 2),
        "SEARCH409_1");
    planGate.countDown();
    awaitFinished(token, running);
  }

  @Test
  void 답은_하루_횟수에_세지_않고_비운_값은_기본값으로_검색한다() throws Exception {
    String token = accessToken("answer-limit");
    long searchId = 0;
    for (int i = 0; i < 3; i++) { // 하루 한도 3번을 모두 쓴다
      searchId = askedSearch(token);
    }
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);

    answer(token, searchId, answerBody("OSA", departure, null, null)).andExpect(status().isOk());
    DocumentContext progress = awaitFinished(token, searchId);

    assertThat(progress.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    assertThat(progress.read("$.result.nights", Integer.class)).isEqualTo(2);
    assertThat(progress.read("$.result.adultCount", Integer.class)).isEqualTo(1);
  }

  @Test
  void 답한_뒤_수정_요청을_보내면_답한_조건도_함께_해석한다() throws Exception {
    String token = accessToken("answer-revise");
    long searchId = askedSearch(token);
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);
    answer(token, searchId, answerBody("OSA", departure, departure.plusDays(2), 2))
        .andExpect(status().isOk());
    awaitFinished(token, searchId);

    given(agentClient.plan(any())).willReturn(plan());
    revise(token, searchId, "{\"revisionRequest\":\"예산은 150만 원으로\"}").andExpect(status().isOk());
    awaitFinished(token, searchId, 2);

    ArgumentCaptor<AgentClientReqDTO.Plan> plans =
        ArgumentCaptor.forClass(AgentClientReqDTO.Plan.class);
    verify(agentClient, times(2)).plan(plans.capture());
    assertThat(plans.getValue().prompt())
        .contains("여행 가고 싶어", "목적지 오사카, 출발일 " + departure, "인원 2명", "1. 예산은 150만 원으로");
  }

  @Test
  void 답을_기다리는_검색은_최근_검색에서_다시_열_수_있다() throws Exception {
    String token = accessToken("answer-recent");
    long searchId = askedSearch(token);

    mockMvc
        .perform(get("/searches").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result[0].searchId").value(searchId))
        .andExpect(jsonPath("$.result[0].status").value("NEEDS_INPUT"));
  }

  @Test
  void 삼십_분_동안_답이_없으면_실패로_끝낸다() throws Exception {
    String token = accessToken("answer-expired");
    long searchId = askedSearch(token);

    askedMinutesAgo(searchId, 29);
    unansweredSearchExpirer.expire();
    progress(token, searchId).andExpect(jsonPath("$.result.status").value("NEEDS_INPUT"));

    askedMinutesAgo(searchId, 31);
    LocalDate departure = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);
    refuseAnswer(token, searchId, answerBody("OSA", departure, null, 2), "SEARCH410_1");
    unansweredSearchExpirer.expire();
    progress(token, searchId)
        .andExpect(jsonPath("$.result.status").value("FAILED"))
        .andExpect(jsonPath("$.result.failureCode").value("SEARCH410_1"))
        .andExpect(jsonPath("$.result.failureReason").isNotEmpty())
        .andExpect(jsonPath("$.result.completedAt").isNotEmpty())
        .andExpect(jsonPath("$.result.questions").value(empty()));
  }

  private void askedMinutesAgo(long searchId, int minutes) {
    jdbc.update(
        "UPDATE search_versions SET asked_at = now() - make_interval(mins => ?) WHERE search_id = ?",
        minutes,
        searchId);
  }

  private void refuseAnswer(String token, long searchId, String body, String code)
      throws Exception {
    answer(token, searchId, body).andExpect(jsonPath("$.code").value(code));
  }

  private static String answerBody(
      String city, LocalDate departure, LocalDate returnDate, Integer travelers) {
    return "{\"destinationCityCode\":\"%s\",\"departureDate\":%s,\"returnDate\":%s,\"travelers\":%s}"
        .formatted(city, quoted(departure), quoted(returnDate), travelers);
  }

  private static String quoted(LocalDate date) {
    return date == null ? null : "\"" + date + "\"";
  }

  private ResultActions answer(String token, long searchId, String body) throws Exception {
    return mockMvc.perform(
        post(versionPath(searchId) + "/answers")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  // ---- 저장한 조건으로 다시 검색(조건부 자동 결제) ----

  @Test
  void 저장한_조건으로_다시_검색하면_문장을_다시_해석하지_않고_AI도_부르지_않는다() throws Exception {
    String token = accessToken("sub-watch-criteria");
    long sourceId = startedId(token);
    awaitFinished(token, sourceId);
    // 날이 지나 같은 문장이 다른 날짜로 읽히더라도 처음 정한 날짜로 찾아야 한다.
    clearInvocations(agentClient);

    long watchId = watchSearch(token, sourceId, 700_000);
    DocumentContext watched = awaitFinished(token, watchId);

    assertThat(watched.read("$.result.status", String.class)).isEqualTo("COMPLETED");
    DocumentContext source = awaitFinished(token, sourceId);
    for (String field : List.of("departDateFrom", "returnDate", "adultCount", "destinationCity")) {
      Object expected = source.read("$.result." + field);
      Object actual = watched.read("$.result." + field);
      assertThat(actual).as(field).isEqualTo(expected);
    }
    version(token, watchId).andExpect(jsonPath("$.result.budgetAmount").value(700_000));
    verifyNoInteractions(agentClient);
  }

  @Test
  void 다시_검색하는_동안에도_새_검색을_시작할_수_있고_최근_검색에는_나오지_않는다() throws Exception {
    String token = accessToken("sub-watch-parallel");
    long sourceId = startedId(token);
    awaitFinished(token, sourceId);
    CountDownLatch gate = new CountDownLatch(1);
    willAnswer(
            invocation -> {
              gate.await(10, TimeUnit.SECONDS);
              return List.of(flight("KE", "KE703", 380_000));
            })
        .given(flightSearchClient)
        .search(any());
    try {
      long watchId = watchSearch(token, sourceId, 700_000);
      long userSearchId = startedId(token);
      start(token, START).andExpect(jsonPath("$.code").value("SEARCH409_1"));
      gate.countDown();
      awaitFinished(token, watchId);
      awaitFinished(token, userSearchId);

      String recent =
          mockMvc
              .perform(get("/searches").header("Authorization", "Bearer " + token))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString(StandardCharsets.UTF_8);
      assertThat(recent)
          .contains("\"searchId\":" + sourceId)
          .doesNotContain("\"searchId\":" + watchId + ",");
    } finally {
      gate.countDown();
    }
  }

  @Test
  void 목표가_이하의_조합이_있으면_골라_두고_없으면_가장_싼_가격만_알려_준다() throws Exception {
    String token = accessToken("sub-watch-choose");
    long sourceId = startedId(token);
    awaitFinished(token, sourceId);

    // 가장 싼 조합은 항공 38만 원 + 숙소 25만 원이다.
    long exact = watchSearch(token, sourceId, 630_000);
    awaitFinished(token, exact);
    assertThat(choose(exact, 630_000))
        .isEqualTo(new SearchWatchService.Match(Money.krw(630_000), true));
    combination(token, exact).andExpect(jsonPath("$.result.totalAmount").value(630_000));

    long tooLow = watchSearch(token, sourceId, 629_999);
    awaitFinished(token, tooLow);
    assertThat(choose(tooLow, 629_999))
        .isEqualTo(new SearchWatchService.Match(Money.krw(630_000), false));
  }

  @Test
  void 날짜를_넓혀_찾은_항공편은_목표가보다_싸도_고르지_않는다() throws Exception {
    String token = accessToken("sub-watch-dates");
    long sourceId = startedId(token);
    awaitFinished(token, sourceId);
    long watchId = watchSearch(token, sourceId, 700_000);
    awaitFinished(token, watchId);
    // 결과 화면이 하루 뒤 항공편을 보여 준 것과 같은 상태.
    jdbc.update(
        "UPDATE search_flight_offers SET outbound_departing_at = outbound_departing_at + interval '1 day'"
            + " WHERE search_version_id = (SELECT id FROM search_versions WHERE search_id = ?)",
        watchId);

    assertThat(choose(watchId, 700_000)).isEqualTo(new SearchWatchService.Match(null, false));
  }

  @Test
  void 원하는_시간대나_리뷰_점수를_지키지_못한_후보도_고르지_않는다() throws Exception {
    String token = accessToken("sub-watch-conditions");
    long sourceId = startedId(token);
    awaitFinished(token, sourceId);
    long watchId = watchSearch(token, sourceId, 700_000);
    awaitFinished(token, watchId);

    jdbc.update(
        "UPDATE search_versions SET depart_time_from = '00:00', depart_time_to = '00:01' WHERE search_id = ?",
        watchId);
    assertThat(choose(watchId, 700_000).matched()).isFalse();
    jdbc.update(
        "UPDATE search_versions SET depart_time_from = NULL, depart_time_to = NULL,"
            + " min_review_score = 10 WHERE search_id = ?",
        watchId);
    assertThat(choose(watchId, 700_000).matched()).isFalse();
  }

  private long watchSearch(String token, long sourceId, long target) throws Exception {
    long userId = userId(token);
    return transaction.execute(tx ->
        searchWatchService
            .start(userId, sourceId, 1, Money.krw(target), Instant.now())
            .orElseThrow());
  }

  private SearchWatchService.Match choose(long searchId, long target) {
    return transaction.execute(tx -> searchWatchService.choose(searchId, 1, Money.krw(target)));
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

  private DocumentContext awaitFinished(String token, long searchId, int versionNo)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (true) {
      String body =
          mockMvc
              .perform(
                  get("/searches/" + searchId + "/versions/" + versionNo + "/progress")
                      .header("Authorization", "Bearer " + token))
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
    return startedId(token, START);
  }

  private long startedId(String token, String request) throws Exception {
    String body =
        start(token, request)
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

  private ResultActions versions(String token, long searchId) throws Exception {
    return mockMvc.perform(
        get("/searches/" + searchId + "/versions").header("Authorization", "Bearer " + token));
  }

  private ResultActions revise(String token, long searchId, String body) throws Exception {
    return mockMvc.perform(
        post("/searches/" + searchId + "/versions")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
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

  private long userId(String token) throws Exception {
    return id(
        mockMvc
            .perform(get("/users/me").header("Authorization", "Bearer " + token))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8),
        "$.result.userId");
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
