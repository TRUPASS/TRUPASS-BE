package com.trupass.core.domain.place.client.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

/** 장소 검색 client가 돌려주는 결과. 엔진과 상관없는 모양이다. */
public final class PlaceClientResDTO {
  private PlaceClientResDTO() {}

  /** 주소의 호스트({@code www.}와 끝의 점 제외). 잘못된 주소면 {@code null}. */
  public static String hostOf(String url) {
    if (url == null || url.isBlank()) {
      return null;
    }
    try {
      String host = URI.create(url.strip()).getHost();
      if (host == null) {
        return null;
      }
      host = host.toLowerCase(Locale.ROOT);
      // 끝의 점(FQDN 표기, tabelog.com.)을 뗀다. 남겨 두면 도메인 비교에서 다른 호스트로 보인다.
      while (host.endsWith(".")) {
        host = host.substring(0, host.length() - 1);
      }
      return host.startsWith("www.") ? host.substring(4) : host;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * 엔진마다 다른 날짜 문자열을 읽는다. 시간대가 없으면 UTC로 본다. 못 읽으면 {@code null}.
   *
   * <p>예: {@code 2026-11-20T09:00:00Z}, {@code 2026-11-20T18:00:00.000+09:00}, {@code
   * 2026-11-20T09:00:00}, {@code 2026-11-20}.
   */
  public static Instant parseInstant(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String text = value.strip();
    try {
      return OffsetDateTime.parse(text).toInstant();
    } catch (DateTimeException ignored) {
      // 시간대가 없는 형식을 차례로 본다.
    }
    try {
      return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
    } catch (DateTimeException ignored) {
      // 날짜만 있는 형식
    }
    try {
      return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text)
          .atStartOfDay()
          .toInstant(ZoneOffset.UTC);
    } catch (DateTimeException e) {
      return null;
    }
  }

  /**
   * 웹 근거 한 건. 검색 API가 준 발췌(snippet)까지만 담고 원문 전체는 가져오지 않는다.
   *
   * @param imageUrl 검색 API가 준 대표 이미지. 없으면 {@code null}.
   * @param siteName 사이트 이름 또는 호스트(예: {@code ja.wikipedia.org}).
   * @param publishedAt 글 작성 시각. 엔진이 주지 않으면 {@code null}.
   * @param engine 결과를 낸 엔진(SearXNG면 위키백과·빙 같은 실제 검색엔진 이름).
   */
  public record WebDocument(
      String url,
      String title,
      String snippet,
      String imageUrl,
      String siteName,
      Instant publishedAt,
      String engine) {}

  /**
   * 화면의 "웹 검색으로 찾은 후기" 한 건. 받은 그대로 보여 주기만 하고 LLM 입력이나 순위 계산에 쓰지 않는다(카카오 검색 API 운영정책).
   *
   * @param thumbnailUrl 검색 API가 준 썸네일. 없으면 {@code null}(원문 {@code og:image}로 채울 수 있다).
   */
  public record ReviewLink(
      String url,
      String title,
      String snippet,
      String siteName,
      String thumbnailUrl,
      Instant postedAt) {}

  /**
   * 장소 대표 사진 한 장(이미지 검색). 받은 그대로 화면에만 보여 주고 LLM 입력이나 순위 계산에 쓰지 않는다(카카오 검색 API 운영정책).
   *
   * @param imageUrl 원본 이미지 주소(https만). 없으면 {@code null}(화면은 {@code thumbnailUrl}을 쓴다).
   * @param thumbnailUrl 검색 API가 준 썸네일(https).
   * @param pageUrl 사진이 실린 문서 주소(http·https만). 없으면 {@code null}.
   */
  public record PlaceImage(String imageUrl, String thumbnailUrl, String pageUrl) {}

  /**
   * 지도 서비스(Google Places)가 가진 장소 사진 한 장의 정보. 사진 주소는 따로 받는다({@code PlaceMapPhotoClient#photoUri}).
   * Google 약관상 사진 이름은 저장하지 않는다(그때그때 받아 쓴다).
   *
   * @param name 사진 리소스 이름({@code places/<장소 ID>/photos/<사진>}).
   * @param pageUrl 지도 서비스의 그 사진 주소(https, Google 호스트). 없으면 {@code null}.
   * @param author 사진을 올린 사람 이름. 없으면 {@code null}.
   */
  public record MapPhotoRef(String name, String pageUrl, String author) {}

  /**
   * LLM 장소 선정 결과(agent {@code PlaceSelectResponse}). agent가 후보에 없는 key나 받지 않은 근거 번호를 버렸지만, core가 한
   * 번 더 확인한다.
   *
   * @param phrases 요청 문장을 나눈 구절(화면의 "요청: …" 태그에 쓴다).
   * @param areaKo 동네 이름의 한국어 표기(예: 우에노). 모르면 {@code null}.
   * @param picks 고른 장소. 묶음 순서이고 묶음 안에서는 추천 순서다.
   * @param llmCalled false면 agent가 캐시에서 꺼낸 결과다.
   */
  public record Selection(
      List<String> phrases,
      @JsonProperty("area_ko") String areaKo,
      List<SelectionPick> picks,
      @JsonProperty("llm_called") boolean llmCalled,
      @JsonProperty("prompt_tokens") Integer promptTokens,
      @JsonProperty("output_tokens") Integer outputTokens) {}

  /**
   * 고른 장소 하나.
   *
   * @param key 후보 key({@code P1} …).
   * @param group 묶음 key.
   * @param nameKo 한국어 이름(예: 국립서양미술관).
   * @param kind 한국어 종류(예: 미술관, 라멘집).
   * @param reason 한 줄 이유(근거나 후보 정보에 있는 사실만).
   * @param fitPhrase {@link Selection#phrases} 중 이 장소와 맞는 구절. 없으면 {@code null}.
   * @param evidence 이유에 쓴 근거 번호.
   */
  public record SelectionPick(
      String key,
      String group,
      @JsonProperty("name_ko") String nameKo,
      String kind,
      String reason,
      @JsonProperty("fit_phrase") String fitPhrase,
      List<Integer> evidence) {}

  /**
   * 지도 서비스의 장소 평점.
   *
   * @param rating 1.0 ~ 5.0
   * @param count 평점을 준 사람 수
   * @param pageUrl 지도 서비스의 그 장소 주소. 쓸 수 없는 주소면 {@code null}
   */
  public record MapRating(double rating, int count, String pageUrl) {}

  /** 걸어가는 실제 길. */
  public record WalkRoute(int seconds, int meters) {}
}
