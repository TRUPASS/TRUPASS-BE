package com.trupass.core.domain.trip.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class TripCalendarTest {
  private static final Instant MADE_AT = Instant.parse("2026-12-01T00:00:00Z");

  @Test
  void 항공은_공항_시간대로_바꿔_적고_숙소는_체크아웃_날까지_종일_일정이다() {
    String file =
        TripCalendar.of(
            trip(
                "방콕 호텔",
                "1 Sukhumvit Rd",
                leg("KE 651", "ICN", "BKK", "2026-12-18T18:05", "2026-12-18T22:05", 360),
                leg("KE 652", "BKK", "ICN", "2026-12-21T23:30", "2026-12-22T06:55", 325)),
            false,
            MADE_AT,
            "https://fe.example/trips/417");

    assertThat(file)
        .startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n")
        .endsWith("END:VCALENDAR\r\n")
        .contains(
            "UID:trip-417-outbound@trupass\r\nDTSTAMP:20261201T000000Z\r\n"
                + "DTSTART:20261218T090500Z\r\nDTEND:20261218T150500Z\r\n")
        .contains("DTSTART:20261221T163000Z\r\nDTEND:20261221T215500Z\r\n")
        .contains("UID:trip-417-inbound@trupass\r\n", "UID:trip-417-stay@trupass\r\n")
        .contains("DTSTART;VALUE=DATE:20261218\r\nDTEND;VALUE=DATE:20261222\r\n")
        .doesNotContain("METHOD", "테스트", "목업카드", "1234");
    assertThat(unfold(file))
        .contains("SUMMARY:대한항공 KE 651 인천 → 수완나품\r\n", "LOCATION:인천 공항 (ICN)\r\n")
        .contains("SUMMARY:숙소: 방콕 호텔\r\n", "LOCATION:1 Sukhumvit Rd\r\n")
        .contains("\\nhttps://fe.example/trips/417\r\n");
  }

  @Test
  void 편도면_오는_편이_없고_주소와_링크가_없으면_적지_않는다() {
    String file =
        TripCalendar.of(
            trip(
                "호텔",
                null,
                leg(null, "ICN", "NRT", "2026-12-18T09:10", "2026-12-18T11:35", 145),
                null),
            false,
            MADE_AT,
            null);

    assertThat(file).containsOnlyOnce("LOCATION:").doesNotContain("inbound", "http");
    assertThat(unfold(file)).contains("SUMMARY:대한항공 인천 → 나리타\r\n");
  }

  @Test
  void 테스트_예약이면_제목과_설명에_적는다() {
    String file =
        TripCalendar.of(
            trip(
                "호텔",
                null,
                leg("KE 703", "ICN", "NRT", "2026-12-18T09:10", "2026-12-18T11:35", 145),
                null),
            true,
            MADE_AT,
            null);

    assertThat(unfold(file))
        .contains("SUMMARY:(테스트) 대한항공 KE 703 인천 → 나리타\r\n", "SUMMARY:(테스트) 숙소: 호텔\r\n")
        .contains("\\n테스트 예약입니다. 실제 항공권 · 숙소가 아니므로 탑승 · 투숙에 쓸 수 없습니다.\\n");
  }

  @Test
  void 도착_공항의_시간대를_모르면_끝을_걸리는_시간으로_세고_출발_공항도_모르면_현지_시각_그대로_적는다() {
    String file =
        TripCalendar.of(
            trip(
                "호텔",
                null,
                leg("KE 1", "ICN", "HNL", "2026-12-18T21:00", "2026-12-18T10:30", 510),
                leg("KE 2", "HNL", "ICN", "2026-12-21T12:00", "2026-12-22T17:30", null)),
            false,
            MADE_AT,
            null);

    assertThat(file)
        .contains("DTSTART:20261218T120000Z\r\nDTEND:20261218T203000Z\r\n")
        .contains("DTSTART:20261221T120000\r\nSUMMARY:");
  }

  @Test
  void 이름에_든_구분_글자와_줄바꿈은_다른_항목이_되지_않고_긴_줄은_75바이트에서_접는다() {
    String name = "A;B,C\\D\r\nEND:VEVENT " + "긴 이름 ".repeat(20) + "🏨";
    String file =
        TripCalendar.of(
            trip(
                name,
                null,
                leg("KE 703", "ICN", "NRT", "2026-12-18T09:10", "2026-12-18T11:35", 145),
                null),
            false,
            MADE_AT,
            null);

    assertThat(unfold(file))
        .contains("SUMMARY:숙소: A\\;B\\,C\\\\D\\nEND:VEVENT " + "긴 이름 ".repeat(20) + "🏨\r\n");
    assertThat(file.split("\r\n"))
        .allMatch(line -> line.getBytes(StandardCharsets.UTF_8).length <= 75)
        .filteredOn("END:VEVENT"::equals)
        .hasSize(2);
  }

  private static String unfold(String file) {
    return file.replace("\r\n ", "");
  }

  private static CheckoutTrip.Leg leg(
      @Nullable String flightNo,
      String from,
      String to,
      String departing,
      String arriving,
      @Nullable Integer minutes) {
    return new CheckoutTrip.Leg(
        flightNo,
        from,
        to,
        LocalDateTime.parse(departing),
        LocalDateTime.parse(arriving),
        minutes,
        0);
  }

  private static CheckoutTrip trip(
      String hotel,
      @Nullable String address,
      CheckoutTrip.Leg outbound,
      CheckoutTrip.@Nullable Leg inbound) {
    return new CheckoutTrip(
        417L,
        1L,
        2L,
        "BKK",
        "방콕",
        false,
        3,
        2,
        "대한항공",
        "ECONOMY",
        outbound,
        inbound,
        new CheckoutTrip.Stay(
            hotel,
            null,
            address,
            null,
            null,
            true,
            LocalDate.parse("2026-12-18"),
            LocalDate.parse("2026-12-21")),
        "목업카드",
        "1234");
  }
}
