package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.place.service.PlaceRanker.RankedPlace;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/**
 * 규칙 순위로 추린 묶음별 후보를 agent(LLM)에 보내 고르게 하고, 받은 결과를 core에서 한 번 더 거른다.
 *
 * <ul>
 *   <li>후보는 {@code P1}, {@code P2} …로만 가리킨다. 같은 장소는 묶음이 달라도 같은 key다. 좌표·주소·점수는 보내지 않는다.
 *   <li>근거는 AI 입력이 허용된 것({@code AI_INPUT})만 보낸다. 화면 전용(LINK_ONLY)은 제목도 보내지 않는다.
 *   <li>받은 결과에서 보낸 적 없는 key·묶음, 두 번째로 고른 같은 장소, 묶음 한도를 넘는 것, 보낸 적 없는 근거 번호를 버린다. 남는 것이 없으면 실패로 본다.
 * </ul>
 */
@Component
class PlaceLlmSelector {
  /** 묶음마다 보내는 후보 수(agent 한도 15). */
  static final int CANDIDATES_PER_GROUP = 12;

  /** 보내는 근거 수(agent 한도 30). */
  static final int MAX_EVIDENCE = 30;

  /** 보내는 수정 요청 수. 넘으면 오래된 것부터 뺀다. */
  static final int MAX_REVISIONS = 5;

  static final int MAX_PHRASES = 6;
  static final int MAX_PHRASE_LENGTH = 30;
  static final int MAX_NAME_LENGTH = 100;
  static final int MAX_KIND_LENGTH = 20;
  static final int MAX_REASON_LENGTH = 80;
  static final int MAX_AREA_LENGTH = 50;
  private static final int MAX_TITLE_LENGTH = 200;
  private static final int MAX_SNIPPET_LENGTH = 300;
  private static final int MAX_SITE_LENGTH = 200;
  private static final int MAX_REQUEST_LENGTH = 500;
  private static final int MAX_CITY_LENGTH = 50;
  private static final int MAX_REVISION_LENGTH = 1000;
  private static final int MAX_CANDIDATE_NAME_LENGTH = 300;
  private static final int MAX_CATEGORY_LENGTH = 80;

  /** 화면 묶음 하나와 LLM에 보낼 후보(점수 순). */
  record Pool(String key, String title, List<RankedPlace> places) {}

  /** AI 입력이 허용된 근거 한 건. */
  record AiEvidence(int no, String title, String snippet, String site) {}

  /**
   * @param city 도시 이름(한국어).
   * @param area 숙소 주변 동네 이름(현지 표기). 모르면 {@code null}.
   * @param request 처음 적은 체험 문장. 없으면 {@code null}.
   * @param revisions 장소 화면에서 보낸 수정 요청(오래된 것부터).
   * @param travelerProfile 회원 성향. 없으면 {@code null}.
   */
  record Input(
      String city,
      String area,
      String request,
      List<String> revisions,
      List<Pool> pools,
      List<AiEvidence> evidence,
      int perGroup,
      PlaceClientReqDTO.TravelerProfile travelerProfile) {}

  /**
   * 걸러 낸 선정 하나.
   *
   * @param nameKo 한국어 이름. 비었으면 {@code null}(화면은 현지 이름).
   * @param kind 한국어 종류. 비었으면 {@code null}(규칙 표로 채운다).
   * @param reason 한 줄 이유. 비었으면 {@code null}(규칙 문장으로 채운다).
   * @param fitPhrase {@link Selected#phrases} 중 하나. 없으면 {@code null}.
   * @param evidence 보낸 근거 중 이유에 쓴 번호.
   */
  record Pick(
      String group,
      RankedPlace place,
      String nameKo,
      String kind,
      String reason,
      String fitPhrase,
      List<Integer> evidence) {}

  record Selected(
      List<String> phrases,
      String areaKo,
      List<Pick> picks,
      boolean llmCalled,
      Integer promptTokens,
      Integer outputTokens) {}

  private final PlaceSelectionClient client;

  PlaceLlmSelector(PlaceSelectionClient client) {
    this.client = client;
  }

  /** LLM을 부르는 설정인지(mock이면 false). */
  boolean enabled() {
    return client.enabled();
  }

  /**
   * 후보 안에서 고른다.
   *
   * @throws GeneralException agent 호출이 실패하거나({@code PLACE502_3}, {@code PLACE504_2}) 후보 안의 장소를 하나도
   *     고르지 않았으면({@code PLACE502_3}).
   */
  Selected select(Input input) {
    Map<Long, String> keys = keys(input.pools());
    PlaceClientReqDTO.Selection request = request(input, keys);
    PlaceClientResDTO.Selection response = client.select(request);
    Set<Integer> sentEvidence = new HashSet<>();
    request.evidence().forEach(e -> sentEvidence.add(e.no()));
    Selected selected =
        validate(response, candidates(input.pools(), keys), sentEvidence, input.perGroup());
    if (selected.picks().isEmpty()) {
      throw new GeneralException(PlaceErrorCode.SELECTION_FAILED);
    }
    return selected;
  }

  /** 장소마다 key를 붙인다. 앞 묶음에서 처음 나온 순서대로 P1, P2 …. */
  static Map<Long, String> keys(List<Pool> pools) {
    Map<Long, String> keys = new LinkedHashMap<>();
    for (Pool pool : pools) {
      for (RankedPlace r : pool.places()) {
        keys.computeIfAbsent(r.place().id(), id -> "P" + (keys.size() + 1));
      }
    }
    return keys;
  }

  static PlaceClientReqDTO.Selection request(Input input, Map<Long, String> keys) {
    List<AiEvidence> evidence = evidenceToSend(input);
    Set<Integer> sent = new HashSet<>();
    evidence.forEach(e -> sent.add(e.no()));
    List<PlaceClientReqDTO.SelectionGroup> groups = new ArrayList<>();
    for (Pool pool : input.pools()) {
      List<PlaceClientReqDTO.SelectionCandidate> candidates = new ArrayList<>();
      for (RankedPlace r : pool.places()) {
        PlaceCandidate p = r.place();
        candidates.add(
            new PlaceClientReqDTO.SelectionCandidate(
                keys.get(p.id()),
                clip(p.name(), MAX_CANDIDATE_NAME_LENGTH),
                blankToNull(clip(p.nameAlt(), MAX_CANDIDATE_NAME_LENGTH)),
                blankToNull(clip(p.category(), MAX_CATEGORY_LENGTH)),
                (int) Math.round(p.distanceMeters()),
                r.evidenceNos().stream().filter(sent::contains).limit(MAX_EVIDENCE).toList()));
      }
      groups.add(new PlaceClientReqDTO.SelectionGroup(pool.key(), pool.title(), candidates));
    }
    return new PlaceClientReqDTO.Selection(
        clip(input.city(), MAX_CITY_LENGTH),
        blankToNull(clip(input.area(), MAX_AREA_LENGTH)),
        blankToNull(clip(input.request(), MAX_REQUEST_LENGTH)),
        revisionText(input.revisions()),
        groups,
        evidence.stream()
            .map(e ->
                new PlaceClientReqDTO.SelectionEvidence(
                    e.no(),
                    blankToNull(clip(e.title(), MAX_TITLE_LENGTH)),
                    blankToNull(clip(e.snippet(), MAX_SNIPPET_LENGTH)),
                    blankToNull(clip(e.site(), MAX_SITE_LENGTH))))
            .toList(),
        input.perGroup(),
        input.travelerProfile());
  }

  /** 보낼 근거. 후보 이름이 나온 근거를 먼저 넣고, 남는 자리를 번호 순으로 채운다({@value #MAX_EVIDENCE}건까지). 결과는 번호 순이다. */
  private static List<AiEvidence> evidenceToSend(Input input) {
    Map<Integer, AiEvidence> byNo = new LinkedHashMap<>();
    input.evidence().forEach(e -> byNo.put(e.no(), e));
    Set<Integer> chosen = new TreeSet<>();
    for (Pool pool : input.pools()) {
      for (RankedPlace r : pool.places()) {
        for (Integer no : r.evidenceNos()) {
          if (chosen.size() < MAX_EVIDENCE && byNo.containsKey(no)) {
            chosen.add(no);
          }
        }
      }
    }
    for (Integer no : byNo.keySet()) {
      if (chosen.size() >= MAX_EVIDENCE) {
        break;
      }
      chosen.add(no);
    }
    return chosen.stream().map(byNo::get).toList();
  }

  /**
   * 실제로 쓸 수정 요청: 공백을 정리하고 빈 것을 뺀 뒤, 최근 {@value #MAX_REVISIONS}개 중 번호를 붙여 이은 글이 {@value
   * #MAX_REVISION_LENGTH}자 안에 드는 만큼(오래된 것부터 뺀다). 저장하고 화면에 "적용한 수정 요청"으로 보여 주는 목록과 LLM에 보내는 글이 같은
   * 목록에서 나온다.
   */
  static List<String> appliedRevisions(List<String> revisions) {
    List<String> lines = new ArrayList<>();
    if (revisions != null) {
      for (String revision : revisions) {
        String value = normalize(revision);
        if (!value.isEmpty()) {
          lines.add(value);
        }
      }
    }
    while (lines.size() > MAX_REVISIONS) {
      lines.removeFirst();
    }
    while (!lines.isEmpty() && numbered(lines).length() > MAX_REVISION_LENGTH) {
      lines.removeFirst();
    }
    return List.copyOf(lines);
  }

  /** "1. 조용한 곳 위주로\n2. 라멘집도 넣어 줘". 없으면 {@code null}. */
  static String revisionText(List<String> revisions) {
    List<String> lines = appliedRevisions(revisions);
    return lines.isEmpty() ? null : numbered(lines);
  }

  private static String numbered(List<String> lines) {
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) {
      if (i > 0) {
        text.append('\n');
      }
      text.append(i + 1).append(". ").append(lines.get(i));
    }
    return text.toString();
  }

  /**
   * agent 결과를 다시 거른다(agent의 {@code keep_valid}와 같은 규칙). 순서는 받은 그대로다.
   *
   * @param candidates 묶음 key → (후보 key → 후보). 보낸 그대로.
   * @param sentEvidence 보낸 근거 번호.
   */
  static Selected validate(
      PlaceClientResDTO.Selection response,
      Map<String, Map<String, RankedPlace>> candidates,
      Set<Integer> sentEvidence,
      int perGroup) {
    List<String> phrases = new ArrayList<>();
    for (String phrase : nullToEmpty(response.phrases())) {
      String value = clip(phrase, MAX_PHRASE_LENGTH);
      if (!value.isEmpty() && !phrases.contains(value)) {
        phrases.add(value);
      }
      if (phrases.size() == MAX_PHRASES) {
        break;
      }
    }
    Set<String> picked = new HashSet<>();
    Map<String, Integer> perGroupCount = new HashMap<>();
    List<Pick> picks = new ArrayList<>();
    for (PlaceClientResDTO.SelectionPick pick : nullToEmpty(response.picks())) {
      if (pick == null || pick.key() == null || pick.group() == null) {
        continue;
      }
      String key = pick.key().strip();
      String group = pick.group().strip();
      RankedPlace place = candidates.getOrDefault(group, Map.of()).get(key);
      if (place == null
          || picked.contains(key)
          || perGroupCount.getOrDefault(group, 0) >= perGroup) {
        continue;
      }
      picked.add(key);
      perGroupCount.merge(group, 1, Integer::sum);
      String fit = clip(pick.fitPhrase(), MAX_PHRASE_LENGTH);
      Set<Integer> evidence = new TreeSet<>();
      for (Integer no : nullToEmpty(pick.evidence())) {
        if (no != null && sentEvidence.contains(no)) {
          evidence.add(no);
        }
      }
      picks.add(
          new Pick(
              group,
              place,
              blankToNull(clip(pick.nameKo(), MAX_NAME_LENGTH)),
              blankToNull(clip(pick.kind(), MAX_KIND_LENGTH)),
              blankToNull(clip(pick.reason(), MAX_REASON_LENGTH)),
              phrases.contains(fit) ? fit : null,
              List.copyOf(evidence)));
    }
    return new Selected(
        List.copyOf(phrases),
        blankToNull(clip(response.areaKo(), MAX_AREA_LENGTH)),
        List.copyOf(picks),
        response.llmCalled(),
        response.promptTokens(),
        response.outputTokens());
  }

  /** 공백을 하나로 줄이고 앞뒤를 자른 뒤 {@code limit}자까지 남긴다. {@code null}이면 빈 문자열. */
  static String clip(String text, int limit) {
    String value = normalize(text);
    return value.length() <= limit ? value : value.substring(0, limit).strip();
  }

  /** 공백을 하나로 줄이고 NUL(U+0000)을 뺀다(저장할 수 없는 글자). */
  private static String normalize(String text) {
    return text == null
        ? ""
        : String.join(" ", text.replace("\u0000", "").strip().split("\\s+")).strip();
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }

  private static <T> List<T> nullToEmpty(List<T> list) {
    return list == null ? List.of() : list;
  }

  /** 묶음 key → (후보 key → 후보). */
  static Map<String, Map<String, RankedPlace>> candidates(
      List<Pool> pools, Map<Long, String> keys) {
    Map<String, Map<String, RankedPlace>> candidates = new LinkedHashMap<>();
    for (Pool pool : pools) {
      Map<String, RankedPlace> byKey = new LinkedHashMap<>();
      pool.places().forEach(r -> byKey.put(keys.get(r.place().id()), r));
      candidates.put(pool.key(), byKey);
    }
    return candidates;
  }
}
