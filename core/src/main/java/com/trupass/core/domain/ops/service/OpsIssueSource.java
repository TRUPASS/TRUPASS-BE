package com.trupass.core.domain.ops.service;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/** 확인이 필요한 일을 아는 도메인이 구현한다. ops는 다른 도메인을 모른다. */
public interface OpsIssueSource {

  /** 한 번에 읽는 수. */
  int PAGE_SIZE = 500;

  /**
   * 지금 열려 있는 일 모두. 이미 알린 일도 넣는다. 몇 개만 주면 풀리지 않은 채 쌓인 일이 나머지를 가려, 가려진 일은 끝내 알리지 못한다.
   *
   * <p>엔티티로 읽으면 이 버전이 모르는 enum 값이 적힌 행 하나 때문에 그 묶음을 모두 읽지 못한다. 그럴 수 있는 도메인은 알림에 쓰는 칸만 글자로 읽는다.
   */
  Stream<OpsIssue> open();

  /**
   * 번호 순으로 {@link #PAGE_SIZE}개씩 끝까지 읽는다. 읽는 사이 앞 번호에 생긴 일은 다음 차례에 나온다.
   *
   * @param page 그 번호보다 뒤의 것을 번호 순으로 {@link #PAGE_SIZE}개까지 준다
   */
  static <T> Stream<T> readAll(Function<Long, List<T>> page, Function<T, Long> id) {
    return Stream.iterate(
            page.apply(0L),
            rows -> !rows.isEmpty(),
            rows -> rows.size() < PAGE_SIZE ? List.<T>of() : page.apply(id.apply(rows.getLast())))
        .flatMap(List::stream);
  }
}
