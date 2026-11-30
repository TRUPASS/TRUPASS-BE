package com.trupass.core.domain.place.service;

import java.util.Set;

/**
 * 웹 근거를 어디까지 써도 되는지. 다음 단계에서 LLM에 넘길 때 {@code AI_INPUT}만 넘긴다.
 *
 * <ul>
 *   <li>{@code AI_INPUT}: 검색 API가 준 발췌를 요약 근거로 써도 된다.
 *   <li>{@code LINK_ONLY}: 제목과 링크만 보여 준다. 약관이 콘텐츠 재사용을 막거나(타베로그·레딧), 회원 공간·SNS라 발췌를 근거로 삼기 어렵다.
 * </ul>
 *
 * <p>이름 대조(언급 수 세기)는 글을 다시 내보내지 않으므로 두 종류 모두에 한다.
 */
final class PlaceSourcePolicy {
  static final String AI_INPUT = "AI_INPUT";
  static final String LINK_ONLY = "LINK_ONLY";

  private static final Set<String> LINK_ONLY_DOMAINS =
      Set.of(
          "tabelog.com",
          "reddit.com",
          "naver.com",
          "instagram.com",
          "tiktok.com",
          "facebook.com",
          "x.com",
          "twitter.com",
          "threads.net",
          "youtube.com",
          "youtu.be");

  private PlaceSourcePolicy() {}

  static String usageOf(String rawHost) {
    if (rawHost == null) {
      return LINK_ONLY;
    }
    String host = rawHost.toLowerCase(java.util.Locale.ROOT);
    while (host.endsWith(".")) {
      host = host.substring(0, host.length() - 1);
    }
    for (String domain : LINK_ONLY_DOMAINS) {
      if (host.equals(domain) || host.endsWith("." + domain)) {
        return LINK_ONLY;
      }
    }
    return AI_INPUT;
  }
}
