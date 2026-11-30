package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 후보 점수 매기기와 중복 정리. 점수는 항목별로 나눠 응답에 함께 내보내 어떤 신호가 순위를 정했는지 볼 수 있게 한다.
 *
 * <ul>
 *   <li>기본: Overture 신뢰도 + 출처 수(최대 2개까지 0.15씩) + 웹사이트 유무(0.1)
 *   <li>분류: {@link PlaceCategoryWeights}
 *   <li>거리: 가까울수록 최대 {@value #PROXIMITY}
 *   <li>웹 근거: 이름이 나온 글 1건마다 {@value #EVIDENCE_PER_DOCUMENT}(최대 {@value #MAX_EVIDENCE_DOCUMENTS}건)
 *   <li>요청 낱말: 요청한 분류와 맞으면 {@value #KEYWORD}
 * </ul>
 */
final class PlaceRanker {
  static final double PROXIMITY = 0.3;
  static final double EVIDENCE_PER_DOCUMENT = 0.5;
  static final int MAX_EVIDENCE_DOCUMENTS = 3;
  static final double KEYWORD = 0.5;

  /** 같은 이름이 이 거리 안에 또 있으면 같은 장소로 본다(출처마다 따로 들어온 중복). */
  static final double DUPLICATE_METERS = 300;

  /**
   * 명소는 이름이 달라도(일본어 "上野の森美術館"과 영어 "The Ueno Royal Museum") 같은 분류가 이 거리 안에 붙어 있으면 같은 장소로 본다. 미술관 안
   * 조각(地獄の門)처럼 큰 장소 안의 작은 항목도 이렇게 빠진다. 음식점·쇼핑은 한 건물·한 역에 서로 다른 가게·쇼핑몰이 붙어 있어서(エキュート上野와 アトレ上野) 이 규칙을
   * 쓰지 않는다.
   */
  static final double SAME_CATEGORY_METERS = 60;

  private PlaceRanker() {}

  /**
   * 점수 항목.
   *
   * @param total 합계(소수 셋째 자리까지).
   */
  record Score(
      double total,
      double base,
      double category,
      double proximity,
      double evidence,
      double keyword) {}

  /**
   * 점수를 매긴 후보.
   *
   * @param evidenceNos 이름이 나온 웹 근거 번호(1부터).
   * @param requestEvidence 요청 문장으로 찾은 근거에 이름이 나왔는지. 도시 공통 검색어(명소·음식 추천)에만 나온 곳은 인기 신호일 뿐 요청과 맞는다고
   *     보지 않는다.
   * @param matchedKeywords 맞은 요청 낱말.
   */
  record RankedPlace(
      PlaceCandidate place,
      List<Integer> evidenceNos,
      boolean requestEvidence,
      List<String> matchedKeywords,
      Score score) {}

  static RankedPlace rank(
      PlaceCandidate place,
      double radiusMeters,
      List<Integer> evidenceNos,
      boolean requestEvidence,
      List<String> matchedKeywords) {
    double base =
        place.confidence()
            + 0.15 * Math.min(Math.max(place.sourceCount() - 1, 0), 2)
            + (place.website() == null ? 0 : 0.1);
    double category = PlaceCategoryWeights.of(place.category());
    double proximity =
        radiusMeters <= 0 ? 0 : PROXIMITY * Math.max(0, 1 - place.distanceMeters() / radiusMeters);
    double evidence = EVIDENCE_PER_DOCUMENT * Math.min(evidenceNos.size(), MAX_EVIDENCE_DOCUMENTS);
    double keyword = matchedKeywords.isEmpty() ? 0 : KEYWORD;
    double total = base + category + proximity + evidence + keyword;
    return new RankedPlace(
        place,
        List.copyOf(evidenceNos),
        requestEvidence,
        List.copyOf(matchedKeywords),
        new Score(
            round(total),
            round(base),
            round(category),
            round(proximity),
            round(evidence),
            keyword));
  }

  /** 점수 높은 순으로 줄 세우고, 같은 이름이 가까이 또 있으면 점수 낮은 쪽을 뺀다. */
  static List<RankedPlace> sortAndDedupe(List<RankedPlace> places) {
    List<RankedPlace> sorted = new ArrayList<>(places);
    sorted.sort(
        Comparator.comparingDouble((RankedPlace r) -> r.score().total())
            .reversed()
            .thenComparingDouble(r -> r.place().distanceMeters()));
    List<RankedPlace> kept = new ArrayList<>();
    for (RankedPlace candidate : sorted) {
      String name = PlaceNameMatcher.normalize(candidate.place().name());
      boolean duplicate =
          kept.stream().anyMatch(k -> sameName(k, candidate, name) || nextDoor(k, candidate));
      if (!duplicate) {
        kept.add(candidate);
      }
    }
    return kept;
  }

  private static boolean sameName(RankedPlace kept, RankedPlace candidate, String name) {
    return PlaceNameMatcher.normalize(kept.place().name()).equals(name)
        && meters(kept.place(), candidate.place()) <= DUPLICATE_METERS;
  }

  private static boolean nextDoor(RankedPlace kept, RankedPlace candidate) {
    PlaceCandidate a = kept.place();
    PlaceCandidate b = candidate.place();
    return a.group() == PlaceGroup.SIGHT
        && b.group() == PlaceGroup.SIGHT
        && a.category() != null
        && a.category().equals(b.category())
        && meters(a, b) <= SAME_CATEGORY_METERS;
  }

  /** 두 장소 사이 직선거리(미터, 하버사인). */
  static double meters(PlaceCandidate a, PlaceCandidate b) {
    double dLat = Math.toRadians(b.latitude() - a.latitude());
    double dLon = Math.toRadians(b.longitude() - a.longitude());
    double h =
        Math.pow(Math.sin(dLat / 2), 2)
            + Math.cos(Math.toRadians(a.latitude()))
                * Math.cos(Math.toRadians(b.latitude()))
                * Math.pow(Math.sin(dLon / 2), 2);
    return 2 * 6_371_000 * Math.asin(Math.sqrt(h));
  }

  private static double round(double value) {
    return Math.round(value * 1000) / 1000.0;
  }
}
