package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.search.service.AirportNames;
import com.trupass.core.domain.search.service.AirportZones;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;

/**
 * 여행 일정 캘린더 파일(iCalendar, RFC 5545). 가는 편 · 오는 편은 시각이 있는 일정, 숙소는 체크인 날부터 체크아웃 날까지 종일 일정이다.
 *
 * <p>캘린더는 다른 사람과 함께 보는 일이 많아 예약번호 · 여행자 이름 · 금액은 적지 않는다. UID는 여행마다 같다.
 */
final class TripCalendar {
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
  private static final int LINE_BYTES = 75;

  private final StringBuilder out = new StringBuilder();
  private final CheckoutTrip trip;
  private final boolean testNotice;
  private final Instant madeAt;
  private final @Nullable String link;

  private TripCalendar(
      CheckoutTrip trip, boolean testNotice, Instant madeAt, @Nullable String link) {
    this.trip = trip;
    this.testNotice = testNotice;
    this.madeAt = madeAt;
    this.link = link;
  }

  /**
   * @param testNotice 실제 예약이 아니라고 적는다. 캘린더는 Trupass를 쓰지 않는 사람도 함께 본다
   * @param madeAt 파일을 만든 시각
   * @param link 내 여행 상세 주소. 없으면 적지 않는다
   */
  static String of(CheckoutTrip trip, boolean testNotice, Instant madeAt, @Nullable String link) {
    return new TripCalendar(trip, testNotice, madeAt, link).write();
  }

  private String write() {
    line("BEGIN:VCALENDAR");
    line("VERSION:2.0");
    line("PRODID:-//Trupass//Trip//KO");
    line("CALSCALE:GREGORIAN");
    // METHOD는 적지 않는다. 일정을 보내거나 답을 받는 파일이 아니라 지금 일정을 옮겨 적은 것이다.
    flight("outbound", trip.getOutbound());
    if (trip.getInbound() != null) {
      flight("inbound", trip.getInbound());
    }
    stay(trip.getStay());
    line("END:VCALENDAR");
    return out.toString();
  }

  private void flight(String kind, CheckoutTrip.Leg leg) {
    begin(kind);
    ZoneId from = AirportZones.of(leg.origin());
    ZoneId to = AirportZones.of(leg.destination());
    if (from != null && to != null) {
      line("DTSTART:" + utc(leg.departingAt(), from));
      line("DTEND:" + utc(leg.arrivingAt(), to));
    } else {
      // 도착 공항의 시간대를 모르면 도착 시각을 출발 시각과 견줄 수 없어, 끝을 걸리는 시간으로 센다.
      line("DTSTART:" + departure(leg.departingAt(), from));
      if (leg.durationMinutes() != null) {
        line("DTEND:" + departure(leg.departingAt().plusMinutes(leg.durationMinutes()), from));
      }
    }
    String flightNo = leg.flightNo() == null ? "" : " " + leg.flightNo();
    summary(
        trip.getAirlineName()
            + flightNo
            + " "
            + airport(leg.origin())
            + " → "
            + airport(leg.destination()));
    text("LOCATION", airport(leg.origin()) + " 공항 (" + leg.origin() + ")");
    end();
  }

  private void stay(CheckoutTrip.Stay stay) {
    begin("stay");
    line("DTSTART;VALUE=DATE:" + DATE.format(stay.checkIn()));
    // 종일 일정의 끝은 그 날을 넣지 않는다. 체크아웃 날까지 보이게 하루를 더한다.
    LocalDate dayAfterCheckOut = stay.checkOut().plusDays(1);
    line("DTEND;VALUE=DATE:" + DATE.format(dayAfterCheckOut));
    line("TRANSP:TRANSPARENT");
    summary("숙소: " + stay.hotelName());
    if (stay.address() != null) {
      text("LOCATION", stay.address());
    }
    end();
  }

  private void begin(String kind) {
    line("BEGIN:VEVENT");
    line("UID:trip-" + trip.getCheckoutId() + "-" + kind + "@trupass");
    line("DTSTAMP:" + TIME.format(madeAt.atOffset(ZoneOffset.UTC)) + "Z");
  }

  private void summary(String title) {
    text("SUMMARY", testNotice ? "(테스트) " + title : title);
  }

  private void end() {
    text(
        "DESCRIPTION",
        trip.title()
            + (testNotice ? "\n테스트 예약입니다. 실제 항공권 · 숙소가 아니므로 탑승 · 투숙에 쓸 수 없습니다." : "")
            + "\n예약번호와 확정서는 Trupass 내 여행에서 볼 수 있습니다."
            + (link == null ? "" : "\n" + link));
    line("END:VEVENT");
  }

  private static String airport(String code) {
    String name = AirportNames.nameOf(code);
    return name == null ? code : name;
  }

  /** 출발 공항의 시각. 그 공항의 시간대를 모르면 현지 시각 그대로 적는다. */
  private static String departure(LocalDateTime at, @Nullable ZoneId from) {
    return from == null ? TIME.format(at) : utc(at, from);
  }

  private static String utc(LocalDateTime at, ZoneId zone) {
    return TIME.format(at.atZone(zone).withZoneSameInstant(ZoneOffset.UTC)) + "Z";
  }

  /** 글자 값. 구분 글자와 줄바꿈을 바꿔 적어, 숙소 이름이 다른 항목으로 읽히지 않게 한다. */
  private void text(String name, String value) {
    StringBuilder escaped = new StringBuilder(name).append(':');
    value
        .codePoints()
        .forEach(c -> {
          switch (c) {
            case '\\', ';', ',' -> escaped.append('\\').appendCodePoint(c);
            case '\n' -> escaped.append("\\n");
            default -> {
              if (!Character.isISOControl(c)) {
                escaped.appendCodePoint(c);
              }
            }
          }
        });
    line(escaped.toString());
  }

  /** 한 줄은 75바이트까지다. 넘으면 다음 줄을 빈칸으로 시작해 이어 적는다. 글자 가운데에서 끊지 않는다. */
  private void line(String content) {
    int bytes = 0;
    for (int i = 0; i < content.length(); ) {
      int c = content.codePointAt(i);
      String letter = Character.toString(c);
      int size = letter.getBytes(StandardCharsets.UTF_8).length;
      if (bytes + size > LINE_BYTES) {
        out.append("\r\n ");
        bytes = 1;
      }
      out.append(letter);
      bytes += size;
      i += Character.charCount(c);
    }
    out.append("\r\n");
  }
}
