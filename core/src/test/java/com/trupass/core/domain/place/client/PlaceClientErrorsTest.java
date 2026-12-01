package com.trupass.core.domain.place.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.exception.PlaceErrorCode;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

class PlaceClientErrorsTest {

  @Test
  void 원인이_시간_초과일_때만_시간_초과_코드로_바꾼다() {
    var timeout =
        new ResourceAccessException("I/O error", new HttpTimeoutException("request timed out"));
    var refused = new ResourceAccessException("I/O error", new ConnectException("refused"));
    var readTimeoutInBody =
        new RestClientException(
            "Error while extracting response", new HttpTimeoutException("read"));

    assertThat(
            PlaceClientErrors.toException(timeout, PlaceErrorCode.WEB_SEARCH_FAILED).getErrorCode())
        .isEqualTo(PlaceErrorCode.SEARCH_TIMEOUT);
    assertThat(
            PlaceClientErrors.toException(refused, PlaceErrorCode.WEB_SEARCH_FAILED).getErrorCode())
        .isEqualTo(PlaceErrorCode.WEB_SEARCH_FAILED);
    assertThat(
            PlaceClientErrors.toException(readTimeoutInBody, PlaceErrorCode.REVIEW_SEARCH_FAILED)
                .getErrorCode())
        .isEqualTo(PlaceErrorCode.SEARCH_TIMEOUT);
  }
}
