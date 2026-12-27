package com.trupass.core.domain.search.service;

import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import java.util.List;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 답을 기다리는 검색의 조건과 질문을 저장하는 JSON 형식. */
final class PendingInputJson {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final TypeReference<List<SearchQuestion>> QUESTIONS = new TypeReference<>() {};

  private PendingInputJson() {}

  static String write(AgentClientResDTO.Requirements requirements) {
    return MAPPER.writeValueAsString(requirements);
  }

  static String write(List<SearchQuestion> questions) {
    return MAPPER.writeValueAsString(questions);
  }

  static AgentClientResDTO.Requirements requirements(String json) {
    return MAPPER.readValue(json, AgentClientResDTO.Requirements.class);
  }

  static List<SearchQuestion> questions(String json) {
    return MAPPER.readValue(json, QUESTIONS);
  }
}
