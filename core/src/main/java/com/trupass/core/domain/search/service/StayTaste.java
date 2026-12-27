package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이번 요청 문장과 회원 관심사에서 뽑은 숙소 취향. AI에게 넘길 취향 숙소를 고르는 데만 쓰고, 결과 화면 순위에는 쓰지 않는다.
 *
 * <p>공급사 데이터로 확인할 수 있는 조식 · 환불 · 성급과, 숙소 이름으로 추정하는 유형(온천, 리조트 등)만 본다. "역 근처"처럼 확인할 수 없는 조건은 넘어간다.
 * 회원별 가중치는 없다. 문장으로 말한 조건이 관심사보다 먼저다.
 */
final class StayTaste {
  static final StayTaste NONE = new StayTaste(List.of(), List.of());

  /** 이 말이 붙은 조건은 바라는 것이 아니다. 예: "호스텔 말고", "조식 없어도 됨". */
  private static final Pattern NEGATION = Pattern.compile("말고|빼고|제외|대신|없|싫|아닌|아니|않|불가(?!능)|안되|안돼");

  /** "4성급 이상", "3~4성". 물결표 범위면 낮은 쪽을 하한으로 본다. */
  private static final Pattern STARS =
      Pattern.compile("(?:([1-5])성?급?[~\\-])?([1-5])성(?!급?(?:이하|미만))");

  private static final Pattern BREAKFAST = Pattern.compile("조식|아침식사|아침밥|breakfast");
  private static final Pattern REFUND = Pattern.compile("환불|취소");
  private static final Pattern LUXURY = Pattern.compile("고급|럭셔리|특급");
  private static final int LUXURY_STARS = 4;

  /** 요청에 나오는 말 → 숙소 이름에서 찾을 말. */
  private static final Map<Pattern, Pattern> TYPES = new LinkedHashMap<>();

  static {
    TYPES.put(Pattern.compile("료칸|여관|ryokan"), name("료칸|여관", "ryokan"));
    TYPES.put(Pattern.compile("온천|onsen"), name("온천|료칸", "onsen|hot springs?|ryokan"));
    TYPES.put(Pattern.compile("스파(?!르타)"), name("스파", "spa"));
    TYPES.put(Pattern.compile("리조트|resort"), name("리조트", "resort"));
    TYPES.put(Pattern.compile("빌라|villa"), name("빌라", "villas?"));
    TYPES.put(Pattern.compile("호스텔|백패커|hostel"), name("호스텔|백패커", "hostel|backpackers?"));
    TYPES.put(
        Pattern.compile("게스트하우스|민박|guesthouse"),
        name("게스트\\s*하우스|민박|홈스테이", "guest\\s*house|homestay"));
    TYPES.put(Pattern.compile("캡슐|capsule"), name("캡슐", "capsule"));
    TYPES.put(
        Pattern.compile("레지던스|아파트|residence|apartment"),
        name("레지던스|아파트", "residences?|apartments?|aparthotel"));
  }

  /** "휴양 · 온천" 관심사에 맞는 숙소. 다른 관심사는 숙소 데이터로 가릴 수 없어 AI에게 문구로만 넘긴다. */
  private static final Pattern RELAXATION_NAME =
      name("온천|료칸|스파|리조트", "onsen|hot springs?|ryokan|spa|resort");

  private final List<Predicate<StayOffer>> stated;
  private final List<Predicate<StayOffer>> fromInterests;

  private StayTaste(List<Predicate<StayOffer>> stated, List<Predicate<StayOffer>> fromInterests) {
    this.stated = List.copyOf(stated);
    this.fromInterests = List.copyOf(fromInterests);
  }

  /**
   * @param interests 회원 관심사. 회원 정보 입력 전이면 빈 목록이나 {@code null}.
   */
  static StayTaste of(SearchCriteria criteria, List<TravelInterest> interests) {
    Set<Pattern> types = new LinkedHashSet<>();
    boolean breakfast = false;
    boolean refundable = false;
    int minStars = 0;
    for (String clause : wantedClauses(criteria.accommodationPreferences())) {
      breakfast |= BREAKFAST.matcher(clause).find();
      refundable |= REFUND.matcher(clause).find();
      minStars = Math.max(minStars, minStars(clause));
      types.addAll(typesIn(clause));
    }
    // 여행 목적에서는 유형만 본다. "취소"나 "조식" 같은 말은 숙소 조건이 아닐 수 있다.
    List<String> purposes = new ArrayList<>();
    purposes.add(criteria.purpose());
    purposes.add(criteria.coreTravelGoal());
    purposes.add(criteria.desiredSatisfaction());
    wantedClauses(purposes).forEach(clause -> types.addAll(typesIn(clause)));

    List<Predicate<StayOffer>> stated = new ArrayList<>();
    types.forEach(type -> stated.add(offer -> nameMatches(offer, type)));
    if (breakfast) {
      stated.add(
          offer -> SearchResponseMapper.breakfastIncluded(offer.boardType(), offer.boardName()));
    }
    if (refundable) {
      stated.add(offer -> Boolean.TRUE.equals(offer.refundable()));
    }
    if (minStars > 0) {
      int min = minStars;
      stated.add(offer -> offer.stars() != null && offer.stars() >= min);
    }
    List<Predicate<StayOffer>> fromInterests =
        interests != null && interests.contains(TravelInterest.RELAXATION)
            ? List.of(offer -> nameMatches(offer, RELAXATION_NAME))
            : List.of();
    return new StayTaste(stated, fromInterests);
  }

  /**
   * 취향에 맞는 숙소를 최대 {@code limit}곳 고른다. 맞는 조건이 없으면 넣지 않는다.
   *
   * <p>말한 조건을 많이 채우는 곳 → 관심사에 맞는 곳 순이고, 같으면 {@code choices}의 순서를 지킨다. 가장 잘 맞는 곳을 먼저 넣고, 조건마다 맞는 곳이
   * 하나씩은 들어가게 한 뒤 남은 자리를 채운다. 한 조건에 맞는 숙소가 많아도 다른 조건이 밀려나지 않는다.
   */
  <T> List<T> pick(List<T> choices, Function<T, StayOffer> offerOf, int limit) {
    List<T> ordered =
        choices.stream()
            .filter(
                c -> count(stated, offerOf.apply(c)) + count(fromInterests, offerOf.apply(c)) > 0)
            .sorted(
                Comparator.comparingLong((T c) -> count(stated, offerOf.apply(c)))
                    .thenComparingLong(c -> count(fromInterests, offerOf.apply(c)))
                    .reversed())
            .toList();
    Set<T> picked = new LinkedHashSet<>();
    ordered.stream().limit(1).forEach(picked::add);
    for (List<Predicate<StayOffer>> wishes : List.of(stated, fromInterests)) {
      for (Predicate<StayOffer> wish : wishes) {
        if (picked.stream().noneMatch(c -> wish.test(offerOf.apply(c)))) {
          ordered.stream()
              .filter(c -> wish.test(offerOf.apply(c)))
              .findFirst()
              .ifPresent(picked::add);
        }
      }
    }
    picked.addAll(ordered);
    return picked.stream().limit(limit).toList();
  }

  private static long count(List<Predicate<StayOffer>> wishes, StayOffer offer) {
    return wishes.stream().filter(wish -> wish.test(offer)).count();
  }

  /**
   * 조건 문구를 빈칸 없이 소문자로 만들고, 바라지 않는다는 말이 붙은 부분을 뺀다. "호스텔 말고 료칸"이면 "료칸"만 남는다. "수수료 없이 취소"는 무료 취소로 본다.
   */
  private static List<String> wantedClauses(List<String> phrases) {
    List<String> clauses = new ArrayList<>();
    phrases.stream()
        .filter(Objects::nonNull)
        .flatMap(phrase -> Pattern.compile("[,.·/\\n]").splitAsStream(phrase))
        .map(phrase -> phrase.replaceAll("\\s+", "").toLowerCase().replaceAll("수수료없[이는]?", "무료"))
        .forEach(phrase -> {
          Matcher negation = NEGATION.matcher(phrase);
          int start = 0;
          while (negation.find()) {
            start = negation.end();
          }
          clauses.add(phrase.substring(start));
        });
    return clauses;
  }

  private static int minStars(String clause) {
    Matcher matcher = STARS.matcher(clause);
    if (matcher.find()) {
      return Integer.parseInt(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
    }
    return LUXURY.matcher(clause).find() ? LUXURY_STARS : 0;
  }

  private static List<Pattern> typesIn(String clause) {
    return TYPES.entrySet().stream()
        .filter(type -> type.getKey().matcher(clause).find())
        .map(Map.Entry::getValue)
        .toList();
  }

  private static boolean nameMatches(StayOffer offer, Pattern type) {
    return offer.name() != null && type.matcher(offer.name()).find();
  }

  /** 영어는 낱말 단위로 찾는다. "spa"가 "Space"에 걸리지 않게 한다. */
  private static Pattern name(String korean, String english) {
    return Pattern.compile(
        korean + "|(?<![a-z])(?:" + english + ")(?![a-z])", Pattern.CASE_INSENSITIVE);
  }
}
