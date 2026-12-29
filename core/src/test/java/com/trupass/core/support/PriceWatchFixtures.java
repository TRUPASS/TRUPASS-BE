package com.trupass.core.support;

import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchFlightStayRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.global.common.Money;
import java.time.LocalDate;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** 조건부 자동 결제 테스트의 검색. 외부 검색을 돌리지 않고 끝난 결과를 바로 저장한다. 여행은 도쿄 2박(2026-12-18 ~ 20), 2명이다. */
@TestComponent
public class PriceWatchFixtures {
  public static final LocalDate DEPARTURE = LocalDate.of(2026, 12, 18);
  public static final LocalDate RETURN = LocalDate.of(2026, 12, 20);

  private final JdbcTemplate jdbc;
  private final SearchFlightOfferRepository flights;
  private final SearchStayOfferRepository stays;
  private final SearchFlightStayRepository links;
  private final SearchCombinationRepository combinations;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transaction;

  public PriceWatchFixtures(
      JdbcTemplate jdbc,
      SearchFlightOfferRepository flights,
      SearchStayOfferRepository stays,
      SearchFlightStayRepository links,
      SearchCombinationRepository combinations,
      ApplicationEventPublisher events,
      TransactionTemplate transaction) {
    this.jdbc = jdbc;
    this.flights = flights;
    this.stays = stays;
    this.links = links;
    this.combinations = combinations;
    this.events = events;
    this.transaction = transaction;
  }

  /** 사용자가 직접 해 둔 끝난 검색. */
  public long source(long userId, long flightKrw, long stayKrw) {
    return transaction.execute(tx -> {
      long searchId =
          jdbc.queryForObject(
              "INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)"
                  + " VALUES (?, 1, now(), now()) RETURNING id",
              Long.class,
              userId);
      jdbc.update(
          """
          INSERT INTO search_versions (search_id, user_id, version_no, status, progress_step,
              flight_sentence, stay_sentence, experience_sentence, started_at, fixed_criteria)
          VALUES (?, ?, 1, 'IN_PROGRESS', 'SUMMARY', '도쿄 2박', '', '', now(),
              '{"origin":"SEL","destination":"TYO","departure_date":"2026-12-18","return_date":"2026-12-20","travelers":2}')
          """,
          searchId,
          userId);
      save(searchId, flightKrw, stayKrw, 0);
      return searchId;
    });
  }

  /** 다시 하던 검색이 끝났다. 결과를 적는 트랜잭션에서 끝났다고 알린다. */
  public void finish(long searchId, long flightKrw, long stayKrw) {
    finish(searchId, flightKrw, stayKrw, 0);
  }

  /** 요청한 날보다 {@code dayShift}일 뒤의 항공편만 찾았다. */
  public void finish(long searchId, long flightKrw, long stayKrw, int dayShift) {
    transaction.executeWithoutResult(tx -> {
      save(searchId, flightKrw, stayKrw, dayShift);
      events.publishEvent(new SearchFinishedEvent(searchId, 1, SearchStatus.COMPLETED));
    });
  }

  private void save(long searchId, long flightKrw, long stayKrw, int dayShift) {
    long versionId =
        jdbc.queryForObject(
            """
            UPDATE search_versions SET status = 'COMPLETED', completed_at = now(),
                origin_city_code = 'SEL', destination_city_code = 'TYO', destination_text = '도쿄',
                departure_date = DATE '2026-12-18', return_date = DATE '2026-12-20', nights = 2,
                adult_count = 2
            WHERE search_id = ? AND version_no = 1 RETURNING id
            """,
            Long.class,
            searchId);
    LocalDate departure = DEPARTURE.plusDays(dayShift);
    SearchFlightOffer flight =
        new SearchFlightOffer(
            versionId,
            "F1",
            "DUFFEL_TEST",
            "off_" + searchId,
            "KE",
            "대한항공",
            "ECONOMY",
            2,
            flightKrw,
            Money.KRW,
            flightKrw,
            new SearchFlightOffer.Leg(
                "ICN", "NRT", departure.atTime(9, 10), departure.atTime(11, 35), 145, 0, "KE 703"),
            new SearchFlightOffer.Leg(
                "NRT", "ICN", RETURN.atTime(18, 20), RETURN.atTime(20, 55), 155, 0, "KE 704"),
            null,
            ClockOverride.T0);
    flight.rank(1, null, null);
    flights.saveAndFlush(flight);
    SearchStayOffer stay =
        stays.saveAndFlush(
            new SearchStayOffer(
                versionId,
                "S1",
                "LITEAPI_SANDBOX",
                "hotel",
                "rate_" + searchId,
                "신주쿠 호텔",
                4,
                null,
                null,
                null,
                null,
                null,
                "스탠더드 트윈",
                null,
                null,
                true,
                2,
                stayKrw,
                Money.KRW,
                stayKrw,
                ClockOverride.T0));
    links.saveAndFlush(new SearchFlightStay(versionId, flight.getId(), stay.getId(), 1, null));
    combinations.saveAndFlush(
        new SearchCombination(versionId, flight, stay, Money.krw(0), ClockOverride.T0));
  }
}
