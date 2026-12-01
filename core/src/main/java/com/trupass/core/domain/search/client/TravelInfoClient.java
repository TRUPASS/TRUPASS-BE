package com.trupass.core.domain.search.client;

import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import java.util.List;

/** 외교부 여행경보·입국허가요건(무비자) 목록. 실패하면 Unavailable을 던진다. */
public interface TravelInfoClient {

  /** 키가 있어 부를 수 있는지. 키가 비어 있으면 false이고 부르지 않는다. */
  boolean configured();

  /** 나라별 여행경보 목록 전체. 한 나라가 지역마다 여러 줄일 수 있다. */
  List<TravelInfoClientResDTO.AdvisoryRow> advisories();

  /** 나라별 입국허가요건(일반여권 무비자) 목록 전체. */
  List<TravelInfoClientResDTO.VisaRow> entryVisas();

  /** 받지 못한 이유. 키·주소를 담지 않고 원인도 싣지 않는다. */
  final class Unavailable extends RuntimeException {
    public Unavailable(String reason) {
      super(reason, null, false, false);
    }
  }
}
