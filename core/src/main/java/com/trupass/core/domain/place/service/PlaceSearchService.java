package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import com.trupass.core.domain.place.entity.enums.PlaceSelectedBy;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.place.repository.PlaceRepository;
import com.trupass.core.domain.place.service.PlaceRanker.RankedPlace;
import com.trupass.core.domain.place.service.PlaceRequestKeywords.Keyword;
import com.trupass.core.domain.search.service.CityCatalog;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 숙소 좌표 주변 장소를 웹 근거와 함께 찾는다. 흐름은 다음과 같다.
 *
 * <ol>
 *   <li>장소 DB에서 묶음별 후보를 읽고, 후보 주소로 숙소 동네 이름을 정한다.
 *   <li>웹 검색(엔진 교체 가능)으로 근거를 모은다. 근거 제목·발췌에 후보 이름이 나오는지 대조하고, 요청 낱말과 분류를 맞춰 점수를 매긴다({@link
 *       PlaceRanker}).
 *   <li>묶음(요청 맞춤 · 명소 · 음식점 · 쇼핑)마다 점수 높은 후보를 추려 LLM(agent)에 보내고, 후보 안에서 고른 장소와 한국어 이름 · 종류 · 한 줄
 *       이유를 받는다({@link PlaceLlmSelector}). LLM이 꺼져 있거나 실패하면 점수 순(규칙)으로 고르고 종류 · 이유를 규칙 문장으로
 *       채운다({@link PlaceKinds}).
 *   <li>고른 장소마다 한국어 이름으로 표시 전용 후기를 찾고, 썸네일이 없으면 원문 {@code og:image}로 채운다({@link
 *       PlaceReviewFinder}).
 * </ol>
 *
 * <p>웹 검색 · LLM · 후기 검색이 실패해도 장소 데이터만으로 결과를 내고 {@code notices}에 적는다. 외부 호출을 하므로 트랜잭션 밖에서 부른다(규칙 6).
 */
@Service
public class PlaceSearchService {
  static final int DEFAULT_PER_GROUP = 3;
  static final int DOCUMENTS_PER_QUERY = 10;
  private static final int FIT_SUB_LENGTH = 30;
  private static final int WEB_REQUEST_LENGTH = 200;
  private static final String FIT = "fit";
  private static final Map<String, String> CITY_JA =
      Map.of("TYO", "東京", "OSA", "大阪", "FUK", "福岡", "SPK", "札幌", "NGO", "名古屋");
  private static final CityCatalog CITIES = new CityCatalog();

  /** 일본 도시인지. 일본어 검색어와 동네 이름(일본 주소에서 읽는다)은 일본 도시에서만 쓴다. */
  static boolean inJapan(CityCatalog.City city) {
    return "JP".equals(city.countryCode());
  }

  /** 검색어·지도 링크에 붙일 현지 도시 이름. 일본 도시는 일본어(東京), 다른 도시는 영문명(Da Nang). 모르는 도시면 빈 문자열. */
  static String cityLocal(String cityCode) {
    String ja = CITY_JA.get(cityCode);
    if (ja != null) {
      return ja;
    }
    return CITIES.byCode(cityCode).map(CityCatalog.City::nameEn).orElse("");
  }

  static final String DATA_NOTICE =
      "장소 데이터: Overture Maps Foundation (CDLA-Permissive-2.0 · Apache-2.0 · CC0), 릴리스 %s";
  private static final Logger log = LoggerFactory.getLogger(PlaceSearchService.class);

  /** 묶음 하나의 범위. 가까운 곳이 모자라면 {@code widerRadius}로 한 번 넓힌다. */
  private record GroupSpec(
      String key,
      String title,
      PlaceGroup group,
      int radius,
      int widerRadius,
      int loadLimit,
      IntFunction<String> sub) {}

  private static final GroupSpec SIGHT =
      new GroupSpec(
          "sight", "많이 찾는 명소", PlaceGroup.SIGHT, 2000, 3000, 400, r -> "숙소 " + km(r) + " 이내");
  private static final GroupSpec FOOD =
      new GroupSpec(
          "food",
          "주변 음식점",
          PlaceGroup.FOOD,
          WalkTime.radiusFor(5),
          WalkTime.radiusFor(10),
          300,
          r -> r <= WalkTime.radiusFor(5) ? "도보 5분 이내" : "도보 10분 이내");
  private static final GroupSpec SHOPPING =
      new GroupSpec(
          "shopping", "쇼핑", PlaceGroup.SHOPPING, 1500, 2000, 250, r -> "숙소 " + km(r) + " 이내");
  private static final List<GroupSpec> SPECS = List.of(SIGHT, FOOD, SHOPPING);
  private static final String FIT_TITLE = "요청 맞춤";

  /**
   * 장소 찾기 입력.
   *
   * @param request 처음 적은 체험 문장. 없으면 {@code null}.
   * @param revisions 장소 화면에서 보낸 수정 요청(오래된 것부터). 만들 때 실제로 쓸 것만 남긴다({@link
   *     PlaceLlmSelector#appliedRevisions}: 최근 {@value PlaceLlmSelector#MAX_REVISIONS}개, 번호를 붙여
   *     1,000자 안).
   * @param engine 웹 근거 엔진. {@code null}이면 설정값.
   * @param customQueries 웹 검색어를 직접 준다(로컬 확인용). {@code null}이면 만든다.
   * @param llm LLM으로 고를지. false면 규칙 순위로만 고른다(로컬 비교용).
   * @param travelerProfile 회원 성향(AI 선정에만 쓴다). 없으면 {@code null}.
   */
  record PlaceQuery(
      String cityCode,
      double latitude,
      double longitude,
      String request,
      List<String> revisions,
      String engine,
      int perGroup,
      List<PlaceReqDTO.Query> customQueries,
      boolean llm,
      boolean reviewLinks,
      boolean thumbnails,
      PlaceClientReqDTO.TravelerProfile travelerProfile) {

    PlaceQuery {
      revisions = PlaceLlmSelector.appliedRevisions(revisions);
    }

    /** 요청 낱말을 찾을 글: 체험 문장과 수정 요청을 이은 것. */
    String requestText() {
      List<String> parts = new ArrayList<>();
      if (request != null && !request.isBlank()) {
        parts.add(request.strip());
      }
      parts.addAll(revisions);
      return String.join(" ", parts);
    }
  }

  /**
   * 고른 장소 하나.
   *
   * @param nameKo LLM이 붙인 한국어 이름. 규칙으로 골랐으면 {@code null}.
   * @param kind 한국어 종류(예: 미술관).
   * @param why 한 줄 이유.
   * @param fit 이 장소와 맞는 요청 구절(LLM) 또는 요청 낱말(규칙). 없으면 {@code null}.
   * @param evidenceNos 이름이 나온 근거와 LLM이 이유에 쓴 근거의 번호.
   * @param photo 표시 전용 대표 사진(이미지 검색). 없거나 검색이 실패했으면 {@code null}.
   */
  record ResultPlace(
      int no,
      RankedPlace ranked,
      String nameKo,
      String kind,
      String why,
      String fit,
      List<Integer> evidenceNos,
      List<PlaceResDTO.Review> reviews,
      PlaceClientResDTO.PlaceImage photo) {

    PlaceCandidate place() {
      return ranked.place();
    }

    /** 화면 이름: 한국어 이름이 있으면 그것, 없으면 현지 이름. */
    String displayName() {
      return nameKo != null ? nameKo : ranked.place().name();
    }
  }

  record ResultGroup(String key, String title, String sub, int radius, List<ResultPlace> places) {}

  /**
   * 장소 찾기 결과.
   *
   * @param area 숙소 주변 동네 이름(현지 표기). 못 정하면 {@code null}.
   * @param areaKo 동네 이름의 한국어 표기(LLM). 규칙으로 골랐으면 {@code null}.
   * @param revisions 이번에 적용한 수정 요청(오래된 것부터).
   * @param phrases 요청을 나눈 구절(LLM). 규칙으로 골랐으면 빈 목록.
   * @param notices 웹 검색 · AI 선정 안내. 후기 검색 실패는 {@code reviewFailures}로 따로 둔다(후기는 나중에 다시 찾으므로 보여 줄 때
   *     만든다, {@link #reviewNotice}).
   * @param reviewFailures 후기 검색에 실패한 장소 수.
   */
  record Result(
      String engine,
      List<String> availableEngines,
      String cityCode,
      String area,
      String areaKo,
      String requestText,
      List<String> revisions,
      List<String> matchedKeywords,
      List<PlaceResDTO.QueryResult> queries,
      List<ResultGroup> groups,
      List<PlaceResDTO.Evidence> evidence,
      List<String> phrases,
      PlaceSelectedBy selectedBy,
      Integer promptTokens,
      Integer outputTokens,
      List<String> notices,
      int reviewFailures,
      String dataRelease,
      PlaceResDTO.Timing timing) {

    String dataNotice() {
      return DATA_NOTICE.formatted(dataRelease);
    }
  }

  /** 후기 검색에 실패한 장소가 있으면 안내 문장. 없으면 빈 값. */
  static java.util.Optional<String> reviewNotice(int failures) {
    return failures > 0
        ? java.util.Optional.of("후기 검색에 실패한 장소가 " + failures + "곳 있습니다.")
        : java.util.Optional.empty();
  }

  /** 검색어 하나. {@code fromRequest}면 그 근거에 나온 장소를 "요청 맞춤"으로 본다. */
  record SearchQuery(String text, String language, boolean fromRequest) {}

  private record QueryOutcome(
      SearchQuery query, List<PlaceClientResDTO.WebDocument> documents, String errorCode) {}

  /** 근거 한 건과 대조용으로 표기를 맞춘 글. */
  private record NumberedEvidence(
      PlaceResDTO.Evidence evidence, String normalizedText, boolean fromRequest) {}

  /** 묶음 하나의 초안. 장소 번호({@code no})는 마지막에 붙인다. */
  private record GroupDraft(
      String key, String title, String sub, int radius, List<Chosen> places) {}

  private record Chosen(
      RankedPlace ranked,
      String nameKo,
      String kind,
      String why,
      String fit,
      List<Integer> evidenceNos) {}

  private final PlaceRepository placeRepository;
  private final PlaceWebSearchClients webSearchClients;
  private final PlaceLlmSelector llmSelector;
  private final PlaceReviewFinder reviewFinder;
  private final CityCatalog cityCatalog;

  public PlaceSearchService(
      PlaceRepository placeRepository,
      PlaceWebSearchClients webSearchClients,
      PlaceLlmSelector llmSelector,
      PlaceReviewFinder reviewFinder,
      CityCatalog cityCatalog) {
    this.placeRepository = placeRepository;
    this.webSearchClients = webSearchClients;
    this.llmSelector = llmSelector;
    this.reviewFinder = reviewFinder;
    this.cityCatalog = cityCatalog;
  }

  /** 로컬 확인용 API. 점수 항목과 검색어별 결과까지 모두 낸다. */
  public PlaceResDTO.DevSearch search(PlaceReqDTO.DevSearch request) {
    Result result =
        find(
            new PlaceQuery(
                request.cityCode(),
                request.latitude(),
                request.longitude(),
                request.request(),
                request.revisions(),
                request.engine(),
                request.perGroup() == null ? DEFAULT_PER_GROUP : request.perGroup(),
                request.queries(),
                !Boolean.FALSE.equals(request.llm()),
                !Boolean.FALSE.equals(request.reviewLinks()),
                !Boolean.FALSE.equals(request.thumbnails()),
                null));
    return new PlaceResDTO.DevSearch(
        result.engine(),
        result.availableEngines(),
        result.cityCode(),
        result.area(),
        result.areaKo(),
        request.latitude(),
        request.longitude(),
        result.requestText(),
        result.matchedKeywords(),
        result.phrases(),
        result.selectedBy().name(),
        result.queries(),
        result.groups().stream().map(PlaceSearchService::toDevGroup).toList(),
        result.evidence(),
        java.util.stream.Stream.concat(
                result.notices().stream(), reviewNotice(result.reviewFailures()).stream())
            .toList(),
        result.dataNotice(),
        result.timing());
  }

  /**
   * 장소 데이터가 있는 도시인지 본다. 모르는 도시면 {@code PLACE422_1}, 데이터를 아직 넣지 않았으면 {@code PLACE404_1}. 공개 API는 하루
   * 횟수를 세기 전에 부른다.
   */
  void checkCity(String cityCode) {
    dataRelease(city(cityCode));
  }

  private CityCatalog.City city(String cityCode) {
    return cityCatalog
        .byCode(cityCode)
        .orElseThrow(() -> new GeneralException(PlaceErrorCode.UNSUPPORTED_CITY));
  }

  private String dataRelease(CityCatalog.City city) {
    return placeRepository
        .findDataRelease(city.code())
        .orElseThrow(() -> new GeneralException(PlaceErrorCode.PLACES_NOT_LOADED));
  }

  /** 장소를 찾는다. 외부 호출(웹 검색 · LLM · 후기)을 하므로 트랜잭션 밖에서 부른다. */
  Result find(PlaceQuery query) {
    long started = System.nanoTime();
    CityCatalog.City city = city(query.cityCode());
    String release = dataRelease(city);
    PlaceWebSearchClient engine =
        webSearchClients
            .configured(query.engine())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.UNKNOWN_ENGINE));
    String requestText = query.requestText();
    List<Keyword> keywords = PlaceRequestKeywords.match(requestText);
    List<String> notices = new ArrayList<>();

    // 1. 후보를 먼저 읽는다. 후보 주소로 숙소 동네 이름을 정해 검색어에 넣는다.
    long candidatesStarted = System.nanoTime();
    Map<GroupSpec, List<PlaceCandidate>> candidates =
        loadCandidates(city.code(), query.latitude(), query.longitude());
    long candidatesMs = millisSince(candidatesStarted);
    // 동네 이름은 일본 주소에서만 읽는다. 다른 나라 주소(중국어 등)는 잘못 읽을 수 있어서 쓰지 않는다.
    String area =
        inJapan(city)
            ? PlaceAreaNames.nearestArea(
                    candidates.values().stream().flatMap(List::stream).toList())
                .orElse(null)
            : null;

    // 2. 웹 근거
    long webSearchStarted = System.nanoTime();
    List<QueryOutcome> outcomes = search(engine, queries(query, city, area, keywords));
    long webSearchMs = millisSince(webSearchStarted);
    List<NumberedEvidence> evidence = numberEvidence(outcomes);
    addSearchNotices(engine, outcomes, notices);

    // 3. 점수와 중복 정리, 규칙으로 고른 묶음
    List<RankedPlace> ranked = rank(candidates, evidence, keywords);
    boolean hasRequest = !requestText.isEmpty();
    List<GroupDraft> rule = ruleGroups(ranked, query.perGroup(), hasRequest, requestText, keywords);

    // 4. LLM 선정(실패하면 규칙 묶음)
    long selectionStarted = System.nanoTime();
    PlaceLlmSelector.Selected selected =
        selectWithLlm(query, city, area, ranked, hasRequest, keywords, evidence, notices);
    List<GroupDraft> drafts =
        selected == null ? rule : llmGroups(selected, rule, ranked, query.perGroup());
    long selectionMs = millisSince(selectionStarted);

    // 5. 표시 전용 후기와 썸네일(한국어 이름으로 찾는다)
    long reviewsStarted = System.nanoTime();
    PlaceReviewFinder.Found<Long> reviews =
        query.reviewLinks()
            ? reviewFinder.find(reviewTargets(drafts, city), query.thumbnails())
            : PlaceReviewFinder.Found.<Long>none();
    long reviewsMs = millisSince(reviewsStarted);

    return new Result(
        engine.engine(),
        webSearchClients.configuredEngines(),
        city.code(),
        area,
        selected == null ? null : selected.areaKo(),
        requestText,
        query.revisions(),
        keywords.stream().map(Keyword::word).toList(),
        outcomes.stream()
            .map(o ->
                new PlaceResDTO.QueryResult(
                    o.query().text(), o.query().language(), o.documents().size(), o.errorCode()))
            .toList(),
        number(drafts, reviews),
        evidence.stream().map(NumberedEvidence::evidence).toList(),
        selected == null ? List.of() : selected.phrases(),
        selected == null ? PlaceSelectedBy.RULE : PlaceSelectedBy.LLM,
        selected == null ? null : selected.promptTokens(),
        selected == null ? null : selected.outputTokens(),
        List.copyOf(notices),
        reviews.failed(),
        release,
        new PlaceResDTO.Timing(
            millisSince(started), candidatesMs, webSearchMs, selectionMs, reviewsMs));
  }

  /**
   * 직접 준 검색어가 없으면 만든다. 현지 글에는 현지 장소 이름이 나와서 이름 대조가 되므로 현지 말 검색어를 중심에 둔다.
   *
   * <p>일본 도시:
   *
   * <ol>
   *   <li>요청 문장 그대로(한국어). 한국어 후기는 한국어 장소 이름을 써서 이름 대조는 잘 안 되지만, LLM이 읽는 근거가 된다.
   *   <li>요청 낱말의 일본어(東京 上野 美術館 建築). 요청과 맞는 장소를 찾는다.
   *   <li>동네 명소·음식 추천(東京 上野 観光 おすすめ). 요청과 상관없는 인기 신호다.
   * </ol>
   *
   * <p>다른 나라 도시(다낭 등)는 일본어를 쓰지 않는다. 장소 데이터 이름이 대개 현지어·영어라서 영어로 찾고, 한국인이 많이 가는 곳은 한국어로 찾는다.
   *
   * <ol>
   *   <li>요청 문장 그대로(한국어).
   *   <li>한국어 인기 신호(다낭 가볼만한 곳 · 다낭 맛집).
   *   <li>요청 낱말의 영어(Da Nang art museum recommended).
   *   <li>영어 인기 신호(Da Nang things to do · Da Nang best local food).
   * </ol>
   */
  static List<SearchQuery> queries(
      PlaceQuery query, CityCatalog.City city, String area, List<Keyword> keywords) {
    if (query.customQueries() != null && !query.customQueries().isEmpty()) {
      return query.customQueries().stream()
          .map(q ->
              new SearchQuery(q.text().strip(), q.language() == null ? "ko" : q.language(), true))
          .toList();
    }
    String areaPart = area == null ? "" : " " + area;
    List<SearchQuery> queries = new ArrayList<>();
    String webRequest = webRequest(query);
    if (!webRequest.isEmpty()) {
      queries.add(new SearchQuery(city.nameKo() + " " + webRequest, "ko", true));
    }
    if (!inJapan(city)) {
      String korean = city.nameKo() + areaPart;
      String english = city.nameEn() + areaPart;
      queries.add(new SearchQuery(korean + " 가볼만한 곳", "ko", false));
      queries.add(new SearchQuery(korean + " 맛집", "ko", false));
      if (!keywords.isEmpty()) {
        String words =
            String.join(" ", keywords.stream().map(Keyword::english).distinct().toList());
        queries.add(new SearchQuery(english + " " + words + " recommended", "en", true));
      }
      queries.add(new SearchQuery(english + " things to do", "en", false));
      queries.add(new SearchQuery(english + " best local food", "en", false));
      return queries;
    }
    String place = cityLocal(city.code()) + areaPart;
    if (!keywords.isEmpty()) {
      String japanese =
          String.join(" ", keywords.stream().map(Keyword::japanese).distinct().toList());
      queries.add(new SearchQuery(place + " " + japanese + " おすすめ", "ja", true));
    }
    queries.add(new SearchQuery(place + " 観光 おすすめ スポット", "ja", false));
    queries.add(new SearchQuery(place + " グルメ おすすめ", "ja", false));
    return queries;
  }

  /**
   * 한국어 검색어에 넣을 요청: 체험 문장과 가장 최근 수정 요청. 길면 체험 문장 쪽을 줄여 가장 최근 수정 요청은 남긴다(수정 요청이 검색어에서 잘려 나가지 않게).
   */
  static String webRequest(PlaceQuery query) {
    String request = query.request() == null ? "" : query.request().strip();
    String latest = query.revisions().isEmpty() ? "" : query.revisions().getLast();
    if (latest.length() > WEB_REQUEST_LENGTH) {
      latest = latest.substring(0, WEB_REQUEST_LENGTH);
    }
    int room = latest.isEmpty() ? WEB_REQUEST_LENGTH : WEB_REQUEST_LENGTH - latest.length() - 1;
    if (request.length() > room) {
      request = room <= 0 ? "" : request.substring(0, room).strip();
    }
    return (request + " " + latest).strip();
  }

  private static List<QueryOutcome> search(PlaceWebSearchClient engine, List<SearchQuery> queries) {
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<CompletableFuture<QueryOutcome>> futures =
          queries.stream()
              .map(q -> CompletableFuture.supplyAsync(() -> runQuery(engine, q), executor))
              .toList();
      return futures.stream().map(CompletableFuture::join).toList();
    }
  }

  private static QueryOutcome runQuery(PlaceWebSearchClient engine, SearchQuery query) {
    try {
      List<PlaceClientResDTO.WebDocument> documents =
          engine.search(
              new PlaceClientReqDTO.WebSearch(query.text(), query.language(), DOCUMENTS_PER_QUERY));
      return new QueryOutcome(query, documents, null);
    } catch (GeneralException e) {
      return new QueryOutcome(query, List.of(), e.getErrorCode().getCode());
    } catch (RuntimeException e) {
      log.warn("place web search failed unexpectedly: engine={}", engine.engine(), e);
      return new QueryOutcome(query, List.of(), PlaceErrorCode.WEB_SEARCH_FAILED.getCode());
    }
  }

  /**
   * 묶음마다 기본 범위 안과, 넓힌 범위의 바깥 고리를 따로 읽어 합친다. 한 번에 넓힌 범위로 읽으면 바깥 고리의 점수 높은 장소가 {@code loadLimit}을 채워
   * 가까운 곳이 빠질 수 있다.
   */
  private Map<GroupSpec, List<PlaceCandidate>> loadCandidates(
      String cityCode, double lat, double lon) {
    Map<GroupSpec, List<PlaceCandidate>> candidates = new LinkedHashMap<>();
    for (GroupSpec spec : SPECS) {
      List<PlaceCandidate> places = new ArrayList<>();
      places.addAll(nearby(cityCode, spec, lat, lon, -1, spec.radius()));
      places.addAll(nearby(cityCode, spec, lat, lon, spec.radius(), spec.widerRadius()));
      candidates.put(spec, places);
    }
    return candidates;
  }

  private List<PlaceCandidate> nearby(
      String cityCode, GroupSpec spec, double lat, double lon, double minRadius, double radius) {
    double latDelta = radius / 111_320.0;
    double lonDelta = radius / (111_320.0 * Math.max(0.01, Math.cos(Math.toRadians(lat))));
    return placeRepository
        .findNearby(
            cityCode,
            spec.group().name(),
            lat,
            lon,
            lat - latDelta,
            lat + latDelta,
            lon - lonDelta,
            lon + lonDelta,
            minRadius,
            radius,
            spec.loadLimit())
        .stream()
        .map(PlaceCandidate::of)
        .toList();
  }

  /**
   * 응답에 넣을 근거. {@code LINK_ONLY}(타베로그·레딧·네이버·SNS)는 제목과 링크만 내보내고 발췌와 이미지는 비운다. 이름 대조에는 원래 발췌를 그대로
   * 쓴다({@link #numberEvidence}).
   */
  private static PlaceResDTO.Evidence evidence(
      int no, PlaceClientResDTO.WebDocument document, String query) {
    String usage = PlaceSourcePolicy.usageOf(document.siteName());
    boolean linkOnly = PlaceSourcePolicy.LINK_ONLY.equals(usage);
    return new PlaceResDTO.Evidence(
        no,
        document.url(),
        document.title(),
        linkOnly ? null : document.snippet(),
        document.siteName(),
        linkOnly ? null : document.imageUrl(),
        document.publishedAt(),
        document.engine(),
        query,
        usage);
  }

  /** 근거에 번호를 붙인다(1부터). 같은 주소는 처음 나온 것만 남긴다. */
  private static List<NumberedEvidence> numberEvidence(List<QueryOutcome> outcomes) {
    List<NumberedEvidence> numbered = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (QueryOutcome outcome : outcomes) {
      for (PlaceClientResDTO.WebDocument document : outcome.documents()) {
        if (!seen.add(document.url())) {
          continue;
        }
        numbered.add(
            new NumberedEvidence(
                evidence(numbered.size() + 1, document, outcome.query().text()),
                PlaceNameMatcher.normalize(
                    nullToEmpty(document.title()) + " " + nullToEmpty(document.snippet())),
                outcome.query().fromRequest()));
      }
    }
    return numbered;
  }

  private static void addSearchNotices(
      PlaceWebSearchClient engine, List<QueryOutcome> outcomes, List<String> notices) {
    if (engine.engine().equals("mock")) {
      notices.add("웹 근거 검색이 꺼져 있어(mock) 장소 데이터만으로 순위를 정했습니다.");
      return;
    }
    long failed = outcomes.stream().filter(o -> o.errorCode() != null).count();
    if (failed == outcomes.size()) {
      notices.add("웹 검색(" + engine.engine() + ")에 실패해 장소 데이터만으로 순위를 정했습니다.");
    } else if (failed > 0) {
      notices.add("웹 검색 " + outcomes.size() + "건 중 " + failed + "건이 실패했습니다.");
    }
  }

  private static List<RankedPlace> rank(
      Map<GroupSpec, List<PlaceCandidate>> candidates,
      List<NumberedEvidence> evidence,
      List<Keyword> keywords) {
    Set<String> ambiguous =
        PlaceNameMatcher.ambiguousKeys(candidates.values().stream().flatMap(List::stream).toList());
    List<RankedPlace> ranked = new ArrayList<>();
    candidates.forEach((spec, places) -> {
      for (PlaceCandidate place : places) {
        List<String> keys =
            PlaceNameMatcher.keys(place.name(), place.nameAlt()).stream()
                .filter(key -> !ambiguous.contains(key))
                .toList();
        List<Integer> evidenceNos = new ArrayList<>();
        boolean fromRequest = false;
        if (!keys.isEmpty()) {
          for (NumberedEvidence e : evidence) {
            if (PlaceNameMatcher.mentioned(keys, e.normalizedText())) {
              evidenceNos.add(e.evidence().no());
              fromRequest |= e.fromRequest();
            }
          }
        }
        List<String> matched =
            keywords.stream().filter(k -> k.matches(place.category())).map(Keyword::word).toList();
        ranked.add(PlaceRanker.rank(place, spec.widerRadius(), evidenceNos, fromRequest, matched));
      }
    });
    return PlaceRanker.sortAndDedupe(ranked);
  }

  /** 요청과 맞는 후보: 요청 낱말을 찾았으면 그 분류와 맞는 곳, 못 찾았으면 요청 검색어 근거에 나온 곳. 점수 순이다. */
  private static List<RankedPlace> matching(List<RankedPlace> ranked, List<Keyword> keywords) {
    return ranked.stream()
        .filter(r -> keywords.isEmpty() ? r.requestEvidence() : !r.matchedKeywords().isEmpty())
        .toList();
  }

  /** 규칙으로 고른 묶음. LLM을 못 쓸 때 결과가 되고, LLM이 한 곳도 고르지 않은 묶음을 채울 때도 쓴다. */
  private static List<GroupDraft> ruleGroups(
      List<RankedPlace> ranked,
      int perGroup,
      boolean hasRequest,
      String requestText,
      List<Keyword> keywords) {
    List<GroupDraft> drafts = new ArrayList<>();
    Set<Long> used = new HashSet<>();
    if (hasRequest) {
      List<RankedPlace> fit = fitPicks(matching(ranked, keywords), keywords, perGroup);
      fit.forEach(r -> used.add(r.place().id()));
      drafts.add(
          new GroupDraft(
              FIT,
              FIT_TITLE,
              ruleFitSub(requestText, keywords),
              fitRadius(),
              fit.stream().map(PlaceSearchService::ruleChoice).toList()));
    }
    for (GroupSpec spec : SPECS) {
      List<RankedPlace> pool =
          ranked.stream()
              .filter(r -> r.place().group() == spec.group() && !used.contains(r.place().id()))
              .toList();
      List<RankedPlace> picked = inRange(pool, spec, perGroup);
      picked.forEach(r -> used.add(r.place().id()));
      int radius = radiusOf(spec, picked);
      drafts.add(
          new GroupDraft(
              spec.key(),
              spec.title(),
              spec.sub().apply(radius),
              radius,
              picked.stream().map(PlaceSearchService::ruleChoice).toList()));
    }
    return drafts;
  }

  /**
   * 기본 범위 안의 곳과, 넓힌 범위 안이라도 웹 근거에 이름이 나온 곳 중에서 점수 순으로 {@code limit}곳을 고른다. 그래도 모자라면 넓힌 범위 전체에서 채운다.
   */
  private static List<RankedPlace> inRange(List<RankedPlace> pool, GroupSpec spec, int limit) {
    List<RankedPlace> picked =
        pool.stream()
            .filter(r -> r.place().distanceMeters() <= spec.radius() || !r.evidenceNos().isEmpty())
            .filter(r -> r.place().distanceMeters() <= spec.widerRadius())
            .limit(limit)
            .toList();
    return picked.size() < limit ? fill(pool, picked, spec.widerRadius(), limit) : picked;
  }

  private static int radiusOf(GroupSpec spec, List<RankedPlace> picked) {
    return picked.stream().anyMatch(r -> r.place().distanceMeters() > spec.radius())
        ? spec.widerRadius()
        : spec.radius();
  }

  private static int fitRadius() {
    return SPECS.stream().mapToInt(GroupSpec::widerRadius).max().orElse(0);
  }

  private static String ruleFitSub(String requestText, List<Keyword> keywords) {
    return keywords.isEmpty()
        ? shorten(requestText)
        : String.join(" · ", keywords.stream().map(Keyword::word).toList());
  }

  /** 규칙으로 고른 장소의 화면 문구: 분류 표로 종류를, 근거 수나 거리로 이유를 쓴다. */
  private static Chosen ruleChoice(RankedPlace r) {
    PlaceCandidate p = r.place();
    String kind = PlaceKinds.label(p.name(), p.category(), p.group());
    return new Chosen(
        r,
        null,
        kind,
        PlaceKinds.why(kind, r.evidenceNos().size(), p.distanceMeters()),
        r.matchedKeywords().isEmpty() ? null : r.matchedKeywords().getFirst(),
        r.evidenceNos());
  }

  /**
   * 요청 맞춤은 낱말마다 가장 점수 높은 곳을 한 곳씩 먼저 넣고, 남는 자리를 점수 순으로 채운다. "쇼핑하고 이자카야"에 쇼핑몰만 세 곳 나오지 않게 한다. 결과는 점수
   * 순이다.
   */
  private static List<RankedPlace> fitPicks(
      List<RankedPlace> matching, List<Keyword> keywords, int perGroup) {
    Set<RankedPlace> picked = new LinkedHashSet<>();
    for (Keyword keyword : keywords) {
      if (picked.size() >= perGroup) {
        break;
      }
      matching.stream()
          .filter(r -> r.matchedKeywords().contains(keyword.word()) && !picked.contains(r))
          .findFirst()
          .ifPresent(picked::add);
    }
    for (RankedPlace r : matching) {
      if (picked.size() >= perGroup) {
        break;
      }
      picked.add(r);
    }
    return matching.stream().filter(picked::contains).toList();
  }

  /** 이미 고른 곳은 그대로 두고, 넓힌 범위 안에서 아직 고르지 않은 곳을 점수 순으로 모자란 만큼만 더한다. */
  private static List<RankedPlace> fill(
      List<RankedPlace> pool, List<RankedPlace> picked, int widerRadius, int limit) {
    Set<Long> chosen = new HashSet<>();
    picked.forEach(r -> chosen.add(r.place().id()));
    pool.stream()
        .filter(r -> !chosen.contains(r.place().id()))
        .filter(r -> r.place().distanceMeters() <= widerRadius)
        .limit(limit - picked.size())
        .forEach(r -> chosen.add(r.place().id()));
    return pool.stream().filter(r -> chosen.contains(r.place().id())).toList();
  }

  /**
   * LLM으로 고른다. 꺼져 있거나({@code llm=false}, mock) 실패하면 {@code null}을 돌려주고 안내 문장을 남긴다. 실패는 결과 전체를 실패로
   * 돌리지 않는다.
   */
  private PlaceLlmSelector.Selected selectWithLlm(
      PlaceQuery query,
      CityCatalog.City city,
      String area,
      List<RankedPlace> ranked,
      boolean hasRequest,
      List<Keyword> keywords,
      List<NumberedEvidence> evidence,
      List<String> notices) {
    if (!query.llm()) {
      return null;
    }
    if (!llmSelector.enabled()) {
      notices.add("AI 장소 선정이 꺼져 있어(mock) 점수 순으로 골랐습니다.");
      return null;
    }
    List<PlaceLlmSelector.Pool> pools = pools(ranked, hasRequest, keywords);
    if (pools.stream().allMatch(p -> p.places().isEmpty())) {
      return null;
    }
    List<PlaceLlmSelector.AiEvidence> aiEvidence =
        evidence.stream()
            .map(NumberedEvidence::evidence)
            .filter(e -> PlaceSourcePolicy.AI_INPUT.equals(e.usage()))
            .map(e -> new PlaceLlmSelector.AiEvidence(e.no(), e.title(), e.snippet(), e.siteName()))
            .toList();
    try {
      return llmSelector.select(
          new PlaceLlmSelector.Input(
              city.nameKo(),
              area,
              query.request(),
              query.revisions(),
              pools,
              aiEvidence,
              query.perGroup(),
              query.travelerProfile()));
    } catch (GeneralException e) {
      log.warn("place selection fell back to rules: code={}", e.getErrorCode().getCode());
      notices.add(
          e.getErrorCode() == PlaceErrorCode.SELECTION_TIMEOUT
              ? "AI 장소 선정 응답이 늦어 점수 순으로 골랐습니다."
              : "AI 장소 선정에 실패해 점수 순으로 골랐습니다.");
      return null;
    } catch (RuntimeException e) {
      log.warn("place selection failed unexpectedly", e);
      notices.add("AI 장소 선정에 실패해 점수 순으로 골랐습니다.");
      return null;
    }
  }

  /**
   * LLM에 보낼 묶음별 후보. 명소 · 음식점 · 쇼핑은 규칙과 같은 범위에서 점수 순으로 {@value
   * PlaceLlmSelector#CANDIDATES_PER_GROUP}곳씩이다. 요청 맞춤은 요청과 맞는 후보를 먼저 넣고, 남는 자리를 다른 묶음의 상위 후보로 번갈아
   * 채워 LLM이 뜻으로 맞는 곳(예: "조용한 식당")도 고를 수 있게 한다. 같은 장소가 두 묶음에 있어도 되고, 앞 묶음에서 고른 장소는 LLM과 core가 뒤 묶음에서
   * 버린다.
   */
  private static List<PlaceLlmSelector.Pool> pools(
      List<RankedPlace> ranked, boolean hasRequest, List<Keyword> keywords) {
    int limit = PlaceLlmSelector.CANDIDATES_PER_GROUP;
    Map<GroupSpec, List<RankedPlace>> byGroup = new LinkedHashMap<>();
    for (GroupSpec spec : SPECS) {
      List<RankedPlace> pool =
          ranked.stream().filter(r -> r.place().group() == spec.group()).toList();
      byGroup.put(spec, inRange(pool, spec, limit));
    }
    List<PlaceLlmSelector.Pool> pools = new ArrayList<>();
    if (hasRequest) {
      Set<RankedPlace> fit = new LinkedHashSet<>();
      for (RankedPlace r : matching(ranked, keywords)) {
        if (fit.size() >= limit) {
          break;
        }
        fit.add(r);
      }
      for (int i = 0; fit.size() < limit; i++) {
        boolean added = false;
        for (List<RankedPlace> others : byGroup.values()) {
          if (i < others.size() && fit.size() < limit) {
            fit.add(others.get(i));
            added = true;
          }
        }
        if (!added) {
          break;
        }
      }
      pools.add(new PlaceLlmSelector.Pool(FIT, FIT_TITLE, List.copyOf(fit)));
    }
    byGroup.forEach(
        (spec, places) -> pools.add(new PlaceLlmSelector.Pool(spec.key(), spec.title(), places)));
    return pools;
  }

  /**
   * LLM이 고른 장소로 묶음을 만든다. 종류 · 이유가 비면 규칙 문장으로 채운다. 명소 · 음식점 · 쇼핑 중 LLM이 한 곳도 고르지 않은 묶음은 그 묶음 후보 중
   * LLM이 다른 묶음에 넣지 않은 곳을 규칙과 같은 범위·점수 순으로 채운다. 요청 맞춤은 맞는 곳이 없다는 LLM 판단을 그대로 둔다(빈 묶음).
   *
   * <p>규칙 묶음({@code rule})은 규칙이 고른 요청 맞춤을 이미 뺀 것이라 그대로 쓰면 LLM이 요청 맞춤에 넣은 곳과 겹쳐 모자랄 수 있다. 그래서 전체
   * 순위({@code ranked})에서 다시 고른다.
   */
  private static List<GroupDraft> llmGroups(
      PlaceLlmSelector.Selected selected,
      List<GroupDraft> rule,
      List<RankedPlace> ranked,
      int perGroup) {
    Set<Long> used = new HashSet<>();
    selected.picks().forEach(p -> used.add(p.place().place().id()));
    List<GroupDraft> drafts = new ArrayList<>();
    for (GroupDraft ruleDraft : rule) {
      List<Chosen> chosen = new ArrayList<>();
      for (PlaceLlmSelector.Pick pick : selected.picks()) {
        if (pick.group().equals(ruleDraft.key())) {
          chosen.add(llmChoice(pick));
        }
      }
      if (chosen.isEmpty() && !ruleDraft.key().equals(FIT)) {
        GroupSpec spec = spec(ruleDraft.key());
        List<RankedPlace> pool =
            ranked.stream()
                .filter(r -> r.place().group() == spec.group() && !used.contains(r.place().id()))
                .toList();
        for (RankedPlace r : inRange(pool, spec, perGroup)) {
          used.add(r.place().id());
          chosen.add(ruleChoice(r));
        }
      }
      drafts.add(draftOf(ruleDraft, chosen, selected.phrases()));
    }
    return drafts;
  }

  private static GroupSpec spec(String key) {
    return SPECS.stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow();
  }

  private static GroupDraft draftOf(
      GroupDraft ruleDraft, List<Chosen> chosen, List<String> phrases) {
    if (ruleDraft.key().equals(FIT)) {
      String sub = phrases.isEmpty() ? ruleDraft.sub() : String.join(" · ", phrases);
      return new GroupDraft(FIT, FIT_TITLE, sub, fitRadius(), chosen);
    }
    GroupSpec spec = spec(ruleDraft.key());
    int radius = radiusOf(spec, chosen.stream().map(Chosen::ranked).toList());
    return new GroupDraft(spec.key(), spec.title(), spec.sub().apply(radius), radius, chosen);
  }

  private static Chosen llmChoice(PlaceLlmSelector.Pick pick) {
    RankedPlace r = pick.place();
    PlaceCandidate p = r.place();
    String kind =
        pick.kind() != null ? pick.kind() : PlaceKinds.label(p.name(), p.category(), p.group());
    String why =
        pick.reason() != null
            ? pick.reason()
            : PlaceKinds.why(kind, r.evidenceNos().size(), p.distanceMeters());
    Set<Integer> evidenceNos = new TreeSet<>(r.evidenceNos());
    evidenceNos.addAll(pick.evidence());
    return new Chosen(r, pick.nameKo(), kind, why, pick.fitPhrase(), List.copyOf(evidenceNos));
  }

  /** 고른 장소마다 "도시 이름"으로 후기를 찾는다. 한국어 이름이 있으면 한국어 이름으로 찾는다(한국어 블로그 검색). */
  private static List<PlaceReviewFinder.Target<Long>> reviewTargets(
      List<GroupDraft> drafts, CityCatalog.City city) {
    List<PlaceReviewFinder.Target<Long>> targets = new ArrayList<>();
    for (GroupDraft draft : drafts) {
      for (Chosen c : draft.places()) {
        PlaceCandidate p = c.ranked().place();
        String name = c.nameKo() != null ? c.nameKo() : p.name();
        targets.add(new PlaceReviewFinder.Target<>(p.id(), city.nameKo() + " " + name));
      }
    }
    return targets;
  }

  /** 지도 번호를 묶음을 이어서 1부터 붙인다. */
  private static List<ResultGroup> number(
      List<GroupDraft> drafts, PlaceReviewFinder.Found<Long> found) {
    List<ResultGroup> groups = new ArrayList<>();
    int no = 0;
    for (GroupDraft draft : drafts) {
      List<ResultPlace> places = new ArrayList<>();
      for (Chosen c : draft.places()) {
        places.add(
            new ResultPlace(
                ++no,
                c.ranked(),
                c.nameKo(),
                c.kind(),
                c.why(),
                c.fit(),
                c.evidenceNos(),
                found.reviews().getOrDefault(c.ranked().place().id(), List.of()),
                found
                    .photos()
                    .getOrDefault(c.ranked().place().id(), java.util.Optional.empty())
                    .orElse(null)));
      }
      groups.add(new ResultGroup(draft.key(), draft.title(), draft.sub(), draft.radius(), places));
    }
    return groups;
  }

  private static PlaceResDTO.Group toDevGroup(ResultGroup group) {
    List<PlaceResDTO.Place> places = new ArrayList<>();
    for (ResultPlace place : group.places()) {
      PlaceCandidate p = place.place();
      RankedPlace r = place.ranked();
      PlaceRanker.Score s = r.score();
      places.add(
          new PlaceResDTO.Place(
              place.no(),
              p.id(),
              p.name(),
              place.nameKo(),
              p.nameAlt(),
              place.kind(),
              place.why(),
              place.fit(),
              p.group().name(),
              p.category(),
              p.latitude(),
              p.longitude(),
              (int) Math.round(p.distanceMeters()),
              WalkTime.distanceText(p.distanceMeters()),
              WalkTime.minutes(p.distanceMeters()),
              WalkTime.walkText(p.distanceMeters()),
              p.website(),
              p.address(),
              p.confidence(),
              p.sourceCount(),
              r.evidenceNos().size(),
              place.evidenceNos(),
              r.matchedKeywords(),
              new PlaceResDTO.Score(
                  s.total(), s.base(), s.category(), s.proximity(), s.evidence(), s.keyword()),
              place.reviews()));
    }
    return new PlaceResDTO.Group(group.key(), group.title(), group.sub(), group.radius(), places);
  }

  /** 2000 → "2km", 1500 → "1.5km", 800 → "800m" */
  static String km(int meters) {
    if (meters < 1000) {
      return meters + "m";
    }
    return meters % 1000 == 0
        ? meters / 1000 + "km"
        : String.format(Locale.ROOT, "%.1fkm", meters / 1000.0);
  }

  private static String shorten(String text) {
    return text.length() <= FIT_SUB_LENGTH ? text : text.substring(0, FIT_SUB_LENGTH) + "…";
  }

  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

  private static long millisSince(long nanos) {
    return (System.nanoTime() - nanos) / 1_000_000;
  }
}
