package com.trupass.core.domain.place.entity.enums;

/** 장소를 고른 방식. LLM이 꺼져 있거나 실패하면 RULE(점수 순)로 고르고 안내 문장에 적는다. */
public enum PlaceSelectedBy {
  LLM,
  RULE
}
