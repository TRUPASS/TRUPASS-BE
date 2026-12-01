package com.trupass.core.domain.search.client;

import java.util.List;

/** 먼저 물어볼 순서대로 놓은 환율 공급원. 꺼져 있으면 비어 있다. */
public record FxRateClients(List<FxRateClient> inOrder) {
  public FxRateClients {
    inOrder = List.copyOf(inOrder);
  }
}
