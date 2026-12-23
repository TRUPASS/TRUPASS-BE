package com.trupass.core.domain.place;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.PlaceRatingClient;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.WalkRouteClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.place.service.PlaceRecommendationService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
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
 * FE 장소 화면 흐름: 로그인 → (검색이 끝나 조합이 고른 상태) → 장소 추천 요청 → 최근 추천 읽기 → 수정 요청. 끝난 검색은 JDBC로 넣고, 웹 검색 · AI
 * 선정 · 후기 검색만 가짜로 바꾼다. 장소 조회와 저장은 실제 DB(Testcontainers)로 한다.
 */
@SpringBootTest(properties = "trupass.places.daily-limit=3")
@AutoConfigureMockMvc
@Testcontainers
class PlaceRecommendationFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final double HOTEL_LAT = 35.7126;
  private static final double HOTEL_LON = 139.7792;
  private static final String EXPERIENCE = "미술관과 건축물 탐방";

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redisTemplate;
  @Autowired PlaceRecommendationService recommendationService;

  @MockitoBean GoogleAuthClient googleAuthClient;
  @MockitoBean PlaceWebSearchClients webSearchClients;
  @MockitoBean ReviewLinkClient reviewLinkClient;
  @MockitoBean LinkPreviewClient linkPreviewClient;
  @MockitoBean PlaceImageClient placeImageClient;
  @MockitoBean PlaceSelectionClient selectionClient;

  /** 장소 사진(Google Places). 따로 정하지 않으면 꺼져 있다({@code enabled()}가 false). */
  @MockitoBean PlaceMapPhotoClient mapPhotoClient;

  /** 평점 · 도보 경로(Google Maps). 따로 정하지 않으면 꺼져 있다. */
  @MockitoBean PlaceRatingClient ratingClient;

  @MockitoBean WalkRouteClient walkRouteClient;

  /** 가짜 후기 검색이 받은 검색어 */
  private final List<String> reviewQueries = new CopyOnWriteArrayList<>();

  private final PlaceWebSearchClient fakeEngine =
      new PlaceWebSearchClient() {
        @Override
        public String engine() {
          return "tavily";
        }

        @Override
        public boolean configured() {
          return true;
        }

        @Override
        public List<PlaceClientResDTO.WebDocument> search(PlaceClientReqDTO.WebSearch request) {
          String q = request.query();
          if (q.contains("美術館")) {
            return List.of(
                doc("https://a.test/museums", "上野の美術館めぐり", "国立西洋美術館はル・コルビュジエの設計"),
                doc("https://tabelog.com/tokyo/x", "上野ランチ", "国立西洋美術館の帰りに"));
          }
          if (q.contains("観光")) {
            return List.of(doc("https://b.test/zoo", "上野観光", "上野動物園と上野恩賜公園を歩く"));
          }
          if (q.contains("グルメ")) {
            return List.of(doc("https://c.test/ramen", "上野グルメ10選", "博多ラーメン長浜や 上野店 は深夜まで"));
          }
          return List.of();
        }
      };

  /**
   * 끝난 검색 한 건(버전 1)과 고른 조합의 숙소. {@code otherStayId}는 좌표가 있는 다른 숙소, {@code noLocationStayId}는 좌표가 없는
   * 숙소.
   */
  private record CompletedSearch(
      long userId,
      long searchId,
      long versionId,
      long stayId,
      long otherStayId,
      long noLocationStayId) {}

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM places");
    place("r-sight-1", "国立西洋美術館", "SIGHT", "art_museum", 35.7154, 139.7758, 0.99, 2, "台東区上野公園7-7");
    place("r-sight-2", "上野の森美術館", "SIGHT", "art_museum", 35.7123, 139.7744, 0.95, 2, null);
    place("r-sight-3", "上野動物園", "SIGHT", "zoo", 35.7164, 139.7713, 0.8, 1, null);
    place(
        "r-food-1",
        "養老乃瀧",
        "FOOD",
        "japanese_restaurant",
        35.7128,
        139.7793,
        0.95,
        1,
        "東京都台東区上野6丁目3-14");
    place(
        "r-food-2",
        "博多ラーメン長浜や 上野店",
        "FOOD",
        "ramen_restaurant",
        35.7160,
        139.7792,
        0.8,
        1,
        "上野6-1-6");
    place(
        "r-shop-1",
        "エキュート上野",
        "SHOPPING",
        "shopping_mall",
        35.7138,
        139.7770,
        0.9,
        1,
        "台東区上野7丁目1-1");
    place("r-shop-2", "アトレ上野", "SHOPPING", "shopping_mall", 35.7140, 139.7768, 0.9, 1, null);

    reviewQueries.clear();
    given(webSearchClients.configured(isNull())).willReturn(Optional.of(fakeEngine));
    given(webSearchClients.configuredEngines()).willReturn(List.of("mock", "tavily"));
    given(reviewLinkClient.search(any()))
        .willAnswer(invocation -> {
          PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
          reviewQueries.add(request.query());
          return List.of(
              new PlaceClientResDTO.ReviewLink(
                  "https://blog.naver.com/" + Math.abs(request.query().hashCode()),
                  request.query() + " 후기",
                  "요약",
                  "blog.naver.com",
                  "https://search1.kakaocdn.net/thumb.jpg",
                  null));
        });
    given(linkPreviewClient.imageOf(anyString())).willReturn(Optional.empty());
    given(placeImageClient.search(anyString()))
        .willAnswer(invocation -> Optional.of(photo(invocation.getArgument(0), "")));
    given(selectionClient.enabled()).willReturn(true);
    // agent는 받은 후보 key로 고른다: 요청 맞춤 = 국립서양미술관, 명소 = 동물원, 음식점 = 라멘집(후보에 있을 때만). 쇼핑은 고르지 않는다.
    given(selectionClient.select(any()))
        .willAnswer(invocation -> {
          PlaceClientReqDTO.Selection request = invocation.getArgument(0);
          List<PlaceClientResDTO.SelectionPick> picks = new ArrayList<>();
          keyOf(request, "fit", "国立西洋美術館")
              .ifPresent(key ->
                  picks.add(
                      new PlaceClientResDTO.SelectionPick(
                          key, "fit", "국립서양미술관", "미술관", "르 코르뷔지에가 설계한 본관", "건축물 탐방", List.of(1))));
          keyOf(request, "sight", "上野動物園")
              .ifPresent(key ->
                  picks.add(
                      new PlaceClientResDTO.SelectionPick(
                          key, "sight", "우에노 동물원", "동물원", "우에노 관광 글에 나오는 동물원", null, List.of())));
          keyOf(request, "food", "博多ラーメン長浜や 上野店")
              .ifPresent(key ->
                  picks.add(
                      new PlaceClientResDTO.SelectionPick(
                          key, "food", "하카타 라멘 나가하마야", "라멘집", "늦게까지 여는 라멘집", null, List.of())));
          return new PlaceClientResDTO.Selection(
              List.of("미술관", "건축물 탐방"), "우에노", picks, true, 1500, 300);
        });
  }

  @Test
  void 고른_숙소_주변_장소를_추천해_저장하고_최근_추천으로_다시_읽는다() throws Exception {
    String token = accessToken("sub-place-flow");
    CompletedSearch search = completedSearch("sub-place-flow");

    recommend(token, search, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.searchId").value(search.searchId()))
        .andExpect(jsonPath("$.result.versionNo").value(1))
        .andExpect(jsonPath("$.result.recommendationNo").value(1))
        .andExpect(jsonPath("$.result.hotel.name").value("우에노 스테이 인"))
        .andExpect(jsonPath("$.result.hotel.latitude").value(HOTEL_LAT))
        .andExpect(jsonPath("$.result.hotel.current").value(true))
        .andExpect(jsonPath("$.result.area").value("上野"))
        .andExpect(jsonPath("$.result.areaKo").value("우에노"))
        .andExpect(jsonPath("$.result.request").value(EXPERIENCE))
        .andExpect(jsonPath("$.result.revisions", empty()))
        .andExpect(jsonPath("$.result.phrases", contains("미술관", "건축물 탐방")))
        .andExpect(jsonPath("$.result.selectedBy").value("LLM"))
        .andExpect(jsonPath("$.result.notices", empty()))
        .andExpect(jsonPath("$.result.dataNotice", containsString("Overture Maps Foundation")))
        .andExpect(jsonPath("$.result.groups[*].key", contains("fit", "sight", "food", "shopping")))
        .andExpect(jsonPath("$.result.groups[0].sub").value("미술관 · 건축물 탐방"))
        .andExpect(jsonPath("$.result.groups[0].places[0].no").value(1))
        .andExpect(jsonPath("$.result.groups[0].places[0].name").value("국립서양미술관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].localName").value("国立西洋美術館"))
        .andExpect(jsonPath("$.result.groups[0].places[0].kind").value("미술관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].why").value("르 코르뷔지에가 설계한 본관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].fit").value("건축물 탐방"))
        .andExpect(jsonPath("$.result.groups[0].places[0].walk").value("도보 약 8분"))
        .andExpect(jsonPath("$.result.groups[0].places[0].distance").value("437m"))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].mapUrl")
                .value(startsWith("https://www.google.com/maps/search/?api=1&query=")))
        .andExpect(jsonPath("$.result.groups[1].places[0].name").value("우에노 동물원"))
        .andExpect(jsonPath("$.result.groups[2].places[0].name").value("하카타 라멘 나가하마야"))
        // AI가 고르지 않은 쇼핑은 점수 순으로 채우고, 이름은 현지 표기 그대로다
        .andExpect(jsonPath("$.result.groups[3].places", hasSize(2)))
        .andExpect(jsonPath("$.result.groups[3].places[*].kind", contains("쇼핑몰", "쇼핑몰")))
        .andExpect(jsonPath("$.result.placeCount").value(5))
        // 후기: 한국어 이름으로 찾은 것을 그대로 보여 준다
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews[0].title").value("도쿄 국립서양미술관 후기"))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].reviews[0].thumbnailSource").value("search"))
        // 대표 사진: 후기와 같은 검색어로 찾은 것을 그대로 보여 준다
        .andExpect(
            jsonPath("$.result.groups[0].places[0].photoUrl")
                .value(photo("도쿄 국립서양미술관", "").imageUrl()))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].photoThumbnailUrl")
                .value(photo("도쿄 국립서양미술관", "").thumbnailUrl()))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].photoPageUrl")
                .value(photo("도쿄 국립서양미술관", "").pageUrl()))
        // 근거: 발췌 없이 제목·링크만, 타베로그는 LINK_ONLY
        .andExpect(
            jsonPath(
                "$.result.sources[?(@.siteName == 'tabelog.com')].usage", contains("LINK_ONLY")))
        .andExpect(jsonPath("$.result.sources[0].snippet").doesNotExist())
        .andExpect(jsonPath("$.result.sourceSummary.placeData").value("Overture Maps"))
        .andExpect(jsonPath("$.result.sourceSummary.webEngine").value("tavily"))
        .andExpect(jsonPath("$.result.sourceSummary.reviewCount").value(5))
        .andExpect(jsonPath("$.result.sourceSummary.reviewSites", contains("blog.naver.com")));

    assertThat(reviewQueries).contains("도쿄 국립서양미술관", "도쿄 우에노 동물원", "도쿄 エキュート上野");
    ArgumentCaptor<PlaceClientReqDTO.Selection> sent =
        ArgumentCaptor.forClass(PlaceClientReqDTO.Selection.class);
    verify(selectionClient).select(sent.capture());
    assertThat(sent.getValue().city()).isEqualTo("도쿄");
    assertThat(sent.getValue().request()).isEqualTo(EXPERIENCE);
    assertThat(sent.getValue().revision()).isNull();

    // 다시 읽으면 저장한 그대로다(웹 검색 · AI를 다시 부르지 않는다).
    clearInvocations(selectionClient, reviewLinkClient);
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(1))
        .andExpect(jsonPath("$.result.selectedBy").value("LLM"))
        .andExpect(jsonPath("$.result.hotel.current").value(true))
        .andExpect(jsonPath("$.result.groups[0].places[0].name").value("국립서양미술관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", hasSize(1)))
        .andExpect(jsonPath("$.result.groups[0].places[0].evidenceNos", hasItem(1)))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].photoUrl")
                .value(photo("도쿄 국립서양미술관", "").imageUrl()))
        .andExpect(jsonPath("$.result.placeCount").value(5));
    verify(selectionClient, never()).select(any());
    verify(reviewLinkClient, never()).search(any());
  }

  @Test
  void 후기를_다시_찾을_때_사진도_바꾸고_사진_검색이_실패한_장소는_앞_사진을_지운다() throws Exception {
    String token = accessToken("sub-place-photo");
    CompletedSearch search = completedSearch("sub-place-photo");
    recommend(token, search, null).andExpect(status().isOk());

    expireReviews(search);
    // 미술관은 사진 검색이 실패하고, 동물원은 결과가 없고, 나머지는 새 사진이다
    willAnswer(
            invocation -> {
              String query = invocation.getArgument(0);
              if (query.equals("도쿄 국립서양미술관")) {
                throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
              }
              if (query.equals("도쿄 우에노 동물원")) {
                return Optional.empty();
              }
              return Optional.of(photo(query, "new-"));
            })
        .given(placeImageClient)
        .search(anyString());

    // 응답과 다시 읽은 값이 같다(저장도 했다)
    for (int i = 0; i < 2; i++) {
      latest(token, search)
          .andExpect(status().isOk())
          // 사진 검색이 실패한 미술관은 앞 사진을 남기지 않는다
          .andExpect(jsonPath("$.result.groups[0].places[0].photoUrl").value(nullValue()))
          .andExpect(jsonPath("$.result.groups[0].places[0].photoThumbnailUrl").value(nullValue()))
          .andExpect(jsonPath("$.result.groups[0].places[0].photoPageUrl").value(nullValue()))
          .andExpect(jsonPath("$.result.groups[1].places[0].photoUrl").value(nullValue()))
          .andExpect(jsonPath("$.result.groups[1].places[0].photoThumbnailUrl").value(nullValue()))
          .andExpect(
              jsonPath("$.result.groups[2].places[0].photoUrl")
                  .value(photo("도쿄 하카타 라멘 나가하마야", "new-").imageUrl()))
          // 사진 검색 실패는 후기 실패 안내에 넣지 않는다
          .andExpect(jsonPath("$.result.notices", empty()));
    }
  }

  @Test
  void 추천_장소의_평점과_실제_도보_시간을_따로_받고_저장하지_않는다() throws Exception {
    String token = accessToken("sub-place-map-info");
    CompletedSearch search = completedSearch("sub-place-map-info");
    mapInfo(token, search)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PLACE404_2"));
    recommend(token, search, null).andExpect(status().isOk());

    // 켜지 않은 서버에서는 빈 목록이다
    mapInfo(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.walkNotice").value(nullValue()))
        .andExpect(jsonPath("$.result.places", empty()));
    verify(ratingClient, never()).rating(anyString(), anyDouble(), anyDouble());

    given(ratingClient.enabled()).willReturn(true);
    given(walkRouteClient.enabled()).willReturn(true);
    given(ratingClient.rating(anyString(), anyDouble(), anyDouble())).willReturn(Optional.empty());
    given(ratingClient.rating("国立西洋美術館", 35.7154, 139.7758))
        .willReturn(
            Optional.of(
                new PlaceClientResDTO.MapRating(4.5, 9214, "https://maps.google.com/?cid=1")));
    // 동물원 평점은 실패해도 도보 시간은 나온다
    given(ratingClient.rating("上野動物園", 35.7164, 139.7713))
        .willThrow(new GeneralException(PlaceErrorCode.MAP_INFO_FAILED));
    given(walkRouteClient.walk(any(), any()))
        .willReturn(
            Map.of(
                0, new PlaceClientResDTO.WalkRoute(541, 652),
                1, new PlaceClientResDTO.WalkRoute(20, 15)));

    mapInfo(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(1))
        .andExpect(jsonPath("$.result.attribution").value("Google Maps"))
        .andExpect(jsonPath("$.result.walkNotice", containsString("베타")))
        .andExpect(jsonPath("$.result.places", hasSize(2)))
        .andExpect(jsonPath("$.result.places[0].no").value(1))
        .andExpect(jsonPath("$.result.places[0].rating").value(4.5))
        .andExpect(jsonPath("$.result.places[0].ratingCount").value(9214))
        .andExpect(jsonPath("$.result.places[0].ratingUrl").value("https://maps.google.com/?cid=1"))
        .andExpect(jsonPath("$.result.places[0].walkMinutes").value(10))
        .andExpect(jsonPath("$.result.places[0].walk").value("도보 10분"))
        .andExpect(jsonPath("$.result.places[0].distance").value("652m"))
        .andExpect(jsonPath("$.result.places[1].rating").value(nullValue()))
        .andExpect(jsonPath("$.result.places[1].walk").value("도보 1분"));

    // 추천 응답의 어림값은 그대로다
    latest(token, search).andExpect(jsonPath("$.result.groups[0].places[0].walk").value("도보 약 8분"));

    // 도보 경로가 통째로 실패하면 평점만 준다
    given(walkRouteClient.walk(any(), any()))
        .willThrow(new GeneralException(PlaceErrorCode.SEARCH_TIMEOUT));
    mapInfo(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.walkNotice").value(nullValue()))
        .andExpect(jsonPath("$.result.places", hasSize(1)))
        .andExpect(jsonPath("$.result.places[0].walk").value(nullValue()));

    // 남의 검색은 볼 수 없다
    mapInfo(accessToken("sub-place-map-info-other"), search)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
  }

  @Test
  void 이미지_검색으로_사진을_못_찾은_장소는_Google_Maps_사진을_응답에만_채우고_저장하지_않는다() throws Exception {
    String token = accessToken("sub-place-map-photo");
    CompletedSearch search = completedSearch("sub-place-map-photo");
    // 미술관만 이미지 검색 결과가 없고, 후기에는 썸네일이 없다
    willAnswer(
            invocation -> {
              String query = invocation.getArgument(0);
              return query.equals("도쿄 국립서양미술관") ? Optional.empty() : Optional.of(photo(query, ""));
            })
        .given(placeImageClient)
        .search(anyString());
    willAnswer(
            invocation -> {
              PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
              return List.of(
                  new PlaceClientResDTO.ReviewLink(
                      "https://blog.naver.com/" + Math.abs(request.query().hashCode()),
                      request.query() + " 후기",
                      "요약",
                      "blog.naver.com",
                      null,
                      null));
            })
        .given(reviewLinkClient)
        .search(any());
    String photoName = "places/ChIJtest_Place-01/photos/AbCd_ef-123";
    String photoUri = "https://lh3.googleusercontent.com/place-photos/flow-test=s480";
    String photoPage = "https://www.google.com/maps/place/?photo=flow-test";
    given(mapPhotoClient.enabled()).willReturn(true);
    given(mapPhotoClient.placeId(anyString(), anyDouble(), anyDouble()))
        .willReturn(Optional.of("ChIJtest_Place-01"));
    given(mapPhotoClient.firstPhoto("ChIJtest_Place-01"))
        .willReturn(
            Optional.of(new PlaceClientResDTO.MapPhotoRef(photoName, photoPage, "Test Author")));
    given(mapPhotoClient.photoUri(photoName, 480)).willReturn(Optional.of(photoUri));

    // 새로 추천할 때도, 저장한 추천을 다시 읽을 때도 같다
    recommend(token, search, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].name").value("국립서양미술관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoUrl").value(photoUri))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoThumbnailUrl").value(nullValue()))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoPageUrl").value(photoPage))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoSource").value("GOOGLE_MAPS"))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoAuthor").value("Test Author"))
        // 이미지 검색으로 찾은 사진은 그대로다
        .andExpect(
            jsonPath("$.result.groups[1].places[0].photoUrl")
                .value(photo("도쿄 우에노 동물원", "").imageUrl()))
        .andExpect(jsonPath("$.result.groups[1].places[0].photoSource").value("IMAGE_SEARCH"))
        .andExpect(jsonPath("$.result.groups[1].places[0].photoAuthor").value(nullValue()));
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].photoUrl").value(photoUri))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoSource").value("GOOGLE_MAPS"))
        .andExpect(jsonPath("$.result.groups[0].places[0].photoAuthor").value("Test Author"));

    // 사진이 없는 장소는 미술관 하나뿐이라 그 장소만, 현지 이름과 좌표로 찾는다
    verify(mapPhotoClient, times(1)).placeId(anyString(), anyDouble(), anyDouble());
    verify(mapPhotoClient).placeId("国立西洋美術館", 35.7154, 139.7758);
    // 두 번째 응답은 서버 메모리의 결과를 써서 유료 호출이 한 번뿐이다
    verify(mapPhotoClient, times(1)).photoUri(photoName, 480);
    // Google 사진 정보는 DB에 쓰지 않는다
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM place_recommendation_items i"
                    + " JOIN place_recommendations r ON r.id = i.recommendation_id"
                    + " WHERE r.search_version_id = ? AND i.name = '国立西洋美術館'"
                    + " AND i.photo_url IS NULL AND i.photo_thumbnail_url IS NULL"
                    + " AND i.photo_page_url IS NULL",
                Integer.class,
                search.versionId()))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM place_recommendation_items"
                    + " WHERE photo_url LIKE '%googleusercontent%'"
                    + " OR photo_page_url LIKE '%google.com/maps/place%'",
                Integer.class))
        .isZero();
  }

  private static PlaceClientResDTO.PlaceImage photo(String query, String tag) {
    int id = Math.abs(query.hashCode());
    return new PlaceClientResDTO.PlaceImage(
        "https://img.example/" + tag + id + ".jpg",
        "https://search1.kakaocdn.net/" + tag + id,
        "https://blog.example/" + tag + id);
  }

  @Test
  void 수정_요청은_앞서_보낸_수정_요청에_이어_붙이고_하루_횟수를_넘으면_거절한다() throws Exception {
    String token = accessToken("sub-place-revise");
    CompletedSearch search = completedSearch("sub-place-revise");

    recommend(token, search, null).andExpect(status().isOk());
    recommend(token, search, "{\"revisionRequest\":\"조용한 곳 위주로\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(2))
        .andExpect(jsonPath("$.result.revisions", contains("조용한 곳 위주로")));
    recommend(token, search, "{\"revisionRequest\":\"  라멘집도 넣어 줘 \"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(3))
        .andExpect(jsonPath("$.result.revisions", contains("조용한 곳 위주로", "라멘집도 넣어 줘")));

    ArgumentCaptor<PlaceClientReqDTO.Selection> sent =
        ArgumentCaptor.forClass(PlaceClientReqDTO.Selection.class);
    verify(selectionClient, org.mockito.Mockito.times(3)).select(sent.capture());
    assertThat(sent.getAllValues())
        .extracting(PlaceClientReqDTO.Selection::revision)
        .containsExactly(null, "1. 조용한 곳 위주로", "1. 조용한 곳 위주로\n2. 라멘집도 넣어 줘");

    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(3));

    // 하루 3번(테스트 설정)을 넘으면 거절한다
    recommend(token, search, null)
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("PLACE429_1"));
    recommend(token, search, "{\"revisionRequest\":\"" + "가".repeat(301) + "\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  @Test
  void 조합의_숙소를_바꾸면_최근_추천이_지금_숙소_기준이_아니라고_알린다() throws Exception {
    String token = accessToken("sub-place-stay");
    CompletedSearch search = completedSearch("sub-place-stay");
    recommend(token, search, null).andExpect(status().isOk());

    jdbc.update(
        "UPDATE search_combinations SET stay_offer_id = ? WHERE search_version_id = ?",
        search.otherStayId(),
        search.versionId());

    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.hotel.name").value("우에노 스테이 인"))
        .andExpect(jsonPath("$.result.hotel.current").value(false));
    recommend(token, search, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(2))
        .andExpect(jsonPath("$.result.hotel.name").value("오카치마치 호텔"))
        .andExpect(jsonPath("$.result.hotel.current").value(true));
  }

  @Test
  void 후기는_정해_둔_시간이_지나면_지우고_다시_찾는다() throws Exception {
    String token = accessToken("sub-place-reviews");
    CompletedSearch search = completedSearch("sub-place-reviews");
    recommend(token, search, null).andExpect(status().isOk());

    expireReviews(search);
    // 앞에서 답을 정해 둔 mock이라 given(mock.search(..)) 대신 willAnswer(..).given(mock) 꼴로 바꾼다.
    willAnswer(
            invocation -> {
              PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
              reviewQueries.add(request.query());
              return List.of(
                  new PlaceClientResDTO.ReviewLink(
                      "https://brunch.co.kr/" + Math.abs(request.query().hashCode()),
                      request.query() + " 새 후기",
                      "요약",
                      "brunch.co.kr",
                      null,
                      null));
            })
        .given(reviewLinkClient)
        .search(any());
    reviewQueries.clear();

    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.result.groups[0].places[0].reviews[0].title").value("도쿄 국립서양미술관 새 후기"))
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", hasSize(1)))
        .andExpect(jsonPath("$.result.sourceSummary.reviewSites", contains("brunch.co.kr")));
    assertThat(reviewQueries).hasSize(5);
    Timestamp fetchedAt =
        jdbc.queryForObject(
            "SELECT reviews_fetched_at FROM place_recommendations WHERE search_version_id = ?",
            Timestamp.class,
            search.versionId());
    assertThat(fetchedAt.toInstant()).isAfter(Instant.now().minus(1, ChronoUnit.MINUTES));
    // 다시 찾을 시각은 하루 뒤
    assertThat(expireAt(search))
        .isAfter(Instant.now().plus(23, ChronoUnit.HOURS))
        .isBefore(Instant.now().plus(25, ChronoUnit.HOURS));
    assertThat(reviewRows(search)).isEqualTo(5);

    // 방금 찾았으면 다시 찾지 않는다
    reviewQueries.clear();
    latest(token, search).andExpect(status().isOk());
    assertThat(reviewQueries).isEmpty();
  }

  @Test
  void 후기를_다시_찾다_실패하면_후기를_비우고_안내한_뒤_10분_뒤에_다시_찾는다() throws Exception {
    String token = accessToken("sub-place-review-fail");
    CompletedSearch search = completedSearch("sub-place-review-fail");
    recommend(token, search, null).andExpect(status().isOk());

    expireReviews(search);
    willThrow(new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED))
        .given(reviewLinkClient)
        .search(any());
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", empty()))
        .andExpect(jsonPath("$.result.sourceSummary.reviewCount").value(0))
        .andExpect(jsonPath("$.result.notices", contains("후기 검색에 실패한 장소가 5곳 있습니다.")));
    assertThat(reviewRows(search)).isZero();
    // 하루가 아니라 10분 뒤에 다시 찾는다
    assertThat(expireAt(search))
        .isAfter(Instant.now().plus(9, ChronoUnit.MINUTES))
        .isBefore(Instant.now().plus(11, ChronoUnit.MINUTES));

    // 다시 찾을 시각 전에는 부르지 않고, 저장된 실패 안내를 그대로 보여 준다
    clearInvocations(reviewLinkClient);
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.notices", contains("후기 검색에 실패한 장소가 5곳 있습니다.")));
    verify(reviewLinkClient, never()).search(any());

    // 10분이 지나 다시 찾는 데 성공하면 후기가 돌아오고 안내가 사라진다(저장된 안내가 남지 않는다)
    expireReviews(search);
    willAnswer(
            invocation -> {
              PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
              return List.of(
                  new PlaceClientResDTO.ReviewLink(
                      "https://blog.naver.com/again-" + Math.abs(request.query().hashCode()),
                      request.query() + " 후기",
                      "요약",
                      "blog.naver.com",
                      "https://search1.kakaocdn.net/thumb.jpg",
                      null));
            })
        .given(reviewLinkClient)
        .search(any());
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", hasSize(1)))
        .andExpect(jsonPath("$.result.notices", empty()));
    assertThat(reviewRows(search)).isEqualTo(5);
  }

  @Test
  void 처음_추천할_때_후기_검색에_실패하면_안내하고_10분_뒤에_다시_찾는다() throws Exception {
    willThrow(new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED))
        .given(reviewLinkClient)
        .search(any());
    String token = accessToken("sub-place-review-fail-post");
    CompletedSearch search = completedSearch("sub-place-review-fail-post");

    recommend(token, search, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", empty()))
        .andExpect(jsonPath("$.result.notices", contains("후기 검색에 실패한 장소가 5곳 있습니다.")));
    assertThat(
            jdbc.queryForObject(
                "SELECT review_failures FROM place_recommendations WHERE search_version_id = ?",
                Integer.class,
                search.versionId()))
        .isEqualTo(5);
    assertThat(expireAt(search))
        .isAfter(Instant.now().plus(9, ChronoUnit.MINUTES))
        .isBefore(Instant.now().plus(11, ChronoUnit.MINUTES));
  }

  @Test
  void 수정_요청에_제어_문자가_있으면_횟수를_세지_않고_400이다() throws Exception {
    String token = accessToken("sub-place-control");
    CompletedSearch search = completedSearch("sub-place-control");

    recommend(token, search, "{\"revisionRequest\":\"조용한 곳\\u0000\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    assertThat(rateCount(search)).isZero();
    verify(selectionClient, never()).select(any());
    // 줄바꿈 · 탭은 받는다
    recommend(token, search, "{\"revisionRequest\":\"조용한 곳\\n라멘집\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.revisions", contains("조용한 곳 라멘집")));
  }

  @Test
  void 후기를_다시_찾을_때_동시에_읽으면_한_요청만_다시_찾고_다른_요청은_저장된_후기를_쓴다() throws Exception {
    accessToken("sub-place-review-race");
    CompletedSearch search = completedSearch("sub-place-review-race");
    recommendationService.recommend(search.userId(), search.searchId(), 1, null);
    expireReviews(search);

    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger();
    willAnswer(
            invocation -> {
              PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
              calls.incrementAndGet();
              entered.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return List.of(
                  new PlaceClientResDTO.ReviewLink(
                      "https://brunch.co.kr/race-" + Math.abs(request.query().hashCode()),
                      request.query() + " 새 후기",
                      "요약",
                      "brunch.co.kr",
                      null,
                      null));
            })
        .given(reviewLinkClient)
        .search(any());

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<PlaceResDTO.Recommendation> refreshing =
          pool.submit(() -> recommendationService.latest(search.userId(), search.searchId(), 1));
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      // 다시 찾는 중에 온 요청은 차례를 잡지 못하고 저장된(이전) 후기를 바로 돌려준다
      PlaceResDTO.Recommendation other =
          recommendationService.latest(search.userId(), search.searchId(), 1);
      assertThat(other.groups().getFirst().places().getFirst().reviews())
          .extracting(PlaceResDTO.Review::title)
          .containsExactly("도쿄 국립서양미술관 후기");

      release.countDown();
      PlaceResDTO.Recommendation refreshed = refreshing.get(20, TimeUnit.SECONDS);
      assertThat(refreshed.groups().getFirst().places().getFirst().reviews())
          .extracting(PlaceResDTO.Review::title)
          .containsExactly("도쿄 국립서양미술관 새 후기");
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    // 장소 5곳을 한 번씩만 찾았다(두 요청이 함께 찾지 않았다)
    assertThat(calls.get()).isEqualTo(5);
    assertThat(reviewRows(search)).isEqualTo(5);
  }

  @Test
  void 같은_버전에_동시에_추천을_요청하면_뒤의_요청은_AI를_부르지_않고_횟수도_쓰지_않은_채_거절한다() throws Exception {
    accessToken("sub-place-double");
    CompletedSearch search = completedSearch("sub-place-double");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    PlaceClientResDTO.Selection empty =
        new PlaceClientResDTO.Selection(List.of(), null, List.of(), true, 1, 1);
    willAnswer(
            invocation -> {
              entered.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return empty;
            })
        .given(selectionClient)
        .select(any());

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<PlaceResDTO.Recommendation> first =
          pool.submit(
              () -> recommendationService.recommend(search.userId(), search.searchId(), 1, null));
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(
              () -> recommendationService.recommend(search.userId(), search.searchId(), 1, null))
          .isInstanceOfSatisfying(
              GeneralException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.RECOMMENDATION_CONFLICT));

      release.countDown();
      assertThat(first.get(20, TimeUnit.SECONDS).recommendationNo()).isEqualTo(1);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    verify(selectionClient, org.mockito.Mockito.times(1)).select(any());
    assertThat(rateCount(search)).isEqualTo(1);
    // 끝나면 잠금이 풀려 다시 요청할 수 있다
    given(selectionClient.select(any())).willReturn(empty);
    assertThat(
            recommendationService
                .recommend(search.userId(), search.searchId(), 1, null)
                .recommendationNo())
        .isEqualTo(2);
  }

  @Test
  void 수정_요청은_최근_5개만_적용하고_응답에도_적용한_것만_보여_준다() throws Exception {
    String token = accessToken("sub-place-revisions");
    CompletedSearch search = completedSearch("sub-place-revisions");
    // 앞서 보낸 수정 요청 6개(추천 6번)를 바로 넣어 둔다
    jdbc.update(
        """
        INSERT INTO place_recommendations (search_version_id, recommendation_no, stay_offer_id,
          hotel_name, latitude, longitude, city_code, revision_request, selected_by, engine,
          data_release, created_at, review_failures, reviews_expire_at)
        SELECT ?, n, ?, '우에노 스테이 인', 35.7126, 139.7792, 'TYO', '수정 ' || n, 'RULE', 'mock',
          '2026-11-18.0', now(), 0, now() + interval '1 day'
        FROM generate_series(1, 6) AS n
        """,
        search.versionId(),
        search.stayId());

    recommend(token, search, "{\"revisionRequest\":\"수정 7\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.recommendationNo").value(7))
        .andExpect(
            jsonPath("$.result.revisions", contains("수정 3", "수정 4", "수정 5", "수정 6", "수정 7")));
    ArgumentCaptor<PlaceClientReqDTO.Selection> sent =
        ArgumentCaptor.forClass(PlaceClientReqDTO.Selection.class);
    verify(selectionClient).select(sent.capture());
    assertThat(sent.getValue().revision()).isEqualTo("1. 수정 3\n2. 수정 4\n3. 수정 5\n4. 수정 6\n5. 수정 7");
    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.revisions", hasSize(5)));
  }

  /** 후기를 다시 찾을 시각을 지나게 하고, 찾은 시각도 이틀 전으로 돌려 다시 찾았는지 볼 수 있게 한다. */
  private void expireReviews(CompletedSearch search) {
    jdbc.update(
        """
        UPDATE place_recommendations SET reviews_expire_at = ?, reviews_fetched_at = ?
        WHERE search_version_id = ?
        """,
        Timestamp.from(Instant.now().minus(1, ChronoUnit.MINUTES)),
        Timestamp.from(Instant.now().minus(2, ChronoUnit.DAYS)),
        search.versionId());
  }

  private Instant expireAt(CompletedSearch search) {
    return jdbc.queryForObject(
            """
            SELECT reviews_expire_at FROM place_recommendations
            WHERE search_version_id = ? ORDER BY recommendation_no DESC LIMIT 1
            """,
            Timestamp.class,
            search.versionId())
        .toInstant();
  }

  private int reviewRows(CompletedSearch search) {
    return jdbc.queryForObject(
        """
        SELECT count(*) FROM place_recommendation_reviews r
        JOIN place_recommendation_items i ON i.id = r.item_id
        JOIN place_recommendations p ON p.id = i.recommendation_id
        WHERE p.search_version_id = ?
        """,
        Integer.class,
        search.versionId());
  }

  /** 이 사용자의 하루 장소 추천 수(날짜 키를 모두 더한다. 테스트가 한국 자정을 넘겨도 맞는다). */
  private long rateCount(CompletedSearch search) {
    long total = 0;
    for (String key : redisTemplate.keys("place:rate:" + search.userId() + ":*")) {
      String value = redisTemplate.opsForValue().get(key);
      total += value == null ? 0 : Long.parseLong(value);
    }
    return total;
  }

  @Test
  void AI_선정이_실패하면_점수_순으로_고른_결과를_저장하고_안내한다() throws Exception {
    willThrow(new GeneralException(PlaceErrorCode.SELECTION_FAILED))
        .given(selectionClient)
        .select(any());
    String token = accessToken("sub-place-rule");
    CompletedSearch search = completedSearch("sub-place-rule");

    recommend(token, search, null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.selectedBy").value("RULE"))
        .andExpect(jsonPath("$.result.areaKo").doesNotExist())
        .andExpect(jsonPath("$.result.phrases", empty()))
        .andExpect(jsonPath("$.result.notices", contains("AI 장소 선정에 실패해 점수 순으로 골랐습니다.")))
        .andExpect(jsonPath("$.result.groups[0].places[0].name").value("国立西洋美術館"))
        .andExpect(jsonPath("$.result.groups[0].places[0].kind").value("미술관"))
        .andExpect(jsonPath("$.result.groups[0].places[0].fit").value("미술관"));

    latest(token, search)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.selectedBy").value("RULE"))
        .andExpect(jsonPath("$.result.notices", contains("AI 장소 선정에 실패해 점수 순으로 골랐습니다.")));
  }

  @Test
  void 추천이_없거나_남의_검색_조합이_없는_버전_좌표가_없는_숙소는_거절한다() throws Exception {
    String token = accessToken("sub-place-errors");
    CompletedSearch search = completedSearch("sub-place-errors");

    latest(token, search)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PLACE404_2"));

    String other = accessToken("sub-place-other");
    recommend(other, search, null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));
    latest(other, search)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("SEARCH404_1"));

    mockMvc
        .perform(post("/searches/" + search.searchId() + "/versions/1/places"))
        .andExpect(status().isUnauthorized());

    jdbc.update(
        "UPDATE search_combinations SET stay_offer_id = ? WHERE search_version_id = ?",
        search.noLocationStayId(),
        search.versionId());
    recommend(token, search, null)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PLACE422_2"));

    // 장소 데이터가 없는 도시(테스트 DB에는 도쿄만 있다)
    jdbc.update(
        "UPDATE search_combinations SET stay_offer_id = ? WHERE search_version_id = ?",
        search.stayId(),
        search.versionId());
    jdbc.update(
        "UPDATE search_versions SET destination_city_code = 'OSA' WHERE id = ?",
        search.versionId());
    recommend(token, search, null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PLACE404_1"));
    jdbc.update(
        "UPDATE search_versions SET destination_city_code = 'BKK' WHERE id = ?",
        search.versionId());
    recommend(token, search, null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PLACE404_1"));

    jdbc.update("DELETE FROM search_combinations WHERE search_version_id = ?", search.versionId());
    recommend(token, search, null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("COMBINATION404_1"));
    // 거절한 요청은 저장하지 않고 하루 횟수에도 세지 않는다
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM place_recommendations WHERE search_version_id = ?",
                Integer.class,
                search.versionId()))
        .isZero();
    assertThat(rateCount(search)).isZero();
  }

  private ResultActions recommend(String token, CompletedSearch search, String body)
      throws Exception {
    var request =
        post("/searches/" + search.searchId() + "/versions/1/places")
            .header("Authorization", "Bearer " + token);
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mockMvc.perform(request);
  }

  private ResultActions mapInfo(String token, CompletedSearch search) throws Exception {
    return mockMvc.perform(
        get("/searches/" + search.searchId() + "/versions/1/places/map-info")
            .header("Authorization", "Bearer " + token));
  }

  private ResultActions latest(String token, CompletedSearch search) throws Exception {
    return mockMvc.perform(
        get("/searches/" + search.searchId() + "/versions/1/places")
            .header("Authorization", "Bearer " + token));
  }

  /** 검색이 끝나 1순위 조합(우에노 숙소)을 고른 상태를 DB에 바로 넣는다. */
  private CompletedSearch completedSearch(String sub) {
    long userId = jdbc.queryForObject("SELECT id FROM users WHERE google_sub = ?", Long.class, sub);
    Timestamp now = Timestamp.from(Instant.now());
    long searchId =
        jdbc.queryForObject(
            "INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)"
                + " VALUES (?, 1, ?, ?) RETURNING id",
            Long.class,
            userId,
            now,
            now);
    long versionId =
        jdbc.queryForObject(
            """
            INSERT INTO search_versions (search_id, user_id, version_no, status, progress_step,
              flight_sentence, stay_sentence, experience_sentence, destination_city_code,
              started_at, completed_at)
            VALUES (?, ?, 1, 'COMPLETED', 'SUMMARY', '다음 달 도쿄 2박', '', ?, 'TYO', ?, ?)
            RETURNING id
            """,
            Long.class,
            searchId,
            userId,
            EXPERIENCE,
            now,
            now);
    long flightId =
        jdbc.queryForObject(
            """
            INSERT INTO search_flight_offers (search_version_id, candidate_key, source,
              external_offer_id, airline_name, cabin_class, passenger_count, price_amount,
              price_currency, price_krw, outbound_origin, outbound_destination,
              outbound_departing_at, outbound_arriving_at, outbound_stops, outbound_flight_numbers,
              fetched_at)
            VALUES (?, 'F1', 'duffel', 'off_1', 'Korean Air', 'economy', 2, 400000, 'KRW', 400000,
              'ICN', 'NRT', '2026-12-18 09:10', '2026-12-18 11:40', 0, 'KE703', ?)
            RETURNING id
            """,
            Long.class,
            versionId,
            now);
    long stayId = stay(versionId, "S1", "우에노 스테이 인", HOTEL_LAT, HOTEL_LON, now);
    long otherStayId = stay(versionId, "S2", "오카치마치 호텔", 35.7075, 139.7745, now);
    long noLocationStayId = stay(versionId, "S3", "좌표 없는 호텔", null, null, now);
    jdbc.update(
        """
        INSERT INTO search_combinations (search_version_id, flight_offer_id, stay_offer_id,
          flight_amount, stay_amount, addon_amount, total_amount, currency, selected_at, updated_at)
        VALUES (?, ?, ?, 400000, 300000, 0, 700000, 'KRW', ?, ?)
        """,
        versionId,
        flightId,
        stayId,
        now,
        now);
    return new CompletedSearch(userId, searchId, versionId, stayId, otherStayId, noLocationStayId);
  }

  private long stay(
      long versionId, String key, String name, Double lat, Double lon, Timestamp now) {
    return jdbc.queryForObject(
        """
        INSERT INTO search_stay_offers (search_version_id, candidate_key, source, hotel_id,
          external_offer_id, hotel_name, address, latitude, longitude, nights, price_amount,
          price_currency, price_krw, fetched_at)
        VALUES (?, ?, 'liteapi', ?, 'ext', ?, '東京都台東区上野7丁目', ?, ?, 2, 300000, 'KRW', 300000, ?)
        RETURNING id
        """,
        Long.class,
        versionId,
        key,
        "lp-" + key,
        name,
        lat,
        lon,
        now);
  }

  private void place(
      String sourceId,
      String name,
      String group,
      String category,
      double lat,
      double lon,
      double confidence,
      int sources,
      String address) {
    jdbc.update(
        """
        INSERT INTO places (source_id, city_code, name, place_group, category, latitude, longitude,
                            confidence, source_count, address, data_release, updated_at)
        VALUES (?, 'TYO', ?, ?, ?, ?, ?, ?, ?, ?, '2026-11-18.0', now())
        """,
        sourceId,
        name,
        group,
        category,
        lat,
        lon,
        confidence,
        sources,
        address);
  }

  /** agent 요청에서 묶음 {@code group}의 후보 중 이름이 {@code name}인 key. 후보에 없으면 빈 값. */
  private static Optional<String> keyOf(
      PlaceClientReqDTO.Selection request, String group, String name) {
    return request.groups().stream()
        .filter(g -> g.key().equals(group))
        .flatMap(g -> g.candidates().stream())
        .filter(c -> c.name().equals(name))
        .map(PlaceClientReqDTO.SelectionCandidate::key)
        .findFirst();
  }

  private static PlaceClientResDTO.WebDocument doc(String url, String title, String snippet) {
    return new PlaceClientResDTO.WebDocument(
        url, title, snippet, null, PlaceClientResDTO.hostOf(url), null, "tavily");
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
