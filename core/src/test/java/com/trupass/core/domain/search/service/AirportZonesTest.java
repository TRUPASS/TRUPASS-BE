package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AirportZonesTest {

  @Test
  void 이름이_있는_공항은_모두_시간대가_있다() {
    assertThat(AirportNames.codes()).isNotEmpty().allMatch(code -> AirportZones.of(code) != null);
    assertThat(AirportZones.of("XXX")).isNull();
  }
}
