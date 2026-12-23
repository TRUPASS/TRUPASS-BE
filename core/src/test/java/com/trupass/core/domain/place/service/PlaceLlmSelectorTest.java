package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.place.service.PlaceRanker.RankedPlace;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlaceLlmSelectorTest {
  private static final RankedPlace MUSEUM = ranked(1, "国立西洋美術館", PlaceGroup.SIGHT, 437, 1, 2);
  private static final RankedPlace ZOO = ranked(2, "上野動物園", PlaceGroup.SIGHT, 946, 3);
  private static final RankedPlace RAMEN = ranked(3, "博多ラーメン長浜や 上野店", PlaceGroup.FOOD, 378);

  private static final List<PlaceLlmSelector.Pool> POOLS =
      List.of(
          new PlaceLlmSelector.Pool("fit", "요청 맞춤", List.of(MUSEUM, RAMEN)),
          new PlaceLlmSelector.Pool("sight", "많이 찾는 명소", List.of(MUSEUM, ZOO)),
          new PlaceLlmSelector.Pool("food", "주변 음식점", List.of(RAMEN)));

  @Test
  void 같은_장소는_묶음이_달라도_같은_key다() {
    Map<Long, String> keys = PlaceLlmSelector.keys(POOLS);

    assertThat(keys).containsExactly(Map.entry(1L, "P1"), Map.entry(3L, "P2"), Map.entry(2L, "P3"));
  }

  @Test
  void 요청에는_보낸_근거_번호만_남기고_수정_요청에_번호를_붙인다() {
    PlaceLlmSelector.Input input =
        new PlaceLlmSelector.Input(
            "도쿄",
            "上野",
            "  미술관   탐방 ",
            List.of("조용한 곳 위주로", " ", "라멘집도"),
            POOLS,
            List.of(
                new PlaceLlmSelector.AiEvidence(1, "上野の美術館", "国立西洋美術館", "a.test"),
                // 2번은 LINK_ONLY라 service가 빼고 넘긴다. 후보가 2번을 가리켜도 보내지 않는다.
                new PlaceLlmSelector.AiEvidence(3, "上野観光", "上野動物園", "c.test")),
            2,
            new PlaceClientReqDTO.TravelerProfile(30, List.of("문화 · 예술")));

    PlaceClientReqDTO.Selection request =
        PlaceLlmSelector.request(input, PlaceLlmSelector.keys(POOLS));

    assertThat(request.request()).isEqualTo("미술관 탐방");
    assertThat(request.revision()).isEqualTo("1. 조용한 곳 위주로\n2. 라멘집도");
    assertThat(request.perGroup()).isEqualTo(2);
    assertThat(request.travelerProfile())
        .isEqualTo(new PlaceClientReqDTO.TravelerProfile(30, List.of("문화 · 예술")));
    assertThat(request.evidence())
        .extracting(PlaceClientReqDTO.SelectionEvidence::no)
        .containsExactly(1, 3);
    PlaceClientReqDTO.SelectionCandidate museum =
        request.groups().getFirst().candidates().getFirst();
    assertThat(museum.key()).isEqualTo("P1");
    assertThat(museum.evidence()).containsExactly(1);
    assertThat(museum.distanceMeters()).isEqualTo(437);
    assertThat(request.groups().get(1).candidates())
        .extracting(PlaceClientReqDTO.SelectionCandidate::key)
        .containsExactly("P1", "P3");
  }

  @Test
  void 근거가_많으면_후보_이름이_나온_근거를_먼저_보낸다() {
    List<PlaceLlmSelector.AiEvidence> evidence = new ArrayList<>();
    for (int no = 1; no <= 40; no++) {
      evidence.add(new PlaceLlmSelector.AiEvidence(no, "t" + no, null, "s.test"));
    }
    RankedPlace late = ranked(9, "遅い", PlaceGroup.SIGHT, 100, 38, 39);
    List<PlaceLlmSelector.Pool> pools =
        List.of(new PlaceLlmSelector.Pool("sight", "명소", List.of(late)));

    PlaceClientReqDTO.Selection request =
        PlaceLlmSelector.request(
            new PlaceLlmSelector.Input("도쿄", null, null, List.of(), pools, evidence, 3, null),
            PlaceLlmSelector.keys(pools));

    assertThat(request.evidence()).hasSize(PlaceLlmSelector.MAX_EVIDENCE);
    assertThat(request.evidence())
        .extracting(PlaceClientReqDTO.SelectionEvidence::no)
        .contains(38, 39)
        .doesNotContain(29, 30, 40)
        .isSorted();
    assertThat(request.area()).isNull();
    assertThat(request.request()).isNull();
    assertThat(request.revision()).isNull();
  }

  @Test
  void 수정_요청이_길면_오래된_것부터_뺀다() {
    String text = PlaceLlmSelector.revisionText(List.of("가".repeat(700), "나".repeat(300), "다"));

    assertThat(text).isEqualTo("1. " + "나".repeat(300) + "\n2. 다");
  }

  @Test
  void 적용할_수정_요청은_최근_5개이고_번호를_붙여_1000자_안이다() {
    assertThat(PlaceLlmSelector.appliedRevisions(List.of("1", " ", "2", "3", "4", "5", "6  7")))
        .containsExactly("2", "3", "4", "5", "6 7");
    // 300자 5개는 번호를 붙이면 1,000자를 넘어서 오래된 것부터 뺀다
    List<String> long5 = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      long5.add(String.valueOf(i).repeat(300));
    }
    List<String> applied = PlaceLlmSelector.appliedRevisions(long5);
    assertThat(applied).hasSize(3).containsExactly(long5.get(2), long5.get(3), long5.get(4));
    assertThat(PlaceLlmSelector.revisionText(long5)).hasSizeLessThanOrEqualTo(1000);
    assertThat(PlaceLlmSelector.appliedRevisions(null)).isEmpty();
    assertThat(PlaceLlmSelector.revisionText(List.of(" "))).isNull();
  }

  @Test
  void 도시와_동네_이름은_agent_한도에_맞춰_자른다() {
    PlaceClientReqDTO.Selection request =
        PlaceLlmSelector.request(
            new PlaceLlmSelector.Input(
                "도".repeat(60), "上".repeat(60), null, List.of(), POOLS, List.of(), 3, null),
            PlaceLlmSelector.keys(POOLS));

    assertThat(request.city()).hasSize(50);
    assertThat(request.area()).hasSize(PlaceLlmSelector.MAX_AREA_LENGTH);
  }

  @Test
  void 받은_결과에서_후보에_없는_key_다른_묶음_중복_한도_초과를_버린다() {
    Map<Long, String> keys = PlaceLlmSelector.keys(POOLS);
    PlaceClientResDTO.Selection response =
        new PlaceClientResDTO.Selection(
            List.of(" 미술관 ", "미술관", "", "건축물   탐방", "가".repeat(40), "a", "b", "c"),
            "  우에노  ",
            java.util.Arrays.asList(
                pick("P1", "fit", "국립서양미술관", "미술관", "이유", "건축물 탐방", List.of(1, 99)),
                pick("P9", "fit", "지어낸 곳", "명소", "이유", null, List.of()),
                pick("P3", "fit", "동물원", "동물원", "이유", null, List.of()),
                pick("P2", "fit", "라멘", "라멘집", "이유", "야경", List.of()),
                pick("P1", "sight", "중복", "미술관", "이유", null, List.of()),
                pick(" P3 ", " sight ", "  ", " ", "", null, List.of(3)),
                pick("P2", "food", "하카타", "라멘집", "이유", null, List.of()),
                null,
                pick("P2", "shopping", "없는 묶음", "가게", "이유", null, List.of())),
            true,
            100,
            20);

    PlaceLlmSelector.Selected selected =
        PlaceLlmSelector.validate(
            response, PlaceLlmSelector.candidates(POOLS, keys), Set.of(1, 3), 2);

    assertThat(selected.phrases()).containsExactly("미술관", "건축물 탐방", "가".repeat(30), "a", "b", "c");
    assertThat(selected.areaKo()).isEqualTo("우에노");
    assertThat(selected.picks())
        .extracting(PlaceLlmSelector.Pick::group, p -> p.place().place().name())
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("fit", "国立西洋美術館"),
            org.assertj.core.groups.Tuple.tuple("fit", "博多ラーメン長浜や 上野店"),
            org.assertj.core.groups.Tuple.tuple("sight", "上野動物園"));
    PlaceLlmSelector.Pick museum = selected.picks().getFirst();
    assertThat(museum.evidence()).containsExactly(1);
    assertThat(museum.fitPhrase()).isEqualTo("건축물 탐방");
    // 없는 구절은 버린다
    assertThat(selected.picks().get(1).fitPhrase()).isNull();
    // 빈 이름 · 종류 · 이유는 null(규칙 문장으로 채운다)
    PlaceLlmSelector.Pick zoo = selected.picks().get(2);
    assertThat(zoo.nameKo()).isNull();
    assertThat(zoo.kind()).isNull();
    assertThat(zoo.reason()).isNull();
    assertThat(zoo.evidence()).containsExactly(3);
  }

  @Test
  void 글자_수를_화면에_맞게_자른다() {
    Map<Long, String> keys = PlaceLlmSelector.keys(POOLS);
    PlaceClientResDTO.Selection response =
        new PlaceClientResDTO.Selection(
            List.of(),
            null,
            List.of(
                pick("P1", "sight", "이".repeat(150), "종".repeat(30), "유".repeat(100), null, null)),
            false,
            null,
            null);

    PlaceLlmSelector.Pick pick =
        PlaceLlmSelector.validate(response, PlaceLlmSelector.candidates(POOLS, keys), Set.of(), 3)
            .picks()
            .getFirst();

    assertThat(pick.nameKo()).hasSize(PlaceLlmSelector.MAX_NAME_LENGTH);
    assertThat(pick.kind()).hasSize(PlaceLlmSelector.MAX_KIND_LENGTH);
    assertThat(pick.reason()).hasSize(PlaceLlmSelector.MAX_REASON_LENGTH);
    assertThat(pick.evidence()).isEmpty();
  }

  @Test
  void 고른_장소가_하나도_남지_않으면_선정_실패다() {
    PlaceSelectionClient client = mock(PlaceSelectionClient.class);
    given(client.select(any()))
        .willReturn(
            new PlaceClientResDTO.Selection(
                List.of(),
                null,
                List.of(pick("P9", "fit", "x", "x", "x", null, List.of())),
                true,
                1,
                1));
    PlaceLlmSelector selector = new PlaceLlmSelector(client);

    assertThatThrownBy(() ->
            selector.select(
                new PlaceLlmSelector.Input("도쿄", null, null, List.of(), POOLS, List.of(), 3, null)))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SELECTION_FAILED));
  }

  private static PlaceClientResDTO.SelectionPick pick(
      String key,
      String group,
      String nameKo,
      String kind,
      String reason,
      String fit,
      List<Integer> evidence) {
    return new PlaceClientResDTO.SelectionPick(key, group, nameKo, kind, reason, fit, evidence);
  }

  private static RankedPlace ranked(
      long id, String name, PlaceGroup group, double distance, Integer... evidenceNos) {
    PlaceCandidate place =
        new PlaceCandidate(
            id,
            "s-" + id,
            name,
            null,
            group,
            "category",
            35.71,
            139.77,
            distance,
            0.9,
            1,
            null,
            null);
    return PlaceRanker.rank(place, 3000, List.of(evidenceNos), false, List.of());
  }
}
