package com.trupass.core.domain.document.service;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.util.HtmlUtils;

/** 여행 메일의 제목과 본문. 같은 내용을 글과 HTML로 만든다. */
record MailText(String subject, String plain, String html) {

  /** 본문 아래의 링크 하나. */
  record Link(String label, String url) {}

  /**
   * @param lines 항목. 한 줄에 하나
   * @param closing 항목 아래에 적는 안내
   * @param link 내 여행 주소. 없으면 적지 않는다
   */
  static MailText of(
      String heading,
      List<String> lines,
      List<String> closing,
      @Nullable String link,
      boolean testNotice) {
    return of(
        heading,
        lines,
        closing,
        link == null ? List.of() : List.of(new Link("내 여행에서 보기", link)),
        testNotice);
  }

  static MailText of(
      String heading,
      List<String> lines,
      List<String> closing,
      List<Link> links,
      boolean testNotice) {
    StringBuilder plain = new StringBuilder(heading).append("\n\n");
    StringBuilder html =
        new StringBuilder("<!DOCTYPE html><html lang=\"ko\"><body><h2>")
            .append(escape(heading))
            .append("</h2>");
    if (testNotice) {
      line(plain, html, TripDocumentWriter.TEST_NOTICE);
    }
    lines.forEach(line -> line(plain, html, line));
    plain.append('\n');
    closing.forEach(line -> line(plain, html, line));
    for (Link link : links) {
      plain.append(link.label()).append(": ").append(link.url()).append('\n');
      html.append("<p><a href=\"")
          .append(escape(link.url()))
          .append("\">")
          .append(escape(link.label()))
          .append("</a></p>");
    }
    html.append("</body></html>");
    return new MailText(
        "[Trupass] " + (testNotice ? "(테스트) " : "") + heading, plain.toString(), html.toString());
  }

  /** 내 여행 상세 주소. 화면 주소를 설정하지 않았으면 null. */
  static @Nullable String tripLink(String appUrl, Long tripId) {
    return appUrl.isEmpty() ? null : appUrl + "/trips/" + tripId;
  }

  private static void line(StringBuilder plain, StringBuilder html, String line) {
    plain.append(line).append('\n');
    html.append("<p>").append(escape(line)).append("</p>");
  }

  private static String escape(String text) {
    return HtmlUtils.htmlEscape(text, "UTF-8");
  }
}
