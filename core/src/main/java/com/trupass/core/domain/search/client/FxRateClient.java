package com.trupass.core.domain.search.client;

import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.util.Optional;

/** USD 기준 환율표를 주는 공급원. 실패하면 비어 있고 예외를 던지지 않는다. */
public interface FxRateClient {

  /** 로그와 환율 출처에 쓰는 공급원 이름. */
  String source();

  /** 지금 받을 수 있는 가장 최근 환율표. 받지 못했거나 값이 이상하면 비어 있다. */
  Optional<FxClientResDTO.UsdRates> latest();
}
