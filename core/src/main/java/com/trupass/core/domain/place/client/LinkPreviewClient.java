package com.trupass.core.domain.place.client;

import java.util.Optional;

/**
 * 링크 미리보기 이미지. 메신저가 링크에 썸네일을 붙이는 것과 같은 방식으로, 원문 페이지가 공유용으로 지정한 대표 이미지({@code og:image} 등)를 읽는다.
 *
 * <p>이미지는 내려받지 않고 주소만 돌려준다. 화면은 원본 주소를 작게 불러오고 원문으로 연결한다.
 */
public interface LinkPreviewClient {

  /** 대표 이미지 주소. 못 찾거나 실패하면 빈 값이다(예외를 던지지 않는다). */
  Optional<String> imageOf(String pageUrl);
}
