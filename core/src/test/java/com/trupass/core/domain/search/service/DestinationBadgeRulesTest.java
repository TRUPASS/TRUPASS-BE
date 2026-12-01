package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 여행경보 · 무비자 표식 규칙. 경보 줄은 픽스처(fixtures/mofa/)를 본뜬 합성 줄이다. 필리핀 비고는 2026-11-24 화면 값을 옮긴 것이다. */
class DestinationBadgeRulesTest {

  private static TravelInfoClientResDTO.AdvisoryRow row(
      String code, String name, int level, String region, String remark) {
    return new TravelInfoClientResDTO.AdvisoryRow(code, name, level, region, remark);
  }

  @Test
  void 일본은_일부_지역_3단계다() {
    List<TravelInfoClientResDTO.AdvisoryRow> rows =
        List.of(
            row("JP", "일본", 1, "일부", "오키나와 일부 해역"),
            row("JP", "일본", 2, "일부", "후쿠시마 원전 반경 30~80km"),
            row("JP", "일본", 3, "일부", "후쿠시마 원전 반경 30km 이내 및 일본 정부 지정 피난지시구역"));

    assertThat(DestinationBadgeRules.advisory(rows))
        .contains(
            new DestinationBadgeRules.Advisory(
                3, "여행경보 일부 지역 3단계 출국권고", SearchResDTO.AdvisoryTone.INFO));
  }

  @Test
  void 태국은_1단계와_일부_지역_3단계다() {
    List<TravelInfoClientResDTO.AdvisoryRow> rows =
        List.of(
            row("TH", "태국", 3, "일부", "송클라 주 남부 말레이시아 접경지역, 파타니 주, 나라티왓 주, 얄라 주"),
            row("TH", "태국", 2, "일부", "딱 주"),
            row("TH", "태국", 1, "일부", "2.3단계 및 특별여행주의보 발령 지역을 제외한 지역"));

    assertThat(DestinationBadgeRules.advisory(rows))
        .contains(
            new DestinationBadgeRules.Advisory(
                3, "여행경보 1단계 여행유의 · 일부 지역 3단계", SearchResDTO.AdvisoryTone.INFO));
  }

  @Test
  void 필리핀의_3단계_비고는_나머지_지역이_아니다() {
    List<TravelInfoClientResDTO.AdvisoryRow> rows =
        List.of(
            row("PH", "필리핀", 4, "일부", "민다나오의 잠보앙가, 술루‧바실란 타위타위 군도"),
            row("PH", "필리핀", 3, "일부", "팔라완섬 2단계 지역(아볼란, 나라, 케손) 이남, 민다나오섬 일부(2단계 및 4단계 지역 제외)"),
            row(
                "PH",
                "필리핀",
                2,
                "일부",
                "1, 3, 4단계 지역을 제외한 지역 , 시아르가오주 및 다바오 카가얀데오로시, 라귄딩안 공항 및 N9 도로 일부"),
            row("PH", "필리핀", 1, "일부", "수빅시, 보라카이섬, 보홀섬, 세부막탄섬(라푸라푸시)"));

    assertThat(DestinationBadgeRules.advisory(rows))
        .contains(
            new DestinationBadgeRules.Advisory(
                4, "여행경보 2단계 여행자제 · 일부 지역 4단계", SearchResDTO.AdvisoryTone.DANGER));
  }

  @Test
  void 전체_지역_한_줄이면_그_단계다() {
    assertThat(DestinationBadgeRules.advisory(List.of(row("VN", "베트남", 1, "전체", "전 지역"))))
        .contains(
            new DestinationBadgeRules.Advisory(1, "여행경보 1단계 여행유의", SearchResDTO.AdvisoryTone.INFO));
    assertThat(DestinationBadgeRules.advisory(List.of(row("GH", "가나", 2, "전체", "전 지역"))))
        .contains(
            new DestinationBadgeRules.Advisory(
                2, "여행경보 2단계 여행자제", SearchResDTO.AdvisoryTone.CAUTION));
    assertThat(DestinationBadgeRules.advisory(List.of(row("AE", "아랍에미리트", 3, "전체", ""))))
        .contains(
            new DestinationBadgeRules.Advisory(
                3, "여행경보 3단계 출국권고", SearchResDTO.AdvisoryTone.DANGER));
  }

  @Test
  void 나머지_지역_문구를_알아본다() {
    for (String remark :
        List.of(
            "3단계 지역을 제외한 지역", "3단계 지역을 제외한 전 지역", "3단계 지역 외 전 지역", "그 외 지역", "나머지 지역", "나머지지역")) {
      List<TravelInfoClientResDTO.AdvisoryRow> rows =
          List.of(row("XX", "", 3, "일부", "국경 지역"), row("XX", "", 1, "일부", remark));

      assertThat(DestinationBadgeRules.advisory(rows))
          .as(remark)
          .get()
          .extracting(DestinationBadgeRules.Advisory::label)
          .isEqualTo("여행경보 1단계 여행유의 · 일부 지역 3단계");
    }
  }

  @Test
  void 일부_지역만_4단계여도_위험이다() {
    List<TravelInfoClientResDTO.AdvisoryRow> rows =
        List.of(row("RU", "러시아", 4, "일부", "우크라이나 접경지역(쿠르스크주 전체 및 로스토프·벨고로드 지역)"));

    assertThat(DestinationBadgeRules.advisory(rows))
        .contains(
            new DestinationBadgeRules.Advisory(
                4, "여행경보 일부 지역 4단계 여행금지", SearchResDTO.AdvisoryTone.DANGER));
  }

  @Test
  void 단계가_비었거나_0이면_경보가_없다() {
    assertThat(DestinationBadgeRules.advisory(List.of(row("GH", "가나", 0, "", "")))).isEmpty();
    assertThat(DestinationBadgeRules.advisory(List.of(row("XX", "", 5, "전체", "")))).isEmpty();
    assertThat(DestinationBadgeRules.advisory(List.of())).isEmpty();
  }

  @Test
  void 무비자_일수를_읽는다() {
    assertThat(DestinationBadgeRules.visa("JP", "90일"))
        .contains(new DestinationBadgeRules.Visa(90, "무비자 90일"));
    assertThat(DestinationBadgeRules.visa("TH", " 30 일 "))
        .contains(new DestinationBadgeRules.Visa(30, "무비자 30일"));
    assertThat(DestinationBadgeRules.visa("XX", "3개월"))
        .contains(new DestinationBadgeRules.Visa(90, "무비자 3개월"));
    assertThat(DestinationBadgeRules.visa("XX", "９０일"))
        .contains(new DestinationBadgeRules.Visa(90, "무비자 90일"));
  }

  @Test
  void 비자가_필요하면_일수_없이_알린다() {
    assertThat(DestinationBadgeRules.visa("CN", "X"))
        .contains(new DestinationBadgeRules.Visa(null, "비자 필요"));
    assertThat(DestinationBadgeRules.visa("XX", "×"))
        .contains(new DestinationBadgeRules.Visa(null, "비자 필요"));
  }

  @Test
  void 모르는_문구는_배지를_만들지_않는다() {
    assertThat(DestinationBadgeRules.visa("XX", "도착비자")).isEmpty();
    assertThat(DestinationBadgeRules.visa("XX", "0일")).isEmpty();
    assertThat(DestinationBadgeRules.visa("XX", "400일")).isEmpty();
    assertThat(DestinationBadgeRules.visa("XX", "13개월")).isEmpty();
    assertThat(DestinationBadgeRules.visa("XX", "")).isEmpty();
    assertThat(DestinationBadgeRules.visa("XX", null)).isEmpty();
  }

  @Test
  void ESTA와_전자여행허가를_덧붙인다() {
    assertThat(DestinationBadgeRules.visa("US", "90일(ESTA)"))
        .contains(new DestinationBadgeRules.Visa(90, "무비자 90일 · ESTA 필요"));
    assertThat(DestinationBadgeRules.visa("CA", "6개월(eTA)"))
        .contains(new DestinationBadgeRules.Visa(180, "무비자 6개월 · 전자여행허가 필요"));
    assertThat(DestinationBadgeRules.visa("XX", "90일(전자여행허가 필요)"))
        .contains(new DestinationBadgeRules.Visa(90, "무비자 90일 · 전자여행허가 필요"));
  }

  @Test
  void 베트남_옛_15일은_45일로_고친다() {
    assertThat(DestinationBadgeRules.visa("VN", "15일"))
        .contains(new DestinationBadgeRules.Visa(45, "무비자 45일"));
    assertThat(DestinationBadgeRules.visa("VN", "45일"))
        .contains(new DestinationBadgeRules.Visa(45, "무비자 45일"));
    assertThat(DestinationBadgeRules.visa("XX", "15일"))
        .contains(new DestinationBadgeRules.Visa(15, "무비자 15일"));
  }

  @Test
  void 나라는_숫자_코드를_먼저_보고_다음에_이름을_본다() {
    assertThat(DestinationBadgeRules.resolveCountry("392", "가나", "GA")).contains("JP");
    assertThat(DestinationBadgeRules.resolveCountry("0764", "", "")).contains("TH");
    assertThat(DestinationBadgeRules.resolveCountry("", "타이완", "")).contains("TW");
    assertThat(DestinationBadgeRules.resolveCountry("", " 대 만 (중화민국)", "")).contains("TW");
    assertThat(DestinationBadgeRules.resolveCountry("", "가나", "JP")).isEmpty();
    assertThat(DestinationBadgeRules.resolveCountry("", "", "jp")).contains("JP");
    assertThat(DestinationBadgeRules.resolveCountry("840", "미합중국", "US")).isEmpty();
  }

  @Test
  void 비자_표는_카탈로그_나라만_담는다() {
    Map<String, DestinationBadgeRules.Visa> table =
        DestinationBadgeRules.visaTable(
            List.of(
                new TravelInfoClientResDTO.VisaRow("392", "JP", "일본", "90일", ""),
                new TravelInfoClientResDTO.VisaRow("764", "TH", "태국", "90일", ""),
                new TravelInfoClientResDTO.VisaRow("840", "US", "미합중국", "90일(ESTA)", ""),
                new TravelInfoClientResDTO.VisaRow("156", "CN", "중국", "X", ""),
                new TravelInfoClientResDTO.VisaRow("", "GA", "가나", "90일", "")));

    assertThat(table)
        .containsOnlyKeys("JP", "TH")
        .containsEntry("JP", new DestinationBadgeRules.Visa(90, "무비자 90일"));
  }

  @Test
  void 카탈로그의_해외_나라는_모두_조회_표에_있다() {
    List<String> codes = DestinationBadgeRules.COUNTRIES.stream().map(c -> c.code()).toList();

    assertThat(SearchQueryService.COUNTRY_NAMES.keySet().stream().filter(c -> !"KR".equals(c)))
        .isNotEmpty()
        .allSatisfy(code -> assertThat(codes).contains(code));
    for (DestinationBadgeRules.Country country : DestinationBadgeRules.COUNTRIES) {
      assertThat(country.names()).contains(SearchQueryService.COUNTRY_NAMES.get(country.code()));
    }
  }
}
