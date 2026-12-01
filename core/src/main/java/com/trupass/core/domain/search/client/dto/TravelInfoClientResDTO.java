package com.trupass.core.domain.search.client.dto;

/** 외교부 공공데이터 응답을 공급원과 상관없는 모양으로 옮긴 것. API 응답이 아니고, 문자열은 null 대신 빈 문자열이다. */
public final class TravelInfoClientResDTO {
  private TravelInfoClientResDTO() {}

  /**
   * 여행경보 한 줄. 한 나라가 지역마다 여러 줄일 수 있다.
   *
   * @param countryCode ISO 2자리 코드({@code country_iso_alp2}).
   * @param countryName 한국어 나라 이름({@code country_nm}).
   * @param level 경보 단계 1–4. 비어 있으면 0이다.
   * @param regionType 지역 구분({@code region_ty}, 예: "전체", "일부").
   * @param remark 지역 설명. HTML 엔티티는 풀어 두었다.
   */
  public record AdvisoryRow(
      String countryCode, String countryName, int level, String regionType, String remark) {}

  /**
   * 입국허가요건 한 줄.
   *
   * @param isoNumeric ISO 숫자 코드({@code iso_num}). 없으면 빈 문자열이다.
   * @param countryCode ISO 2자리 코드({@code country_iso_alp2}). 공식 예시에도 틀린 값이 있어 이름을 먼저 본다.
   * @param generalPassportText 일반여권 무비자 기간 문구({@code gnrl_pspt_visa_cn}, 예: "90일", "3개월", "X").
   */
  public record VisaRow(
      String isoNumeric,
      String countryCode,
      String countryName,
      String generalPassportText,
      String remark) {}
}
