package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.Carrier;
import org.junit.jupiter.api.Test;

class AirlineNamesTest {
  @Test
  void 아는_항공사는_한국어_이름으로_맞추고_모르는_항공사는_공급사가_준_이름을_쓴다() {
    assertThat(AirlineNames.of(new Carrier("ZE", "Eastar Jet"))).isEqualTo("이스타항공");
    assertThat(AirlineNames.of(new Carrier("KE", null))).isEqualTo("대한항공");
    assertThat(AirlineNames.of(new Carrier("DL", "Delta Air Lines"))).isEqualTo("Delta Air Lines");
    assertThat(AirlineNames.of(new Carrier(null, "Hahn Air"))).isEqualTo("Hahn Air");
  }
}
