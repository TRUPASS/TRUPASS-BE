package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.service.MandateSigningRequestStore.SigningRequest;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.PasskeyTestProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class MandateSigningRequestStoreTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final SigningRequest REQUEST =
      new SigningRequest(
          "msr_test",
          "session-a",
          3L,
          Instant.parse("2026-11-10T05:07:00Z"),
          "{\"type\":\"trupass.mandate.v1\"}",
          new MandateDocument(
              "김여행",
              "user@example.com",
              "한울카드",
              "4821",
              2_000_000L,
              5_000_000L,
              List.of(AllowedItem.FLIGHT, AllowedItem.STAY),
              LocalDate.parse("2026-11-10"),
              LocalDate.parse("2027-11-09"),
              ApprovalMode.AUTO_WITHIN_LIMIT),
          TermType.ONE_YEAR);

  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final MandateSigningRequestStore store;

  MandateSigningRequestStoreTest() {
    given(redis.opsForValue()).willReturn(values);
    store = new MandateSigningRequestStore(redis, PasskeyTestProperties.properties());
  }

  @Test
  void 사용자별_키에_패스키_challenge_수명만큼_두고_꺼내면서_지운다() {
    store.save(7L, REQUEST);

    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values).set(eq("mandate:signing:7"), value.capture(), eq(Duration.ofMinutes(5)));
    given(values.getAndDelete("mandate:signing:7")).willReturn(value.getValue());
    assertThat(store.take(7L)).contains(REQUEST);
    assertThat(store.take(8L)).isEmpty();
  }

  @Test
  void 해석할_수_없는_기록은_없는_것으로_본다() {
    given(values.getAndDelete("mandate:signing:7")).willReturn("{깨진 값");

    assertThat(store.take(7L)).isEmpty();
  }

  @Test
  void 유효기간_종류가_없는_이전_형식_기록은_없는_것으로_본다() {
    store.save(7L, REQUEST);
    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values).set(eq("mandate:signing:7"), value.capture(), any(Duration.class));
    ObjectNode legacy = (ObjectNode) MAPPER.readTree(value.getValue());
    legacy.remove("termType");
    given(values.getAndDelete("mandate:signing:7")).willReturn(MAPPER.writeValueAsString(legacy));

    assertThat(store.take(7L)).isEmpty();
  }

  @Test
  void Redis가_실패하면_통과시키지_않는다() {
    willThrow(new RedisConnectionFailureException("down"))
        .given(values)
        .set(anyString(), anyString(), any(Duration.class));
    given(values.getAndDelete(anyString())).willThrow(new RedisConnectionFailureException("down"));

    assertThatThrownBy(() -> store.save(7L, REQUEST))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(MandateErrorCode.SIGNING_STORE_UNAVAILABLE);
    assertThatThrownBy(() -> store.take(7L))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(MandateErrorCode.SIGNING_STORE_UNAVAILABLE);
  }
}
