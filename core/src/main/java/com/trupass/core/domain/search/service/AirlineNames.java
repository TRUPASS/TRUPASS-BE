package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.Carrier;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * 항공사 코드(IATA) → 화면에 쓰는 한국어 항공사 이름. 공급사마다 이름이 영어거나 한국어라, 검색 결과를 저장할 때 하나로 맞춘다. 주문 · 내 여행 · 문서 · 메일은
 * 그때 저장한 이름을 쓴다.
 *
 * <p>프론트의 {@code airlines.json}(로고와 이름)과 같은 이름을 쓴다. 한쪽을 고치면 다른 쪽도 고친다.
 */
final class AirlineNames {
  private static final Map<String, String> NAMES =
      Map.ofEntries(
          Map.entry("KE", "대한항공"),
          Map.entry("OZ", "아시아나항공"),
          Map.entry("7C", "제주항공"),
          Map.entry("LJ", "진에어"),
          Map.entry("TW", "트리니티항공"),
          Map.entry("BX", "에어부산"),
          Map.entry("RS", "에어서울"),
          Map.entry("ZE", "이스타항공"),
          Map.entry("YP", "에어프레미아"),
          Map.entry("JL", "일본항공"),
          Map.entry("NH", "전일본공수"),
          Map.entry("MM", "피치항공"),
          Map.entry("GK", "젯스타 재팬"),
          Map.entry("BC", "스카이마크"),
          Map.entry("7G", "스타플라이어"),
          Map.entry("HD", "에어두"),
          Map.entry("6J", "솔라시드항공"),
          Map.entry("IJ", "스프링 재팬"),
          Map.entry("CA", "중국국제항공"),
          Map.entry("MU", "중국동방항공"),
          Map.entry("CZ", "중국남방항공"),
          Map.entry("FM", "상하이항공"),
          Map.entry("SC", "산둥항공"),
          Map.entry("ZH", "심천항공"),
          Map.entry("MF", "샤먼항공"),
          Map.entry("HU", "하이난항공"),
          Map.entry("HO", "길상항공"),
          Map.entry("3U", "쓰촨항공"),
          Map.entry("9C", "춘추항공"),
          Map.entry("CX", "캐세이퍼시픽"),
          Map.entry("UO", "홍콩익스프레스"),
          Map.entry("HX", "홍콩항공"),
          Map.entry("NX", "에어마카오"),
          Map.entry("CI", "중화항공"),
          Map.entry("BR", "에바항공"),
          Map.entry("B7", "유니항공"),
          Map.entry("JX", "스타럭스항공"),
          Map.entry("IT", "타이거에어 타이완"),
          Map.entry("SQ", "싱가포르항공"),
          Map.entry("TR", "스쿠트"),
          Map.entry("3K", "젯스타 아시아"),
          Map.entry("TG", "타이항공"),
          Map.entry("XJ", "타이 에어아시아 엑스"),
          Map.entry("VN", "베트남항공"),
          Map.entry("VJ", "비엣젯항공"),
          Map.entry("QH", "뱀부항공"),
          Map.entry("BL", "퍼시픽항공"),
          Map.entry("PR", "필리핀항공"),
          Map.entry("5J", "세부퍼시픽"),
          Map.entry("MH", "말레이시아항공"),
          Map.entry("AK", "에어아시아"),
          Map.entry("D7", "에어아시아 엑스"),
          Map.entry("HR", "한에어"),
          Map.entry("W2", "플렉스플라이트"));

  private AirlineNames() {}

  /** 화면에 쓸 이름. 모르는 항공사면 공급사가 준 이름을 그대로 쓴다. */
  static @Nullable String of(Carrier carrier) {
    return carrier.code() == null
        ? carrier.name()
        : NAMES.getOrDefault(carrier.code(), carrier.name());
  }
}
