package com.trupass.core.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

/** 설정 값이 실제로 묶이는 방식(환경 변수를 비워 두면 빈 값)대로 CORS 허용 주소를 본다. */
class CorsConfigTest {
  private static final String LOCAL_FE = "http://localhost:5173";
  private static final String PROD_FE = "https://www.trupass.online";

  @Test
  void 아무_값도_없으면_로컬_FE를_연다() {
    CorsConfiguration cors = cors(Map.of());

    assertThat(cors.checkOrigin(LOCAL_FE)).isEqualTo(LOCAL_FE);
  }

  @Test
  void local_프로필은_env가_allowed_origins를_비워도_로컬_FE를_연다() {
    // .env.example 그대로 TRUPASS_CORS_ALLOWED_ORIGINS= 를 넣고 local로 띄운 경우
    CorsConfiguration cors =
        cors(Map.of("trupass.cors.allowed-origins", "", "trupass.cors.local-origins", LOCAL_FE));

    assertThat(cors.checkOrigin(LOCAL_FE)).isEqualTo(LOCAL_FE);
    assertThat(cors.getAllowedOrigins()).containsExactly(LOCAL_FE);
  }

  @Test
  void local_프로필은_env에_운영_주소만_있어도_로컬_FE와_운영_FE를_함께_연다() {
    CorsConfiguration cors =
        cors(
            Map.of(
                "trupass.cors.allowed-origins",
                "https://trupass.online," + PROD_FE,
                "trupass.cors.local-origins",
                LOCAL_FE));

    assertThat(cors.checkOrigin(LOCAL_FE)).isEqualTo(LOCAL_FE);
    assertThat(cors.checkOrigin(PROD_FE)).isEqualTo(PROD_FE);
  }

  @Test
  void 운영은_local_origins가_없어서_로컬_FE를_열지_않는다() {
    CorsConfiguration cors = cors(Map.of("trupass.cors.allowed-origins", PROD_FE));

    assertThat(cors.checkOrigin(PROD_FE)).isEqualTo(PROD_FE);
    assertThat(cors.checkOrigin(LOCAL_FE)).isNull();
  }

  private static CorsConfiguration cors(Map<String, String> values) {
    TrupassProperties properties =
        new Binder(new MapConfigurationPropertySource(values))
            .bindOrCreate("trupass", TrupassProperties.class);
    return new CorsConfig()
        .corsConfigurationSource(properties)
        .getCorsConfiguration(new MockHttpServletRequest("OPTIONS", "/auth/refresh"));
  }
}
