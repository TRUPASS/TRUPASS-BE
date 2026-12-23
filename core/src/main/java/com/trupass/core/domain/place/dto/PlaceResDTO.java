package com.trupass.core.domain.place.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class PlaceResDTO {
  private PlaceResDTO() {}

  /**
   * 장소 검색 결과(로컬 확인용). FE {@code /places} 화면의 묶음(요청 맞춤 · 많이 찾는 명소 · 주변 음식점)에 쇼핑을 더한 모양이다.
   *
   * @param engine 이번에 쓴 웹 근거 엔진.
   * @param availableEngines 키·주소가 설정돼 지금 고를 수 있는 엔진들.
   * @param area 숙소 주변 동네 이름(가까운 장소 주소에서 뽑음, 예: 上野). 못 정하면 {@code null}.
   * @param areaKo 동네 이름의 한국어 표기(LLM, 예: 우에노). 점수 순으로 골랐으면 {@code null}.
   * @param request 요청 문장과 수정 요청을 이은 글.
   * @param matchedKeywords 요청 문장에서 찾은 낱말(분류와 잇는 고정 표 기준).
   * @param phrases LLM이 요청을 나눈 구절. 점수 순으로 골랐으면 빈 목록.
   * @param selectedBy {@code LLM} | {@code RULE}(점수 순).
   * @param evidence 웹 근거 전체. 장소의 {@code evidenceNos}가 이 번호를 가리킨다.
   * @param notices 웹 검색·AI 선정·후기 검색이 실패해 장소 데이터만으로 고른 경우 등의 안내.
   * @param dataNotice 장소 데이터 출처 표기.
   */
  public record DevSearch(
      String engine,
      List<String> availableEngines,
      String cityCode,
      String area,
      String areaKo,
      double latitude,
      double longitude,
      String request,
      List<String> matchedKeywords,
      List<String> phrases,
      String selectedBy,
      List<QueryResult> queries,
      List<Group> groups,
      List<Evidence> evidence,
      List<String> notices,
      String dataNotice,
      Timing timing) {}

  /**
   * 웹 검색어 하나의 결과.
   *
   * @param errorCode 실패했으면 에러 코드(예: {@code PLACE502_1}), 성공이면 {@code null}.
   */
  public record QueryResult(String text, String language, int documentCount, String errorCode) {}

  /**
   * 장소 묶음.
   *
   * @param key {@code fit}(요청 맞춤) | {@code sight} | {@code food} | {@code shopping}.
   * @param sub 묶음 설명(예: "숙소 2km 이내", "도보 5분 이내"). 가까운 곳이 모자라 넓혀 찾았으면 넓힌 범위가 적힌다.
   */
  public record Group(String key, String title, String sub, int radiusMeters, List<Place> places) {}

  /**
   * 장소 하나.
   *
   * @param no 지도 번호(묶음을 이어서 1부터).
   * @param name 현지 이름(장소 데이터 그대로, 일본은 대개 일본어, 다른 나라는 현지어·영어).
   * @param nameKo LLM이 붙인 한국어 이름. 점수 순으로 골랐으면 {@code null}.
   * @param kind 한국어 종류(LLM 또는 분류 표).
   * @param why 한 줄 이유(LLM 또는 규칙 문장).
   * @param fit 이 장소와 맞는 요청 구절(LLM) 또는 요청 낱말(규칙). 화면의 "요청: …" 태그.
   * @param walk "도보 약 6분"(직선거리 × 1.3, 분당 80m 어림값).
   * @param distance "450m", "1.2km"(직선거리).
   * @param mentions 이름이 나온 웹 근거 수.
   * @param evidenceNos 이름이 나온 웹 근거와 LLM이 이유에 쓴 근거의 번호.
   * @param matchedKeywords 이 장소와 맞은 요청 낱말.
   * @param reviews 표시 전용 후기(카카오 블로그 검색 등). 받은 그대로이고 순위 계산에 쓰지 않았다.
   */
  public record Place(
      int no,
      Long placeId,
      String name,
      String nameKo,
      String nameAlt,
      String kind,
      String why,
      String fit,
      String group,
      String category,
      double latitude,
      double longitude,
      int distanceMeters,
      String distance,
      int walkMinutes,
      String walk,
      String website,
      String address,
      double confidence,
      int sourceCount,
      int mentions,
      List<Integer> evidenceNos,
      List<String> matchedKeywords,
      Score score,
      List<Review> reviews) {}

  /** 점수 항목. 합계로 순위를 정한다. */
  public record Score(
      double total,
      double base,
      double category,
      double proximity,
      double evidence,
      double keyword) {}

  /**
   * 웹 근거 한 건.
   *
   * @param usage {@code AI_INPUT}(발췌를 요약 근거로 써도 됨) | {@code LINK_ONLY}(제목·링크만).
   */
  public record Evidence(
      int no,
      String url,
      String title,
      String snippet,
      String siteName,
      String imageUrl,
      Instant publishedAt,
      String engine,
      String query,
      String usage) {}

  /**
   * 표시 전용 후기 한 건.
   *
   * @param thumbnailSource {@code search}(검색 API가 준 썸네일) | {@code og:image}(원문 대표 이미지) | {@code
   *     null}(없음, 화면은 사이트 마크로 대체).
   */
  public record Review(
      String url,
      String title,
      String siteName,
      String thumbnailUrl,
      String thumbnailSource,
      Instant postedAt) {}

  /**
   * 단계별 걸린 시간(밀리초).
   *
   * @param selectionMs LLM 선정.
   * @param reviewsMs 후기 검색과 썸네일({@code og:image}).
   */
  public record Timing(
      long totalMs, long candidatesMs, long webSearchMs, long selectionMs, long reviewsMs) {}

  /**
   * 숙소 위치와 추천 장소 화면 한 장({@code POST·GET /searches/{searchId}/versions/{versionNo}/places}).
   *
   * @param recommendationNo 이 검색 버전에서 몇 번째 추천인지(수정 요청을 보낼 때마다 1씩 는다).
   * @param createdAt 추천을 만든 시각(화면의 "검색 2026.11.10 14:06").
   * @param hotel 추천 기준 숙소. {@code current}가 false면 그 뒤에 조합의 숙소를 바꾼 것이다(다시 요청하면 새 숙소 기준으로 찾는다).
   * @param area 숙소 주변 동네 이름(현지 표기, 예: 上野). 못 정하면 {@code null}.
   * @param areaKo 동네의 한국어 이름(AI, 예: 우에노). 없으면 {@code null}이다. 화면 제목은 {@code area}나 숙소 이름으로 대신한다.
   * @param request 새 검색 화면의 체험 문장. 비어 있을 수 있다.
   * @param revisions 지금까지 적용한 장소 수정 요청(오래된 것부터).
   * @param phrases AI가 요청을 나눈 구절. 장소의 {@code fit}은 이 중 하나다. AI를 못 썼으면 빈 배열.
   * @param selectedBy {@code LLM} | {@code RULE}. RULE이면 AI 없이 점수 순으로 골랐고, 장소 이름이 현지 표기다({@code
   *     notices}에 이유).
   * @param placeCount 고른 장소 수(화면 제목 "맞춤 추천 장소 9곳").
   * @param groups 묶음: 요청 맞춤(fit, 요청이 있을 때만) · 많이 찾는 명소(sight) · 주변 음식점(food) · 쇼핑(shopping).
   * @param sources 웹 근거. 장소의 {@code evidenceNos}가 이 번호를 가리킨다.
   * @param sourceSummary 오른쪽 "검색 출처" 칸에 쓰는 요약.
   * @param notices 웹 검색 · AI 선정 · 후기 검색이 실패한 경우 등의 안내.
   * @param dataNotice 장소 데이터 출처 표기(화면 아래에 적는다).
   */
  public record Recommendation(
      Long searchId,
      int versionNo,
      int recommendationNo,
      Instant createdAt,
      Hotel hotel,
      String area,
      String areaKo,
      String request,
      List<String> revisions,
      List<String> phrases,
      String selectedBy,
      int placeCount,
      List<RecommendedGroup> groups,
      List<Source> sources,
      SourceSummary sourceSummary,
      List<String> notices,
      String dataNotice) {}

  /**
   * 추천 기준 숙소(지도 가운데 핀).
   *
   * @param latitude 숙소 위도. 공급사가 좌표를 주지 않았고 위치 검색으로도 찾지 못하면 {@code null}이다.
   * @param longitude 숙소 경도. 위도와 같다.
   * @param current 지금 고른 조합의 숙소와 같은지.
   */
  public record Hotel(
      Long stayOfferId,
      String name,
      String address,
      @Schema(nullable = true, example = "35.7126") Double latitude,
      @Schema(nullable = true, example = "139.7792") Double longitude,
      boolean current) {}

  /**
   * 장소 묶음.
   *
   * @param sub 묶음 설명(예: "숙소 2km 이내", "도보 5분 이내", 요청 맞춤은 "미술관 · 건축물 탐방").
   * @param places 고른 장소. 요청 맞춤은 맞는 곳이 없으면 빈 배열이다.
   */
  public record RecommendedGroup(
      String key, String title, String sub, int radiusMeters, List<RecommendedPlace> places) {}

  /**
   * 추천 장소 하나.
   *
   * @param no 지도 번호(묶음을 이어서 1부터).
   * @param name 화면 이름. AI가 붙인 한국어 이름이고, 없으면 현지 이름이다.
   * @param localName 현지 이름(일본은 대개 일본어, 다른 나라는 현지어·영어).
   * @param nameAlt 현지 이름 괄호에 있던 다른 표기(영문 등).
   * @param kind 종류(예: 미술관, 라멘집).
   * @param why 한 줄 이유.
   * @param fit 이 장소와 맞는 요청 구절(화면의 "요청: …" 태그). 없으면 {@code null}.
   * @param walk "도보 약 6분"(직선거리 × 1.3, 분당 80m 어림값).
   * @param distance "450m"(직선거리).
   * @param mapUrl 구글 지도 검색 링크.
   * @param evidenceNos 이 장소가 나온 웹 근거 번호({@code sources}).
   * @param photoUrl 대표 사진(표시 전용). 이미지 검색으로 찾은 사진이고, 못 찾았으면 Google Maps 사진이다({@code photoSource}).
   *     이미지 검색 사진은 원본이 https가 아니면 썸네일이다. 없으면 {@code null}.
   * @param photoThumbnailUrl 대표 사진 썸네일(https). 없거나 Google Maps 사진이면 {@code null}.
   * @param photoPageUrl 대표 사진이 실린 문서(출처 링크). Google Maps 사진이면 Google Maps의 그 사진 주소다. 없으면 {@code
   *     null}.
   * @param photoSource 대표 사진 출처. {@code IMAGE_SEARCH}(이미지 검색) | {@code GOOGLE_MAPS}(Google Maps).
   *     사진이 없으면 {@code null}. {@code GOOGLE_MAPS}면 화면에 "Google Maps" 출처를 함께 보여야 한다. Google Maps 사진은
   *     저장하지 않고 응답마다 찾으므로 같은 추천이라도 있다가 없을 수 있다.
   * @param photoAuthor Google Maps 사진을 올린 사람 이름(출처와 함께 표시한다). 이미지 검색 사진이거나 없으면 {@code null}.
   * @param reviews 웹 검색으로 찾은 후기(표시 전용). 없으면 빈 배열.
   */
  public record RecommendedPlace(
      int no,
      String name,
      String localName,
      String nameAlt,
      String kind,
      String why,
      String fit,
      String category,
      double latitude,
      double longitude,
      int distanceMeters,
      String distance,
      int walkMinutes,
      String walk,
      String website,
      String mapUrl,
      String address,
      List<Integer> evidenceNos,
      @Schema(nullable = true) String photoUrl,
      @Schema(nullable = true) String photoThumbnailUrl,
      @Schema(nullable = true) String photoPageUrl,
      @Schema(
              nullable = true,
              allowableValues = {"IMAGE_SEARCH", "GOOGLE_MAPS"},
              description =
                  "대표 사진 출처. GOOGLE_MAPS면 화면에 \"Google Maps\" 출처를 함께 표시해야 한다. 사진이 없으면 null.")
          String photoSource,
      @Schema(nullable = true, description = "Google Maps 사진을 올린 사람 이름. 이미지 검색 사진이거나 없으면 null.")
          String photoAuthor,
      List<Review> reviews) {}

  /**
   * 웹 근거 한 건. 발췌는 주지 않는다.
   *
   * @param usage {@code AI_INPUT}(AI가 읽은 근거) | {@code LINK_ONLY}(제목·링크만 보여 주는 근거).
   */
  public record Source(int no, String url, String title, String siteName, String usage) {}

  /**
   * "검색 출처" 요약.
   *
   * @param placeData 장소 데이터 이름.
   * @param webEngine 웹 근거 엔진(searxng | tavily | exa | mock).
   * @param reviewSites 후기가 나온 사이트(호스트, 많은 순).
   */
  public record SourceSummary(
      String placeData,
      int placeCount,
      String webEngine,
      int webSourceCount,
      int reviewCount,
      List<String> reviewSites) {}

  @Schema(description = "추천 장소의 평점과 실제 도보 시간(Google Maps). 화면에 보여 줄 때마다 받고 저장하지 않는다")
  public record MapInfo(
      @Schema(description = "어느 추천의 장소인지. 지금 보고 있는 추천의 recommendationNo 와 다르면 버린다")
          int recommendationNo,
      @Schema(description = "평점 · 도보 시간 옆에 그대로 보여야 하는 출처", example = "Google Maps")
          String attribution,
      @Schema(description = "도보 시간을 하나라도 보여 주면 함께 보여야 하는 안내. 도보 시간이 없으면 null", nullable = true)
          String walkNotice,
      @Schema(description = "값을 하나라도 찾은 장소만 들어 있다") List<PlaceMapInfo> places) {}

  @Schema(description = "장소 한 곳의 평점과 도보 시간. 못 찾은 값은 null 이고, 그때는 추천 응답의 어림값(walk)을 쓴다")
  public record PlaceMapInfo(
      @Schema(description = "추천 응답의 places[].no") int no,
      @Schema(description = "평점(1.0 ~ 5.0)", example = "4.5", nullable = true) Double rating,
      @Schema(description = "평점을 준 사람 수", example = "9214", nullable = true) Integer ratingCount,
      @Schema(description = "Google Maps 의 그 장소 주소", nullable = true) String ratingUrl,
      @Schema(description = "실제 길로 걸어가는 시간(분, 올림)", nullable = true) Integer walkMinutes,
      @Schema(example = "도보 8분", nullable = true) String walk,
      @Schema(description = "실제 길의 거리", example = "652m", nullable = true) String distance) {}
}
