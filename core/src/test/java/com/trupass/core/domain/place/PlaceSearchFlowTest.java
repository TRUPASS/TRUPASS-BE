package com.trupass.core.domain.place;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
 * 우에노 숙소 기준: 장소 DB(Testcontainers PostgreSQL) → 웹 근거 대조 → 묶음 → 표시 전용 후기 · 썸네일. 웹 검색 · 후기 검색 ·
 * og:image만 가짜로 바꾸고 장소 조회는 실제 SQL로 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PlaceSearchFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final String REQUEST =
      """
      {"cityCode":"TYO","latitude":35.7126,"longitude":139.7792,
       "request":"미술관과 건축물 탐방, 저녁은 조용한 식당"}
      """;

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;

  @MockitoBean PlaceWebSearchClients webSearchClients;
  @MockitoBean ReviewLinkClient reviewLinkClient;
  @MockitoBean LinkPreviewClient linkPreviewClient;

  /** 가짜 웹 검색이 받은 검색어 */
  private final List<PlaceClientReqDTO.WebSearch> searched = new CopyOnWriteArrayList<>();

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
          searched.add(request);
          String q = request.query();
          if (q.contains("美術館 建築")) {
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
          // 한국어 글은 한국어 장소 이름을 써서 일본어 이름과 맞지 않는다.
          return List.of(doc("https://d.test/ko", "도쿄 미술관 여행", "국립서양미술관과 우에노 공원"));
        }
      };

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM places");
    // 숙소 바로 옆(주소로 동네 이름 上野를 정한다)
    insert(
        "s-food-1",
        "養老乃瀧",
        null,
        "FOOD",
        "japanese_restaurant",
        35.7128,
        139.7793,
        0.95,
        1,
        null,
        "東京都台東区上野6丁目3-14");
    insert(
        "s-food-2",
        "Bar Bookshelff",
        null,
        "FOOD",
        "cocktail_bar",
        35.7126,
        139.7793,
        0.97,
        1,
        null,
        "上野6丁目4-19");
    insert(
        "s-food-3",
        "ドトールコーヒーショップ",
        null,
        "FOOD",
        "coffee_shop",
        35.7130,
        139.7795,
        0.9,
        1,
        null,
        "台東区上野4丁目2-1");
    // 도보 5분은 넘지만 10분 안, 웹 근거에 나온 라멘집
    insert(
        "s-food-4",
        "博多ラーメン長浜や 上野店",
        null,
        "FOOD",
        "ramen_restaurant",
        35.7160,
        139.7792,
        0.8,
        1,
        null,
        "上野6-1-6");
    // 2km 밖 음식점은 주변 음식점에 넣지 않는다
    insert(
        "s-food-far",
        "遠い食堂",
        null,
        "FOOD",
        "japanese_restaurant",
        35.7300,
        139.7792,
        1.0,
        3,
        "https://far.test",
        null);
    insert(
        "s-sight-1",
        "国立西洋美術館",
        null,
        "SIGHT",
        "art_museum",
        35.7154,
        139.7758,
        0.99,
        2,
        "https://www.nmwa.go.jp",
        "台東区上野公園7-7");
    insert(
        "s-sight-2",
        "上野の森美術館",
        null,
        "SIGHT",
        "art_museum",
        35.71230,
        139.77440,
        0.95,
        2,
        "https://www.ueno-mori.org",
        null);
    insert(
        "s-sight-3",
        "The Ueno Royal Museum",
        null,
        "SIGHT",
        "art_museum",
        35.71240,
        139.77450,
        0.9,
        1,
        null,
        null);
    insert("s-sight-4", "上野動物園", null, "SIGHT", "zoo", 35.7164, 139.7713, 0.8, 1, null, null);
    insert(
        "s-sight-5",
        "日本基督教団上野教会",
        null,
        "SIGHT",
        "christian_place_of_worship",
        35.7130,
        139.7800,
        1.0,
        2,
        "https://church.test",
        null);
    insert(
        "s-shop-1",
        "エキュート上野",
        null,
        "SHOPPING",
        "shopping_mall",
        35.7138,
        139.7770,
        0.9,
        1,
        "https://ecute.test",
        null);
    insert(
        "s-shop-2",
        "アトレ上野",
        null,
        "SHOPPING",
        "shopping_mall",
        35.7140,
        139.7768,
        0.9,
        1,
        null,
        null);
    // 쇼핑 1.5km 밖, 2km 안: 기본 범위에 2곳뿐이라 넓힌 범위에서 한 곳을 더 채운다(점수가 더 높아도 기본 범위 2곳을 버리지 않는다)
    insert(
        "s-shop-3",
        "遠いデパート",
        null,
        "SHOPPING",
        "department_store",
        35.7288,
        139.7792,
        1.0,
        3,
        "https://dept.test",
        null);
    insert(
        "s-shop-4",
        "遠いモール",
        null,
        "SHOPPING",
        "shopping_mall",
        35.7297,
        139.7792,
        1.0,
        3,
        "https://mall.test",
        null);
    // 다른 도시
    insert("s-fuk-1", "福岡市美術館", null, "SIGHT", "art_museum", 33.5869, 130.3792, 1.0, 2, null, null);

    searched.clear();
    given(webSearchClients.configured(isNull())).willReturn(Optional.of(fakeEngine));
    given(webSearchClients.configured("tavily")).willReturn(Optional.of(fakeEngine));
    given(webSearchClients.configured("unknown")).willReturn(Optional.empty());
    given(webSearchClients.configuredEngines()).willReturn(List.of("mock", "tavily"));
    given(reviewLinkClient.search(any()))
        .willAnswer(invocation -> {
          PlaceClientReqDTO.ReviewSearch request = invocation.getArgument(0);
          if (request.query().contains("国立西洋美術館")) {
            // 썸네일이 없는 후기: 원문 og:image로 채운다
            return List.of(
                new PlaceClientResDTO.ReviewLink(
                    "https://blog.test/nmwa", "국립서양미술관 본관 후기", "요약", "여행 기록장", null, null));
          }
          return List.of(
              new PlaceClientResDTO.ReviewLink(
                  "https://blog.test/" + request.query().hashCode(),
                  "후기",
                  "요약",
                  "블로그",
                  "https://search1.kakaocdn.net/thumb.jpg",
                  null));
        });
    given(linkPreviewClient.imageOf(anyString())).willReturn(Optional.empty());
    given(linkPreviewClient.imageOf(eq("https://blog.test/nmwa")))
        .willReturn(Optional.of("https://blog.test/og/nmwa.jpg"));
  }

  @Test
  void 동네_이름으로_검색하고_근거와_요청_낱말로_장소를_골라_묶는다() throws Exception {
    ResultActions result = search(REQUEST);

    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.engine").value("tavily"))
        .andExpect(jsonPath("$.result.area").value("上野"))
        .andExpect(jsonPath("$.result.matchedKeywords", contains("미술관", "건축")))
        .andExpect(jsonPath("$.result.queries[*].text", hasItem("東京 上野 美術館 建築 おすすめ")))
        .andExpect(jsonPath("$.result.queries[*].text", hasItem("東京 上野 グルメ おすすめ")))
        .andExpect(jsonPath("$.result.notices", hasSize(0)))
        .andExpect(jsonPath("$.result.dataNotice", containsString("Overture Maps Foundation")))
        // 요청 맞춤: 근거 2건 + 요청 낱말이 맞은 국립서양미술관이 먼저
        .andExpect(jsonPath("$.result.groups[0].key").value("fit"))
        .andExpect(jsonPath("$.result.groups[0].sub").value("미술관 · 건축"))
        .andExpect(jsonPath("$.result.groups[0].places[0].name").value("国立西洋美術館"))
        .andExpect(jsonPath("$.result.groups[0].places[0].no").value(1))
        .andExpect(jsonPath("$.result.groups[0].places[0].mentions").value(2))
        .andExpect(jsonPath("$.result.groups[0].places[0].matchedKeywords", contains("미술관", "건축")))
        .andExpect(jsonPath("$.result.groups[0].places[0].walk").value("도보 8분"))
        .andExpect(jsonPath("$.result.groups[0].places[0].distance").value("437m"))
        // 같은 미술관의 영문 중복은 빠진다
        .andExpect(
            jsonPath("$.result.groups[*].places[*].name", not(hasItem("The Ueno Royal Museum"))))
        // 명소: 근거에 나온 동물원이 예배당보다 앞
        .andExpect(jsonPath("$.result.groups[1].key").value("sight"))
        .andExpect(jsonPath("$.result.groups[1].places[0].name").value("上野動物園"))
        // 음식점: 근거에 나온 라멘집은 도보 5분을 넘어도 넣고, 범위를 10분으로 적는다. 술집은 식당보다 뒤
        .andExpect(jsonPath("$.result.groups[2].key").value("food"))
        .andExpect(jsonPath("$.result.groups[2].sub").value("도보 10분 이내"))
        .andExpect(
            jsonPath(
                "$.result.groups[2].places[*].name",
                contains("博多ラーメン長浜や 上野店", "養老乃瀧", "ドトールコーヒーショップ")))
        .andExpect(jsonPath("$.result.groups[3].key").value("shopping"))
        .andExpect(jsonPath("$.result.groups[3].sub").value("숙소 2km 이내"))
        .andExpect(
            jsonPath(
                "$.result.groups[3].places[*].name",
                org.hamcrest.Matchers.containsInAnyOrder("エキュート上野", "アトレ上野", "遠いデパート")))
        .andExpect(jsonPath("$.result.groups[*].places[*].name", not(hasItem("福岡市美術館"))))
        .andExpect(jsonPath("$.result.groups[*].places[*].name", not(hasItem("遠い食堂"))))
        // 근거: 타베로그는 링크만
        .andExpect(
            jsonPath(
                "$.result.evidence[?(@.siteName == 'tabelog.com')].usage", contains("LINK_ONLY")))
        .andExpect(
            jsonPath(
                "$.result.evidence[?(@.siteName == 'tabelog.com')].snippet",
                contains((Object) null)))
        .andExpect(
            jsonPath("$.result.evidence[?(@.siteName == 'a.test')].usage", contains("AI_INPUT")))
        // 후기: 검색 썸네일이 없으면 원문 og:image
        .andExpect(
            jsonPath("$.result.groups[0].places[0].reviews[0].thumbnailUrl")
                .value("https://blog.test/og/nmwa.jpg"))
        .andExpect(
            jsonPath("$.result.groups[0].places[0].reviews[0].thumbnailSource").value("og:image"))
        .andExpect(
            jsonPath("$.result.groups[1].places[0].reviews[0].thumbnailSource").value("search"));

    // 요청 문장(한국어) + 요청 낱말·동네 명소·동네 음식(일본어) 네 번 검색한다.
    assertThat(searched)
        .extracting(PlaceClientReqDTO.WebSearch::language)
        .containsExactlyInAnyOrder("ko", "ja", "ja", "ja");
  }

  @Test
  void 웹_검색이_모두_실패해도_장소_데이터로_결과를_내고_안내한다() throws Exception {
    PlaceWebSearchClient failing =
        new PlaceWebSearchClient() {
          @Override
          public String engine() {
            return "searxng";
          }

          @Override
          public boolean configured() {
            return true;
          }

          @Override
          public List<PlaceClientResDTO.WebDocument> search(PlaceClientReqDTO.WebSearch request) {
            throw new GeneralException(PlaceErrorCode.WEB_SEARCH_FAILED);
          }
        };
    given(webSearchClients.configured("searxng")).willReturn(Optional.of(failing));

    search(REQUEST.replace("\"request\"", "\"engine\":\"searxng\",\"request\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.engine").value("searxng"))
        .andExpect(
            jsonPath(
                "$.result.queries[*].errorCode", everyItem(org.hamcrest.Matchers.is("PLACE502_1"))))
        .andExpect(jsonPath("$.result.notices[0]").value("웹 검색(searxng)에 실패해 장소 데이터만으로 순위를 정했습니다."))
        .andExpect(jsonPath("$.result.evidence", hasSize(0)))
        // 요청 낱말(미술관)만으로도 요청 맞춤을 채운다
        .andExpect(jsonPath("$.result.groups[0].places[0].matchedKeywords", hasItem("미술관")))
        .andExpect(jsonPath("$.result.groups[2].sub").value("도보 5분 이내"));
  }

  @Test
  void 요청_낱말이_여럿이면_낱말마다_한_곳씩_먼저_넣는다() throws Exception {
    search(REQUEST.replace("미술관과 건축물 탐방, 저녁은 조용한 식당", "미술관이랑 라멘"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.matchedKeywords", contains("미술관", "라멘")))
        .andExpect(jsonPath("$.result.groups[0].places[*].name", hasItem("国立西洋美術館")))
        .andExpect(jsonPath("$.result.groups[0].places[*].name", hasItem("博多ラーメン長浜や 上野店")));
  }

  @Test
  void 넓힌_범위에_점수_높은_장소가_많아도_가까운_장소를_후보에서_잃지_않는다() throws Exception {
    // 도보 5분(307m) 밖, 10분(615m) 안에 기본 점수가 높은 음식점을 한 번에 읽는 개수(300)보다 많이 넣는다.
    List<Object[]> ring = new java.util.ArrayList<>();
    for (int i = 0; i < 310; i++) {
      ring.add(
          new Object[] {
            "s-ring-" + i,
            "TYO",
            "リング食堂" + i + "号店",
            "FOOD",
            "japanese_restaurant",
            35.7166,
            139.7792 + (i % 20 - 10) * 0.00002,
            1.0,
            3,
            "https://ring.test/" + i
          });
    }
    jdbc.batchUpdate(
        """
        INSERT INTO places (source_id, city_code, name, place_group, category, latitude, longitude,
                            confidence, source_count, website, data_release, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '2026-11-18.0', now())
        """,
        ring);

    search(
            """
            {"cityCode":"TYO","latitude":35.7126,"longitude":139.7792,
             "queries":[{"text":"関係ない検索","language":"ja"}],"reviewLinks":false}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[?(@.key == 'food')].sub", contains("도보 5분 이내")))
        .andExpect(jsonPath("$.result.groups[?(@.key == 'food')].places[*].name", hasItem("養老乃瀧")));
  }

  @Test
  void 후기_검색이_실패한_장소는_후기_없이_두고_안내한다() throws Exception {
    willThrow(new GeneralException(PlaceErrorCode.REVIEW_SEARCH_FAILED))
        .given(reviewLinkClient)
        .search(any());

    search(REQUEST)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", hasSize(0)))
        .andExpect(jsonPath("$.result.notices[0]", containsString("후기 검색에 실패한 장소가")));
  }

  @Test
  void 직접_준_검색어만_쓰고_후기와_썸네일은_끌_수_있다() throws Exception {
    search(
            """
            {"cityCode":"TYO","latitude":35.7126,"longitude":139.7792,
             "queries":[{"text":"東京 上野 美術館 建築","language":"ja"}],
             "reviewLinks":false,"perGroup":1}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.queries", hasSize(1)))
        // 요청 문장이 없으면 요청 맞춤 묶음을 만들지 않는다
        .andExpect(jsonPath("$.result.groups[*].key", contains("sight", "food", "shopping")))
        .andExpect(jsonPath("$.result.groups[0].places", hasSize(1)))
        .andExpect(jsonPath("$.result.groups[0].places[0].reviews", hasSize(0)));
    assertThat(searched).hasSize(1);
  }

  @Test
  void 데이터가_없는_도시_모르는_도시_엔진_잘못된_좌표는_거절한다() throws Exception {
    search(REQUEST.replace("TYO", "OSA"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PLACE404_1"));
    search(REQUEST.replace("TYO", "PAR"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PLACE422_1"));
    search(REQUEST.replace("\"request\"", "\"engine\":\"unknown\",\"request\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PLACE400_1"));
    search(REQUEST.replace("35.7126", "91"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
    search(REQUEST.replace("\"request\"", "\"queries\":[null],\"request\""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  private ResultActions search(String body) throws Exception {
    return mockMvc.perform(
        post("/internal/dev/place-search").contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private static PlaceClientResDTO.WebDocument doc(String url, String title, String snippet) {
    return new PlaceClientResDTO.WebDocument(
        url, title, snippet, null, PlaceClientResDTO.hostOf(url), null, "tavily");
  }

  private void insert(
      String sourceId,
      String name,
      String nameAlt,
      String group,
      String category,
      double lat,
      double lon,
      double confidence,
      int sources,
      String website,
      String address) {
    jdbc.update(
        """
        INSERT INTO places (source_id, city_code, name, name_alt, place_group, category, category_path,
                            latitude, longitude, confidence, source_count, website, address, data_release, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '2026-11-18.0', now())
        """,
        sourceId,
        lat < 34 ? "FUK" : "TYO",
        name,
        nameAlt,
        group,
        category,
        null,
        lat,
        lon,
        confidence,
        sources,
        website,
        address);
  }
}
