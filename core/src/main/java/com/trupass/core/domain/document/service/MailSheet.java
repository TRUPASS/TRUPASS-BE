package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.web.util.HtmlUtils;

/**
 * 메일 한 통을 위에서 아래로 적는다. 적은 순서대로 글과 HTML을 함께 만든다(PDF는 {@link PdfSheet}).
 *
 * <p>메일 앱은 {@code <style>} · 웹 글꼴 · flex를 지우는 곳이 많아 표와 인라인 스타일만 쓴다. 색은 프론트의 {@code tokens.css}와 같다.
 * 머리 그림은 주소로 부르지 않고 메일에 넣는다. 바깥 그림을 막는 메일 앱에서도 보인다.
 */
final class MailSheet {

  /** 제목 위 표식의 색. */
  enum Tone {
    GOOD("#d2efdd", "#0a6240"),
    INFO("#dcedfa", "#175f99"),
    MUTED("#eef0f7", "#555a82"),
    WARNING("#fde6bd", "#824c01"),
    BAD("#ffdfdc", "#9e1d1c");

    private final String background;
    private final String ink;

    Tone(String background, String ink) {
      this.background = background;
      this.ink = ink;
    }
  }

  /** 항공편 하나. 시각은 공항 현지 시각이다. */
  record Flight(
      String title,
      String name,
      String origin,
      LocalDateTime departingAt,
      String destination,
      LocalDateTime arrivingAt) {

    static Flight of(String title, String airlineName, CheckoutTrip.Leg leg) {
      return new Flight(
          title,
          name(airlineName, leg.flightNo()),
          leg.origin(),
          leg.departingAt(),
          leg.destination(),
          leg.arrivingAt());
    }

    static Flight of(String title, String airlineName, SearchResDTO.FlightLeg leg) {
      return new Flight(
          title,
          name(airlineName, leg.flightNo()),
          leg.origin(),
          leg.departingAt(),
          leg.destination(),
          leg.arrivingAt());
    }

    private static String name(String airlineName, @Nullable String flightNo) {
      return flightNo == null ? airlineName : airlineName + " " + flightNo;
    }
  }

  private enum Block {
    CARD,
    ROW,
    TEXT,
    BUTTON
  }

  /** 머리 그림. 퍼블릭 도메인 하늘 사진에 로고를 얹었다. 화면이 좁으면 줄어든다. */
  static final MailClientReqDTO.InlineImage HEADER =
      new MailClientReqDTO.InlineImage(
          "trupass-header", "trupass.jpg", "image/jpeg", image("header.jpg"));

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN);

  private static final String INK = "#1c1f5a";
  private static final String BODY = "#555a82";
  private static final String MUTED = "#63688d";
  private static final String SKY = "#1971b6";
  private static final String LINE = "#e2e5ef";
  private static final String FONT =
      "-apple-system,BlinkMacSystemFont,'Apple SD Gothic Neo','Malgun Gothic','Noto Sans KR',sans-serif";
  private static final String TABLE =
      "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"";

  private final Tone tone;
  private final String badge;
  private final String heading;
  private final String lead;
  private final StringBuilder plain = new StringBuilder();
  private final StringBuilder html = new StringBuilder();
  private @Nullable Block last;

  /**
   * @param badge 제목 위의 짧은 표식(예: 예약 확정)
   * @param lead 제목 바로 아래 문장. 받은편지함의 미리보기에도 보인다
   */
  MailSheet(Tone tone, String badge, String heading, String lead) {
    this.tone = tone;
    this.badge = badge;
    this.heading = heading;
    this.lead = lead;
  }

  /** 항공편. 출발과 도착을 나란히 적는다. */
  void flight(Flight flight) {
    start(Block.CARD);
    plain
        .append(flight.title())
        .append(": ")
        .append(flight.name())
        .append(", ")
        .append(TripDocumentWriter.dateTime(flight.departingAt()))
        .append(' ')
        .append(TripDocumentWriter.airport(flight.origin()))
        .append(" → ")
        .append(TripDocumentWriter.dateTime(flight.arrivingAt()))
        .append(' ')
        .append(TripDocumentWriter.airport(flight.destination()))
        .append('\n');
    html.append(TABLE)
        .append(" style=\"margin:16px 0 0;border:1px solid ")
        .append(LINE)
        .append(
            ";border-radius:16px\"><tr><td style=\"padding:14px 18px 16px\"><p style=\"margin:0 0 8px;")
        .append(type(13, 20, MUTED))
        .append("\"><strong style=\"color:")
        .append(SKY)
        .append("\">")
        .append(escape(flight.title()))
        .append("</strong>&nbsp; ")
        .append(escape(flight.name()))
        .append("</p>")
        .append(TABLE)
        .append(" style=\"table-layout:fixed\"><tr>");
    airport("left", flight.departingAt(), flight.origin());
    html.append("<td width=\"12%\" align=\"center\" valign=\"top\" style=\"")
        .append(type(20, 30, SKY))
        .append("\">→</td>");
    airport("right", flight.arrivingAt(), flight.destination());
    html.append("</tr></table></td></tr></table>");
  }

  void row(String label, String value) {
    row(label, value, null);
  }

  /**
   * 이름과 값 한 줄.
   *
   * @param detail 값 아래에 작게 적는 설명(예: 예약번호)
   */
  void row(String label, String value, @Nullable String detail) {
    boolean first = last != Block.ROW;
    start(Block.ROW);
    plain.append(label).append(": ").append(value);
    if (detail != null) {
      plain.append(", ").append(detail);
    }
    plain.append('\n');
    String cell = first ? "" : "border-top:1px solid " + LINE + ";";
    html.append(TABLE)
        .append(" style=\"table-layout:fixed;margin:")
        .append(first ? "16px" : "0")
        .append(" 0 0\"><tr><td width=\"92\" valign=\"top\" style=\"")
        .append(cell)
        .append("padding:11px 12px 11px 0;")
        .append(type(14, 22, MUTED))
        .append("\">")
        .append(escape(label))
        .append("</td><td valign=\"top\" style=\"")
        .append(cell)
        .append("padding:11px 0;word-break:keep-all;word-wrap:break-word;")
        .append(type(15, 22, INK))
        .append("\">")
        .append(escape(value));
    if (detail != null) {
      html.append("<br><span style=\"")
          .append(type(13, 20, MUTED))
          .append("\">")
          .append(escape(detail))
          .append("</span>");
    }
    html.append("</td></tr></table>");
  }

  /** 가장 중요한 금액. */
  void total(String label, String amount) {
    start(Block.CARD);
    plain.append(label).append(": ").append(amount).append('\n');
    html.append(TABLE)
        .append(" style=\"margin:16px 0 0;background:#eef6fd;border-radius:16px\"><tr>")
        .append("<td style=\"padding:16px 0 16px 18px;")
        .append(type(14, 22, BODY))
        .append("\">")
        .append(escape(label))
        .append("</td><td align=\"right\" style=\"padding:16px 18px 16px 12px;font-weight:700;")
        .append(type(22, 28, INK))
        .append("\">")
        .append(escape(amount))
        .append("</td></tr></table>");
  }

  void note(String text) {
    start(Block.TEXT);
    plain.append(text).append('\n');
    html.append(paragraph(text, "margin:12px 0 0;" + type(14, 22, MUTED)));
  }

  /** 놓치면 안 되는 안내. */
  void warning(String text) {
    start(Block.TEXT);
    plain.append(text).append('\n');
    html.append(paragraph(text, warningStyle()));
  }

  /** 이 메일에서 할 일. 주소가 없으면 적지 않는다. */
  void button(String label, @Nullable String url) {
    button(label, url, INK, "#ffffff", INK);
  }

  /** 덜 중요한 버튼. 주소가 없으면 적지 않는다. */
  void subButton(String label, @Nullable String url) {
    button(label, url, "#ffffff", INK, "#a7aabf");
  }

  /**
   * @param testNotice 실제 결제 · 예약이 아니라고 적는가
   */
  MailText toText(boolean testNotice) {
    StringBuilder text = new StringBuilder(heading).append("\n\n").append(lead).append('\n');
    if (testNotice) {
      text.append(TripDocumentWriter.TEST_NOTICE).append('\n');
    }
    text.append(plain);
    return new MailText(
        "[Trupass] " + (testNotice ? "(테스트) " : "") + heading, text.toString(), page(testNotice));
  }

  private String page(boolean testNotice) {
    return """
    <!DOCTYPE html>
    <html lang="ko"><head><meta charset="UTF-8">
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <meta name="color-scheme" content="light"><title>%1$s</title></head>
    <body style="margin:0;padding:0;background:#f5f6fb">
    <div style="display:none;max-height:0;overflow:hidden">%2$s</div>
    %3$s style="background:#f5f6fb"><tr><td align="center" style="padding:24px 12px">
    <table role="presentation" width="600" cellpadding="0" cellspacing="0" border="0" \
    style="width:100%%;max-width:600px;background:#ffffff;border-radius:24px">
    <tr><td><img src="cid:%4$s" width="600" alt="Trupass" \
    style="display:block;width:100%%;height:auto;border:0;border-radius:24px 24px 0 0"></td></tr>
    <tr><td align="left" style="padding:28px 24px 32px">
    <span style="display:inline-block;padding:5px 12px;border-radius:999px;background:%5$s;font-weight:700;%6$s">%7$s</span>
    <h1 style="margin:14px 0 0;font-weight:700;word-break:keep-all;%8$s">%1$s</h1>
    %9$s%10$s%11$s
    </td></tr></table>
    <p style="margin:20px 0 0;%12$s">발신 전용 메일입니다. 답장은 받지 않습니다.</p>
    </td></tr></table>
    </body></html>
    """
        .formatted(
            escape(heading),
            escape(lead),
            TABLE,
            HEADER.contentId(),
            tone.background,
            type(13, 18, tone.ink),
            escape(badge),
            type(24, 34, INK),
            paragraph(lead, "margin:10px 0 0;" + type(15, 24, BODY)),
            testNotice ? paragraph(TripDocumentWriter.TEST_NOTICE, warningStyle()) : "",
            html,
            type(12, 18, MUTED));
  }

  private void airport(String align, LocalDateTime at, String code) {
    html.append("<td width=\"44%\" align=\"")
        .append(align)
        .append("\" valign=\"top\" style=\"word-break:keep-all;")
        .append(type(14, 22, INK))
        .append("\"><strong style=\"")
        .append(type(22, 30, INK))
        .append("\">")
        .append(TIME.format(at))
        .append("</strong><br>")
        .append(escape(TripDocumentWriter.airport(code)))
        .append("<br><span style=\"")
        .append(type(13, 20, MUTED))
        .append("\">")
        .append(DAY.format(at))
        .append("</span></td>");
  }

  private void button(
      String label, @Nullable String url, String background, String ink, String border) {
    if (url == null) {
      return;
    }
    start(Block.BUTTON);
    plain.append(label).append(": ").append(url).append('\n');
    html.append(TABLE)
        .append(" style=\"margin:20px 0 0\"><tr><td align=\"center\" style=\"border-radius:999px;")
        .append("background:")
        .append(background)
        .append("\"><a href=\"")
        .append(escape(url))
        .append("\" style=\"display:block;padding:14px 20px;border:1px solid ")
        .append(border)
        .append(";border-radius:999px;font-weight:700;text-decoration:none;")
        .append(type(16, 22, ink))
        .append("\">")
        .append(escape(label))
        .append("</a></td></tr></table>");
  }

  private static String paragraph(String text, String style) {
    return "<p style=\"word-break:keep-all;" + style + "\">" + escape(text) + "</p>";
  }

  /** 글에서는 항목 · 안내 · 버튼 사이를 한 줄 띄운다. */
  private void start(Block block) {
    if (last == null || group(block) != group(last)) {
      plain.append('\n');
    }
    last = block;
  }

  private static Block group(Block block) {
    return block == Block.CARD ? Block.ROW : block;
  }

  private static String warningStyle() {
    return "margin:16px 0 0;padding:11px 16px;border-radius:14px;background:#fff5e3;"
        + type(13, 20, "#824c01");
  }

  /** 메일 앱에 따라 표 안으로 글꼴이 이어지지 않아 글자마다 정한다. */
  private static String type(int size, int lineHeight, String color) {
    return "font-family:"
        + FONT
        + ";font-size:"
        + size
        + "px;line-height:"
        + lineHeight
        + "px;color:"
        + color;
  }

  private static String escape(String text) {
    return HtmlUtils.htmlEscape(text, "UTF-8");
  }

  private static byte[] image(String name) {
    try (InputStream in = MailSheet.class.getResourceAsStream("/mail/" + name)) {
      if (in == null) {
        throw new IllegalStateException("mail image is not on the classpath: " + name);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
