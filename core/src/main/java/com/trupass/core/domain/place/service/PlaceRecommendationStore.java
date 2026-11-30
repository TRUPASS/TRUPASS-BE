package com.trupass.core.domain.place.service;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 장소 추천 저장과 읽기. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다(규칙 6). 웹 검색 · AI · 후기 검색은 {@link
 * PlaceRecommendationService}가 트랜잭션 밖에서 끝낸 뒤 결과만 넘긴다.
 */
@Component
class PlaceRecommendationStore {
  private static final int MAX_TITLE_LENGTH = 500;
  private static final int MAX_SITE_LENGTH = 200;
  private static final int MAX_WEBSITE_LENGTH = 500;
  private static final int MAX_ADDRESS_LENGTH = 300;
  private static final int MAX_SUB_LENGTH = 200;
  private static final int MAX_AREA_LENGTH = 50;
  private static final int MAX_REQUEST_LENGTH = 500;

  /** 저장한 추천 한 건과 딸린 행 전부. {@code reviews}는 항목 id → 후기. */
  record Loaded(
      PlaceRecommendation recommendation,
      List<PlaceRecommendationGroup> groups,
      List<PlaceRecommendationItem> items,
      List<PlaceRecommendationSource> sources,
      Map<Long, List<PlaceRecommendationReview>> reviews,
      List<String> revisions) {}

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

  /** 이 검색 버전에 앞서 보낸 수정 요청(오래된 것부터). */
  @Transactional(readOnly = true)
  List<String> revisions(Long searchVersionId) {
    return revisionsUpTo(searchVersionId, Integer.MAX_VALUE);
  }

  private List<String> revisionsUpTo(Long searchVersionId, int recommendationNo) {
    return recommendationRepository
        .findBySearchVersionIdOrderByRecommendationNoAsc(searchVersionId)
        .stream()
        .filter(r -> r.getRecommendationNo() <= recommendationNo)
        .map(PlaceRecommendation::getRevisionRequest)
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * 새 추천을 저장한다. 번호는 이 버전의 마지막 번호 + 1이다. 동시에 두 번 저장하면 한쪽이 유일 제약에 걸린다({@code
   * DataIntegrityViolationException}, 부르는 쪽이 한 번 더 시도한다).
   */
  @Transactional
  Loaded save(
      SelectedStay stay, String revisionRequest, PlaceSearchService.Result result, Instant now) {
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
                result.phrases(),
                result.selectedBy(),
                result.engine(),
                result.notices(),
                result.dataRelease(),
                result.promptTokens(),
                result.outputTokens(),
                now,
                now));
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
        items.add(
            new PlaceRecommendationItem(
                id,
                group.key(),
                place.no(),
                p.id(),
                p.sourceId(),
                p.name(),
                place.nameKo(),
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
                evidenceNos(place.evidenceNos())));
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
              e.url(),
              clip(e.title(), MAX_TITLE_LENGTH),
              clip(e.siteName(), MAX_SITE_LENGTH),
              e.usage()));
    }
    sources = sourceRepository.saveAll(sources);

    Map<Long, List<PlaceResDTO.Review>> reviewsByItem = new LinkedHashMap<>();
    for (int i = 0; i < items.size(); i++) {
      reviewsByItem.put(items.get(i).getId(), itemReviews.get(i));
    }
    Map<Long, List<PlaceRecommendationReview>> reviews = insertReviews(reviewsByItem);
    return new Loaded(
        recommendation, groups, items, sources, reviews, revisionsUpTo(stay.searchVersionId(), no));
  }

  /** 이 검색 버전의 가장 최근 추천. */
  @Transactional(readOnly = true)
  Optional<Loaded> latest(Long searchVersionId) {
    return recommendationRepository
        .findFirstBySearchVersionIdOrderByRecommendationNoDesc(searchVersionId)
        .map(this::load);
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
        reviews,
        revisionsUpTo(recommendation.getSearchVersionId(), recommendation.getRecommendationNo()));
  }

  /** 저장한 후기를 지우고 새로 찾은 후기로 바꾼다. 찾은 시각을 남긴다. */
  @Transactional
  Map<Long, List<PlaceRecommendationReview>> replaceReviews(
      Long recommendationId, Map<Long, List<PlaceResDTO.Review>> reviewsByItem, Instant now) {
    if (!reviewsByItem.isEmpty()) {
      reviewRepository.deleteByItemIds(reviewsByItem.keySet());
    }
    Map<Long, List<PlaceRecommendationReview>> reviews = insertReviews(reviewsByItem);
    recommendationRepository
        .findById(recommendationId)
        .ifPresent(recommendation -> recommendation.reviewsFetched(now));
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
                review.url(),
                clip(review.title(), MAX_TITLE_LENGTH),
                clip(review.siteName(), MAX_SITE_LENGTH),
                review.thumbnailUrl(),
                review.thumbnailSource(),
                review.postedAt()));
      }
    });
    Map<Long, List<PlaceRecommendationReview>> saved = new LinkedHashMap<>();
    reviewsByItem.keySet().forEach(itemId -> saved.put(itemId, new ArrayList<>()));
    reviewRepository.saveAll(rows).forEach(row -> saved.get(row.getItemId()).add(row));
    return saved;
  }

  private static List<Integer> evidenceNos(List<Integer> numbers) {
    // 쉼표로 이어 200자에 담는다(근거는 많아야 40건).
    List<Integer> kept = new ArrayList<>();
    int length = 0;
    for (Integer no : numbers) {
      int add = String.valueOf(no).length() + (kept.isEmpty() ? 0 : 1);
      if (length + add > 200) {
        break;
      }
      kept.add(no);
      length += add;
    }
    return kept;
  }

  private static String clip(String text, int limit) {
    if (text == null) {
      return null;
    }
    return text.length() <= limit ? text : text.substring(0, limit);
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }
}
