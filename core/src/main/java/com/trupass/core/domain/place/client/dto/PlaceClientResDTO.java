package com.trupass.core.domain.place.client.dto;

import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
}
