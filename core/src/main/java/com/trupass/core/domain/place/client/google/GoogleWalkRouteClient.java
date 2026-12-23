package com.trupass.core.domain.place.client.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.place.client.WalkRouteClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Google Routes API의 거리 행렬({@code POST /distanceMatrix/v2:computeRouteMatrix}, {@code travelMode =
 * WALK}). 요금은 도착지마다 붙는다(무료 월 10,000건). 도보에는 {@code routingPreference}를 넣으면 실패한다.
 *
 * <p>시간 · 거리는 저장하지 않는다(약관).
 */
public final class GoogleWalkRouteClient implements WalkRouteClient {
  static final String PATH = "/distanceMatrix/v2:computeRouteMatrix";

  /** {@code status}를 빼면 실패한 항목도 성공으로 보인다. */
  static final String FIELD_MASK =
      "originIndex,destinationIndex,status,condition,distanceMeters,duration";

  private static final Pattern DURATION = Pattern.compile("^\\d{1,9}(\\.\\d{1,9})?s$");

  private final GoogleMapsCall call;
  private final String apiKey;

  public GoogleWalkRouteClient(
      RestClient restClient,
      String apiKey,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      Clock clock) {
    this.call = new GoogleMapsCall(restClient, repository, policy, clock);
    this.apiKey = apiKey.strip();
  }

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public Map<Integer, PlaceClientResDTO.WalkRoute> walk(
      PlaceClientReqDTO.Point origin, List<PlaceClientReqDTO.Point> destinations) {
    if (destinations.isEmpty()) {
      return Map.of();
    }
    if (destinations.size() > MAX_DESTINATIONS) {
      throw new IllegalArgumentException("too many destinations: " + destinations.size());
    }
    Map<String, Object> body =
        Map.of(
            "origins", List.of(waypoint(origin)),
            "destinations", destinations.stream().map(GoogleWalkRouteClient::waypoint).toList(),
            "travelMode", "WALK");
    Element[] elements =
        call.run(
                Element[].class,
                restClient ->
                    restClient
                        .post()
                        .uri(PATH)
                        .header("X-Goog-Api-Key", apiKey)
                        .header("X-Goog-FieldMask", FIELD_MASK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(byte[].class))
            .orElse(new Element[0]);
    Map<Integer, PlaceClientResDTO.WalkRoute> routes = new LinkedHashMap<>();
    for (Element element : elements) {
      if (element == null || !element.usable()) {
        continue;
      }
      int index = element.destinationIndex() == null ? 0 : element.destinationIndex();
      if (index >= 0 && index < destinations.size()) {
        routes.put(
            index,
            new PlaceClientResDTO.WalkRoute(
                seconds(element.duration()),
                element.distanceMeters() == null ? 0 : element.distanceMeters()));
      }
    }
    return routes;
  }

  private static Map<String, Object> waypoint(PlaceClientReqDTO.Point point) {
    return Map.of(
        "waypoint",
        Map.of(
            "location",
            Map.of(
                "latLng", Map.of("latitude", point.latitude(), "longitude", point.longitude()))));
  }

  private static int seconds(String duration) {
    return new BigDecimal(duration.substring(0, duration.length() - 1))
        .setScale(0, RoundingMode.CEILING)
        .intValue();
  }

  /** 값이 0인 칸은 응답에서 빠질 수 있어 없으면 0으로 본다. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Element(
      Integer destinationIndex,
      Status status,
      String condition,
      Integer distanceMeters,
      String duration) {

    boolean usable() {
      return (status == null || status.code() == null || status.code() == 0)
          && "ROUTE_EXISTS".equals(condition)
          && duration != null
          && DURATION.matcher(duration).matches()
          && (distanceMeters == null || distanceMeters >= 0);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Status(Integer code) {}
}
