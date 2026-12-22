package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.PlaceRecommendationGroup;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.domain.place.entity.PlaceRecommendationSource;
import com.trupass.core.domain.place.repository.PlaceRecommendationGroupRepository;
import com.trupass.core.domain.place.repository.PlaceRecommendationItemRepository;
import com.trupass.core.domain.place.repository.PlaceRecommendationRepository;
import com.trupass.core.domain.place.repository.PlaceRecommendationReviewRepository;
import com.trupass.core.domain.place.repository.PlaceRecommendationSourceRepository;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 장소 추천 저장과 읽기. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다(규칙 6). 웹 검색 · AI · 후기 검색은 {@link
 * PlaceRecommendationService}가 트랜잭션 밖에서 끝낸 뒤 결과만 넘긴다.
 */
@Component
class PlaceRecommendationStore {
  /** 검색 버전 안에서 추천 번호가 겹칠 때 걸리는 유일 제약(V9). */
  static final String NUMBER_CONSTRAINT = "uk_place_recommendations_no";

  /** PostgreSQL unique_violation */
  private static final String UNIQUE_VIOLATION = "23505";

  private static final int MAX_TITLE_LENGTH = 500;
  private static final int MAX_SITE_LENGTH = 200;
  private static final int MAX_WEBSITE_LENGTH = 500;
  private static final int MAX_ADDRESS_LENGTH = 300;
  private static final int MAX_SUB_LENGTH = 200;
  private static final int MAX_AREA_LENGTH = 50;
  private static final int MAX_REQUEST_LENGTH = 500;
  private static final int MAX_EVIDENCE_NOS_LENGTH = 200;

  /** 저장한 추천 한 건과 딸린 행 전부. {@code reviews}는 항목 id → 후기. */
  record Loaded(
      PlaceRecommendation recommendation,
      List<PlaceRecommendationGroup> groups,
      List<PlaceRecommendationItem> items,
      List<PlaceRecommendationSource> sources,
      Map<Long, List<PlaceRecommendationReview>> reviews) {}

  private final PlaceRecommendationRepository recommendationRepository;
  private final PlaceRecommendationGroupRepository groupRepository;
  private final PlaceRecommendationItemRepository itemRepository;
  private final PlaceRecommendationSourceRepository sourceRepository;
  private final PlaceRecommendationReviewRepository reviewRepository;

  PlaceRecommendationStore(
      PlaceRecommendationRepository recommendationRepository,
      PlaceRecommendationGroupRepository groupRepository,
      PlaceRecommendationItemRepository itemRepository,
      PlaceRecommendationSourceRepository sourceRepository,
      PlaceRecommendationReviewRepository reviewRepository) {
    this.recommendationRepository = recommendationRepository;
    this.groupRepository = groupRepository;
    this.itemRepository = itemRepository;
    this.sourceRepository = sourceRepository;
    this.reviewRepository = reviewRepository;
  }

  /** 이 검색 버전에 앞서 보낸 수정 요청 전부(오래된 것부터). 새 수정 요청을 이어 붙일 때 쓴다. */
  @Transactional(readOnly = true)
  List<String> revisions(Long searchVersionId) {
    return recommendationRepository
        .findBySearchVersionIdOrderByRecommendationNoAsc(searchVersionId)
        .stream()
        .map(PlaceRecommendation::getRevisionRequest)
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * 새 추천을 저장한다. 번호는 이 버전의 마지막 번호 + 1이다. 동시에 두 번 저장하면 한쪽이 유일 제약({@value #NUMBER_CONSTRAINT})에
   * 걸린다(부르는 쪽이 {@link #isNumberCollision}으로 가려 한 번 더 시도한다).
   *
   * @param stay 적을 숙소. 좌표는 공급사가 준 것만 넣는다(Google Places로 찾은 좌표는 {@code null}로 넘긴다).
   * @param reviewsExpireAt 후기를 다시 찾을 시각.
   */
  @Transactional
  Loaded save(
      SelectedStay stay,
      String revisionRequest,
      PlaceSearchService.Result result,
      Instant now,
      Instant reviewsExpireAt) {
    int no = recommendationRepository.findMaxRecommendationNo(stay.searchVersionId()) + 1;
    PlaceRecommendation recommendation =
        recommendationRepository.save(
            new PlaceRecommendation(
                stay.searchVersionId(),
                no,
                stay.stayOfferId(),
                stay.hotelName(),
                clip(stay.address(), MAX_ADDRESS_LENGTH),
                stay.latitude(),
                stay.longitude(),
                result.cityCode(),
                clip(result.area(), MAX_AREA_LENGTH),
                clip(result.areaKo(), MAX_AREA_LENGTH),
                clip(blankToNull(stay.experienceSentence()), MAX_REQUEST_LENGTH),
                revisionRequest,
                result.revisions(),
                result.phrases(),
                result.selectedBy(),
                result.engine(),
                result.notices(),
                result.dataRelease(),
                result.promptTokens(),
                result.outputTokens(),
                now,
                now,
                result.reviewFailures(),
                reviewsExpireAt));
    Long id = recommendation.getId();

    List<PlaceRecommendationGroup> groups = new ArrayList<>();
    List<PlaceRecommendationItem> items = new ArrayList<>();
    List<List<PlaceResDTO.Review>> itemReviews = new ArrayList<>();
    int position = 0;
    for (PlaceSearchService.ResultGroup group : result.groups()) {
      groups.add(
          new PlaceRecommendationGroup(
              id,
              group.key(),
              ++position,
              group.title(),
              clip(group.sub(), MAX_SUB_LENGTH),
              group.radius()));
      for (PlaceSearchService.ResultPlace place : group.places()) {
        PlaceCandidate p = place.place();
        PlaceRecommendationItem item =
            new PlaceRecommendationItem(
                id,
                group.key(),
                place.no(),
                p.id(),
                p.sourceId(),
                p.name(),
                text(place.nameKo()),
                p.nameAlt(),
                clip(place.kind(), PlaceLlmSelector.MAX_KIND_LENGTH),
                clip(place.why(), PlaceLlmSelector.MAX_REASON_LENGTH),
                clip(place.fit(), PlaceLlmSelector.MAX_PHRASE_LENGTH),
                p.category(),
                p.latitude(),
                p.longitude(),
                (int) Math.round(p.distanceMeters()),
                clip(p.website(), MAX_WEBSITE_LENGTH),
                clip(p.address(), MAX_ADDRESS_LENGTH),
                evidenceNos(place.evidenceNos()));
        changePhoto(item, place.photo());
        items.add(item);
        itemReviews.add(place.reviews());
      }
    }
    groups = groupRepository.saveAll(groups);
    items = itemRepository.saveAll(items);

    List<PlaceRecommendationSource> sources = new ArrayList<>();
    for (PlaceResDTO.Evidence e : result.evidence()) {
      sources.add(
          new PlaceRecommendationSource(
              id,
              e.no(),
              text(e.url()),
              clip(e.title(), MAX_TITLE_LENGTH),
              clip(e.siteName(), MAX_SITE_LENGTH),
              e.usage()));
    }
    sources = sourceRepository.saveAll(sources);

    Map<Long, List<PlaceResDTO.Review>> reviewsByItem = new LinkedHashMap<>();
    for (int i = 0; i < items.size(); i++) {
      reviewsByItem.put(items.get(i).getId(), itemReviews.get(i));
    }
    return new Loaded(recommendation, groups, items, sources, insertReviews(reviewsByItem));
  }

  /**
   * 추천 번호가 겹쳐서 난 예외인지. Hibernate 제약 위반은 Spring에서 일반 {@code DataIntegrityViolationException}으로 오므로,
   * 원인을 따라가 제약 이름({@value #NUMBER_CONSTRAINT})으로 가린다. 다른 무결성 오류(값 길이, NOT NULL, 외래 키)는 false다.
   */
  static boolean isNumberCollision(Throwable error) {
    for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
      if (e instanceof ConstraintViolationException violation
          && mentionsNumberConstraint(violation.getConstraintName())) {
        return true;
      }
      if (e instanceof SQLException sql
          && UNIQUE_VIOLATION.equals(sql.getSQLState())
          && mentionsNumberConstraint(sql.getMessage())) {
        return true;
      }
    }
    return false;
  }

  private static boolean mentionsNumberConstraint(String text) {
    return text != null && text.toLowerCase(Locale.ROOT).contains(NUMBER_CONSTRAINT);
  }

  /**
   * 이 검색 버전의 가장 최근 추천. 추천 행 · 항목 · 후기를 한 스냅샷에서 읽는다(REPEATABLE READ). READ COMMITTED면 문장마다 스냅샷이 달라,
   * 그 사이에 다른 요청이 후기를 바꾸면 실패 안내({@code review_failures})와 후기가 어긋날 수 있다. 읽기 전용이라 PostgreSQL에서 직렬화 오류는
   * 나지 않는다.
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Optional<Loaded> latest(Long searchVersionId) {
    return recommendationRepository
        .findFirstBySearchVersionIdOrderByRecommendationNoDesc(searchVersionId)
        .map(this::load);
  }

  /** 가장 최근 추천이 그 숙소로 받은 것이면 장소 수, 아니면 0. */
  @Transactional(readOnly = true)
  int countForStay(Long searchVersionId, Long stayOfferId) {
    return recommendationRepository
        .findFirstBySearchVersionIdOrderByRecommendationNoDesc(searchVersionId)
        .filter(r -> stayOfferId.equals(r.getStayOfferId()))
        .map(r -> itemRepository.countByRecommendationId(r.getId()))
        .orElse(0);
  }

  private Loaded load(PlaceRecommendation recommendation) {
    Long id = recommendation.getId();
    List<PlaceRecommendationItem> items =
        itemRepository.findByRecommendationIdOrderByDisplayNoAsc(id);
    Map<Long, List<PlaceRecommendationReview>> reviews = new LinkedHashMap<>();
    items.forEach(item -> reviews.put(item.getId(), new ArrayList<>()));
    if (!items.isEmpty()) {
      reviewRepository
          .findByItemIdInOrderByItemIdAscPositionAsc(reviews.keySet())
          .forEach(review -> reviews.get(review.getItemId()).add(review));
    }
    return new Loaded(
        recommendation,
        groupRepository.findByRecommendationIdOrderByPositionAsc(id),
        items,
        sourceRepository.findByRecommendationIdOrderBySourceNoAsc(id),
        reviews);
  }

  /**
   * 후기를 다시 찾을 차례를 잡는다. 다시 찾을 시각({@code reviews_expire_at})이 지났으면 {@code claimUntil}로 미루고 true다. 동시에
   * 온 다른 요청은 false를 받아 저장된 후기를 그대로 쓴다. 다시 찾던 요청이 끝나지 못하면 {@code claimUntil} 뒤에 다른 요청이 이어받는다.
   */
  @Transactional
  boolean claimReviewRefresh(Long recommendationId, Instant now, Instant claimUntil) {
    return recommendationRepository.claimReviewRefresh(recommendationId, now, claimUntil) == 1;
  }

  /**
   * 저장한 후기를 지우고 새로 찾은 후기로 바꾼다. 추천 행을 잠그고 바꿔서, 같은 추천의 후기를 동시에 바꾸는 일이 생겨도 유일 제약에 걸리지 않는다.
   *
   * @param photosByItem 항목 id → 새로 찾은 대표 사진. 빈 값이면(못 찾았거나 검색 실패) 사진을 지운다. 오래된 사진을 남기지 않는다.
   * @param failures 후기 검색에 실패한 장소 수.
   * @param expireAt 다시 찾을 시각.
   */
  @Transactional
  Map<Long, List<PlaceRecommendationReview>> replaceReviews(
      Long recommendationId,
      Map<Long, List<PlaceResDTO.Review>> reviewsByItem,
      Map<Long, Optional<PlaceClientResDTO.PlaceImage>> photosByItem,
      int failures,
      Instant fetchedAt,
      Instant expireAt) {
    recommendationRepository.findForUpdate(recommendationId).orElseThrow();
    if (!reviewsByItem.isEmpty()) {
      reviewRepository.deleteByItemIds(reviewsByItem.keySet());
    }
    Map<Long, List<PlaceRecommendationReview>> reviews = insertReviews(reviewsByItem);
    // 지우기 뒤라 항목도 다시 읽어 바꾼다(변경 감지로 저장된다).
    if (!photosByItem.isEmpty()) {
      itemRepository
          .findAllById(photosByItem.keySet())
          .forEach(item -> changePhoto(item, photosByItem.get(item.getId()).orElse(null)));
    }
    // 지우기가 영속성 컨텍스트를 비우므로(clearAutomatically) 추천 행은 다시 읽어 바꾼다.
    recommendationRepository
        .findById(recommendationId)
        .orElseThrow()
        .reviewsFetched(fetchedAt, failures, expireAt);
    return reviews;
  }

  private Map<Long, List<PlaceRecommendationReview>> insertReviews(
      Map<Long, List<PlaceResDTO.Review>> reviewsByItem) {
    List<PlaceRecommendationReview> rows = new ArrayList<>();
    reviewsByItem.forEach((itemId, list) -> {
      int position = 0;
      for (PlaceResDTO.Review review : list) {
        if (review.url() == null || review.url().isBlank()) {
          continue;
        }
        rows.add(
            new PlaceRecommendationReview(
                itemId,
                ++position,
                text(review.url()),
                clip(review.title(), MAX_TITLE_LENGTH),
                clip(review.siteName(), MAX_SITE_LENGTH),
                text(review.thumbnailUrl()),
                review.thumbnailSource(),
                review.postedAt()));
      }
    });
    Map<Long, List<PlaceRecommendationReview>> saved = new LinkedHashMap<>();
    reviewsByItem.keySet().forEach(itemId -> saved.put(itemId, new ArrayList<>()));
    reviewRepository.saveAll(rows).forEach(row -> saved.get(row.getItemId()).add(row));
    return saved;
  }

  /** 항목의 대표 사진을 바꾼다. {@code photo}가 {@code null}이면 지운다. */
  static void changePhoto(PlaceRecommendationItem item, PlaceClientResDTO.PlaceImage photo) {
    if (photo == null) {
      item.changePhoto(null, null, null);
      return;
    }
    item.changePhoto(text(photo.imageUrl()), text(photo.thumbnailUrl()), text(photo.pageUrl()));
  }

  /** 쉼표로 이어 {@value #MAX_EVIDENCE_NOS_LENGTH}자에 담는다(근거는 많아야 40건). */
  private static List<Integer> evidenceNos(List<Integer> numbers) {
    List<Integer> kept = new ArrayList<>();
    int length = 0;
    for (Integer no : numbers) {
      int add = String.valueOf(no).length() + (kept.isEmpty() ? 0 : 1);
      if (length + add > MAX_EVIDENCE_NOS_LENGTH) {
        break;
      }
      kept.add(no);
      length += add;
    }
    return kept;
  }

  /** PostgreSQL 글 칸에 넣을 수 없는 NUL(U+0000)을 뺀다. 웹 검색 결과 · LLM 출력에 섞여 오면 저장이 통째로 실패한다. */
  static String text(String value) {
    return value == null || value.indexOf('\u0000') < 0 ? value : value.replace("\u0000", "");
  }

  private static String clip(String value, int limit) {
    String text = text(value);
    if (text == null) {
      return null;
    }
    return text.length() <= limit ? text : text.substring(0, limit);
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }
}
