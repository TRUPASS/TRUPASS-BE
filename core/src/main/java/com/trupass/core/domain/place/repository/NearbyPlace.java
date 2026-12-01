package com.trupass.core.domain.place.repository;

/** 숙소 좌표 주변 조회 결과 한 줄. {@link PlaceRepository#findNearby}의 열 별칭과 이름이 같다. */
public interface NearbyPlace {
  Long getId();

  /** Overture 장소 id. 다시 적재하면 {@code id}는 바뀔 수 있어도 이 값은 그대로다. */
  String getSourceId();

  String getName();

  String getNameAlt();

  String getPlaceGroup();

  String getCategory();

  Double getLatitude();

  Double getLongitude();

  Float getConfidence();

  Short getSourceCount();

  String getWebsite();

  String getAddress();

  /** 숙소 좌표에서 직선거리(미터). */
  Double getDistanceMeters();
}
