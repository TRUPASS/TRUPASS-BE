package com.trupass.core.domain.place.service;

import java.util.Locale;

/**
 * 직선거리로 도보 시간을 어림한다. 실제 길은 직선보다 길어서 1.3배로 보고, 걷는 속도는 분당 80m로 잡는다(부동산 표기 기준).
 *
 * <p>후보를 고르고 추천을 저장할 때 쓰는 어림값이다. 화면에는 "도보 약 6분 (450m)"처럼 직선거리와 함께 보여 준다. 실제 길로 잰 시간은 {@link
 * PlaceMapInfoService}가 따로 준다.
 */
public final class WalkTime {
  static final double DETOUR = 1.3;
  static final double METERS_PER_MINUTE = 80;

  private WalkTime() {}

  /** 도보 몇 분(최소 1분). */
  public static int minutes(double straightMeters) {
    return Math.max(1, (int) Math.ceil(straightMeters * DETOUR / METERS_PER_MINUTE));
  }

  /** 걸어서 {@code minutes}분 안에 닿는 직선거리(미터). */
  public static int radiusFor(int minutes) {
    return (int) Math.floor(minutes * METERS_PER_MINUTE / DETOUR);
  }

  /** 450 → "450m", 1234 → "1.2km" */
  public static String distanceText(double meters) {
    long rounded = Math.round(meters);
    if (rounded < 1000) {
      return rounded + "m";
    }
    return String.format(Locale.ROOT, "%.1fkm", rounded / 1000.0);
  }

  /** "도보 약 6분". 실제 길로 잰 시간이 아니라서 "약"을 붙인다. */
  public static String walkText(double straightMeters) {
    return "도보 약 " + minutes(straightMeters) + "분";
  }
}
