package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.PlaceWebSearchClients;
import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.enums.PlaceGroup;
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
import java.util.Optional;
import java.util.Set;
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
 *   <li>웹 검색(엔진 교체 가능)을 먼저 띄워 두고, 그동안 장소 DB에서 묶음별 후보를 읽는다.
 *   <li>근거 제목·발췌에 후보 이름이 나오는지 대조하고, 요청 낱말과 분류를 맞춰 점수를 매긴다({@link PlaceRanker}).
 *   <li>요청 맞춤 · 명소 · 음식점 · 쇼핑으로 나눈다. 가까운 곳이 모자라면 범위를 한 번 넓힌다.
 *   <li>고른 장소마다 표시 전용 후기를 찾고, 썸네일이 없으면 원문 {@code og:image}로 채운다.
 * </ol>
 *
 * <p>LLM은 쓰지 않는다. 다음 단계에서 agent가 이 후보·근거 안에서만 고르고 이유를 쓴다. 웹 검색·후기 검색이 실패해도 장소 데이터만으로 결과를 내고 {@code
 * notices}에 적는다. 외부 호출은 트랜잭션 밖에서 한다(규칙 6).
 */
@Service
public class PlaceSearchService {
  static final int DEFAULT_PER_GROUP = 3;
  static final int DOCUMENTS_PER_QUERY = 10;
  static final int REVIEWS_PER_PLACE = 3;
  static final int MAX_THUMBNAIL_FETCHES = 16;
  private static final int FIT_SUB_LENGTH = 30;
  private static final Map<String, String> CITY_JA = Map.of("TYO", "東京", "OSA", "大阪", "FUK", "福岡");
  private static final String DATA_NOTICE =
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

  /** 검색어 하나. {@code fromRequest}면 그 근거에 나온 장소를 "요청 맞춤"으로 본다. */
  private record SearchQuery(String text, String language, boolean fromRequest) {}

  private record QueryOutcome(
      SearchQuery query, List<PlaceClientResDTO.WebDocument> documents, String errorCode) {}

  /** 근거 한 건과 대조용으로 표기를 맞춘 글. */
  private record NumberedEvidence(
      PlaceResDTO.Evidence evidence, String normalizedText, boolean fromRequest) {}

  private final PlaceRepository placeRepository;
  private final PlaceWebSearchClients webSearchClients;
  private final ReviewLinkClient reviewLinkClient;
  private final LinkPreviewClient linkPreviewClient;
  private final CityCatalog cityCatalog;

  public PlaceSearchService(
      PlaceRepository placeRepository,
      PlaceWebSearchClients webSearchClients,
      ReviewLinkClient reviewLinkClient,
      LinkPreviewClient linkPreviewClient,
      CityCatalog cityCatalog) {
    this.placeRepository = placeRepository;
    this.webSearchClients = webSearchClients;
    this.reviewLinkClient = reviewLinkClient;
    this.linkPreviewClient = linkPreviewClient;
    this.cityCatalog = cityCatalog;
  }

  public PlaceResDTO.DevSearch search(PlaceReqDTO.DevSearch request) {
    long started = System.nanoTime();
    CityCatalog.City city =
        cityCatalog
            .byCode(request.cityCode())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.UNSUPPORTED_CITY));
    String release =
        placeRepository
            .findDataRelease(city.code())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.PLACES_NOT_LOADED));
    PlaceWebSearchClient engine =
        webSearchClients
            .configured(request.engine())
            .orElseThrow(() -> new GeneralException(PlaceErrorCode.UNKNOWN_ENGINE));
    int perGroup = request.perGroup() == null ? DEFAULT_PER_GROUP : request.perGroup();
    String requestText = request.request() == null ? "" : request.request().strip();
    List<Keyword> keywords = PlaceRequestKeywords.match(requestText);
    List<String> notices = new ArrayList<>();

    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      // 1. 후보를 먼저 읽는다. 후보 주소로 숙소 동네 이름을 정해 검색어에 넣는다.
      long candidatesStarted = System.nanoTime();
      Map<GroupSpec, List<PlaceCandidate>> candidates = loadCandidates(city.code(), request);
      long candidatesMs = millisSince(candidatesStarted);
      String area =
          PlaceAreaNames.nearestArea(candidates.values().stream().flatMap(List::stream).toList())
              .orElse(null);
      List<SearchQuery> queries = queries(request, city, area, requestText, keywords);
      long webSearchStarted = System.nanoTime();
      List<CompletableFuture<QueryOutcome>> searches =
          queries.stream()
              .map(q -> CompletableFuture.supplyAsync(() -> runQuery(engine, q), executor))
              .toList();
      List<QueryOutcome> outcomes = searches.stream().map(CompletableFuture::join).toList();
      long webSearchMs = millisSince(webSearchStarted);
      List<NumberedEvidence> evidence = numberEvidence(outcomes);
      addSearchNotices(engine, outcomes, notices);

      // 2. 점수와 중복 정리
      List<RankedPlace> ranked = rank(candidates, evidence, keywords);

      // 3. 묶음 나누기
      List<GroupDraft> drafts = groups(ranked, perGroup, requestText, keywords);

      // 4. 표시 전용 후기와 썸네일
      long reviewsStarted = System.nanoTime();
      Map<Long, List<PlaceClientResDTO.ReviewLink>> reviews =
          Boolean.FALSE.equals(request.reviewLinks())
              ? Map.of()
              : findReviews(drafts, city, executor, notices);
      long reviewsMs = millisSince(reviewsStarted);
      long thumbnailsStarted = System.nanoTime();
      Map<String, String> ogImages =
          Boolean.FALSE.equals(request.thumbnails()) ? Map.of() : findOgImages(reviews, executor);
      long thumbnailsMs = millisSince(thumbnailsStarted);

      return new PlaceResDTO.DevSearch(
          engine.engine(),
          webSearchClients.configuredEngines(),
          city.code(),
          area,
          request.latitude(),
          request.longitude(),
          requestText,
          keywords.stream().map(Keyword::word).toList(),
          outcomes.stream()
              .map(o ->
                  new PlaceResDTO.QueryResult(
                      o.query().text(), o.query().language(), o.documents().size(), o.errorCode()))
              .toList(),
          toGroups(drafts, reviews, ogImages),
          evidence.stream().map(NumberedEvidence::evidence).toList(),
          notices,
          DATA_NOTICE.formatted(release),
          new PlaceResDTO.Timing(
              millisSince(started), candidatesMs, webSearchMs, reviewsMs, thumbnailsMs));
    }
  }

  /**
   * 직접 준 검색어가 없으면 만든다. 일본어 글에는 일본어 장소 이름이 나와서 이름 대조가 되므로 일본어 검색어를 중심에 둔다.
   *
   * <ol>
   *   <li>요청 문장 그대로(한국어). 한국어 후기는 한국어 장소 이름을 써서 지금은 대조가 잘 안 되지만, 근거 목록과 다음 단계(LLM)에 쓴다.
   *   <li>요청 낱말의 일본어(東京 上野 美術館 建築). 요청과 맞는 장소를 찾는다.
   *   <li>동네 명소·음식 추천(東京 上野 観光 おすすめ). 요청과 상관없는 인기 신호다.
   * </ol>
   */
  private static List<SearchQuery> queries(
      PlaceReqDTO.DevSearch request,
      CityCatalog.City city,
      String area,
      String requestText,
      List<Keyword> keywords) {
    if (request.queries() != null && !request.queries().isEmpty()) {
      return request.queries().stream()
          .map(q ->
              new SearchQuery(q.text().strip(), q.language() == null ? "ko" : q.language(), true))
          .toList();
    }
    String place =
        CITY_JA.getOrDefault(city.code(), city.nameEn()) + (area == null ? "" : " " + area);
    List<SearchQuery> queries = new ArrayList<>();
    if (!requestText.isEmpty()) {
      queries.add(new SearchQuery(city.nameKo() + " " + requestText, "ko", true));
    }
    if (!keywords.isEmpty()) {
      String japanese =
          String.join(" ", keywords.stream().map(Keyword::japanese).distinct().toList());
      queries.add(new SearchQuery(place + " " + japanese + " おすすめ", "ja", true));
    }
    queries.add(new SearchQuery(place + " 観光 おすすめ スポット", "ja", false));
    queries.add(new SearchQuery(place + " グルメ おすすめ", "ja", false));
    return queries;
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
      String cityCode, PlaceReqDTO.DevSearch request) {
    double lat = request.latitude();
    double lon = request.longitude();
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

  private record GroupDraft(
      String key, String title, String sub, int radius, List<RankedPlace> places) {}

  private static List<GroupDraft> groups(
      List<RankedPlace> ranked, int perGroup, String requestText, List<Keyword> keywords) {
    List<GroupDraft> drafts = new ArrayList<>();
    Set<Long> used = new HashSet<>();
    if (!requestText.isEmpty()) {
      // 요청에서 분류 낱말을 찾았으면 그 분류와 맞는 곳만, 못 찾았으면 요청 검색어 근거에 나온 곳을 넣는다.
      List<RankedPlace> matching =
          ranked.stream()
              .filter(
                  r -> keywords.isEmpty() ? r.requestEvidence() : !r.matchedKeywords().isEmpty())
              .toList();
      List<RankedPlace> fit = fitPicks(matching, keywords, perGroup);
      fit.forEach(r -> used.add(r.place().id()));
      String sub =
          keywords.isEmpty()
              ? shorten(requestText)
              : String.join(" · ", keywords.stream().map(Keyword::word).toList());
      int radius = SPECS.stream().mapToInt(GroupSpec::widerRadius).max().orElse(0);
      drafts.add(new GroupDraft("fit", "요청 맞춤", sub, radius, fit));
    }
    for (GroupSpec spec : SPECS) {
      List<RankedPlace> pool =
          ranked.stream()
              .filter(r -> r.place().group() == spec.group() && !used.contains(r.place().id()))
              .toList();
      // 기본 범위 안의 곳과, 넓힌 범위 안이라도 웹 근거에 이름이 나온 곳 중에서 점수 순으로 고른다.
      // 그래도 모자라면 넓힌 범위 전체에서 채운다.
      List<RankedPlace> picked =
          pool.stream()
              .filter(
                  r -> r.place().distanceMeters() <= spec.radius() || !r.evidenceNos().isEmpty())
              .filter(r -> r.place().distanceMeters() <= spec.widerRadius())
              .limit(perGroup)
              .toList();
      if (picked.size() < perGroup) {
        picked = fill(pool, picked, spec.widerRadius(), perGroup);
      }
      int radius =
          picked.stream().anyMatch(r -> r.place().distanceMeters() > spec.radius())
              ? spec.widerRadius()
              : spec.radius();
      picked.forEach(r -> used.add(r.place().id()));
      drafts.add(
          new GroupDraft(spec.key(), spec.title(), spec.sub().apply(radius), radius, picked));
    }
    return drafts;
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

  /** 고른 장소마다 "도시 장소 이름"으로 후기를 찾는다. 실패한 장소는 후기 없이 둔다. */
  private Map<Long, List<PlaceClientResDTO.ReviewLink>> findReviews(
      List<GroupDraft> drafts,
      CityCatalog.City city,
      ExecutorService executor,
      List<String> notices) {
    Map<Long, CompletableFuture<Optional<List<PlaceClientResDTO.ReviewLink>>>> futures =
        new LinkedHashMap<>();
    for (GroupDraft draft : drafts) {
      for (RankedPlace r : draft.places()) {
        String query = city.nameKo() + " " + r.place().name();
        futures.put(
            r.place().id(), CompletableFuture.supplyAsync(() -> searchReviews(query), executor));
      }
    }
    Map<Long, List<PlaceClientResDTO.ReviewLink>> reviews = new LinkedHashMap<>();
    int failed = 0;
    for (var entry : futures.entrySet()) {
      Optional<List<PlaceClientResDTO.ReviewLink>> links = entry.getValue().join();
      if (links.isEmpty()) {
        failed++;
      }
      reviews.put(entry.getKey(), links.orElse(List.of()));
    }
    if (failed > 0) {
      notices.add("후기 검색에 실패한 장소가 " + failed + "곳 있습니다.");
    }
    return reviews;
  }

  private Optional<List<PlaceClientResDTO.ReviewLink>> searchReviews(String query) {
    try {
      return Optional.of(
          reviewLinkClient.search(new PlaceClientReqDTO.ReviewSearch(query, REVIEWS_PER_PLACE)));
    } catch (RuntimeException e) {
      log.debug("review search failed: {}", e.toString());
      return Optional.empty();
    }
  }

  /** 썸네일이 없는 후기의 원문 대표 이미지. 호출 수를 {@value #MAX_THUMBNAIL_FETCHES}건으로 묶는다. */
  private Map<String, String> findOgImages(
      Map<Long, List<PlaceClientResDTO.ReviewLink>> reviews, ExecutorService executor) {
    List<String> urls =
        reviews.values().stream()
            .flatMap(List::stream)
            .filter(link -> link.thumbnailUrl() == null)
            .map(PlaceClientResDTO.ReviewLink::url)
            .distinct()
            .limit(MAX_THUMBNAIL_FETCHES)
            .toList();
    Map<String, CompletableFuture<Optional<String>>> futures = new LinkedHashMap<>();
    for (String url : urls) {
      futures.put(
          url, CompletableFuture.supplyAsync(() -> linkPreviewClient.imageOf(url), executor));
    }
    Map<String, String> images = new LinkedHashMap<>();
    futures.forEach((url, future) -> future.join().ifPresent(image -> images.put(url, image)));
    return images;
  }

  private static List<PlaceResDTO.Group> toGroups(
      List<GroupDraft> drafts,
      Map<Long, List<PlaceClientResDTO.ReviewLink>> reviews,
      Map<String, String> ogImages) {
    List<PlaceResDTO.Group> groups = new ArrayList<>();
    int no = 0;
    for (GroupDraft draft : drafts) {
      List<PlaceResDTO.Place> places = new ArrayList<>();
      for (RankedPlace r : draft.places()) {
        PlaceCandidate p = r.place();
        PlaceRanker.Score s = r.score();
        places.add(
            new PlaceResDTO.Place(
                ++no,
                p.id(),
                p.name(),
                p.nameAlt(),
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
                r.evidenceNos(),
                r.matchedKeywords(),
                new PlaceResDTO.Score(
                    s.total(), s.base(), s.category(), s.proximity(), s.evidence(), s.keyword()),
                toReviews(reviews.getOrDefault(p.id(), List.of()), ogImages)));
      }
      groups.add(
          new PlaceResDTO.Group(draft.key(), draft.title(), draft.sub(), draft.radius(), places));
    }
    return groups;
  }

  private static List<PlaceResDTO.Review> toReviews(
      List<PlaceClientResDTO.ReviewLink> links, Map<String, String> ogImages) {
    return links.stream()
        .map(link -> {
          String og = ogImages.get(link.url());
          String thumbnail = link.thumbnailUrl() != null ? link.thumbnailUrl() : og;
          String source = link.thumbnailUrl() != null ? "search" : og != null ? "og:image" : null;
          return new PlaceResDTO.Review(
              link.url(), link.title(), link.siteName(), thumbnail, source, link.postedAt());
        })
        .toList();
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
