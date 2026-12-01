package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import com.trupass.core.domain.place.repository.NearbyPlace;

/** 숙소 주변 후보 장소 하나. 장소 DB에서 읽은 값 그대로다. */
public record PlaceCandidate(
    Long id,
    String sourceId,
    String name,
    String nameAlt,
    PlaceGroup group,
    String category,
    double latitude,
    double longitude,
    double distanceMeters,
    double confidence,
    int sourceCount,
    String website,
    String address) {

  static PlaceCandidate of(NearbyPlace row) {
    return new PlaceCandidate(
        row.getId(),
        row.getSourceId(),
        row.getName(),
        row.getNameAlt(),
        PlaceGroup.valueOf(row.getPlaceGroup()),
        row.getCategory(),
        row.getLatitude(),
        row.getLongitude(),
        row.getDistanceMeters(),
        row.getConfidence(),
        row.getSourceCount(),
        row.getWebsite(),
        row.getAddress());
  }
}
