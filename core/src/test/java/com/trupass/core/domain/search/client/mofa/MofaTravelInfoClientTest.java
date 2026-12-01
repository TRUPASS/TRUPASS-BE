package com.trupass.core.domain.search.client.mofa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 외교부 여행경보 · 입국허가요건 요청과 응답 읽기. 실제로 부르지 않는다.
 *
 * <p>픽스처(fixtures/mofa/)는 이름 끝으로 출처를 밝힌다. {@code _official}은 공공데이터포털 문서 예시 그대로(따옴표와 닫는 괄호만 고침)이고,
 * GH 두 예시는 225줄 목록에서 한 줄만 뗀 것이라 {@code totalCount}와 {@code numOfRows}를 한 쪽 기준으로 바꿨다. {@code
 * _derived}는 2026-11-24 화면 값을 문서의 칸 배치에 옮긴 것(받은 응답이 아니다), {@code _synthetic}은 테스트용으로 지은 것이다.
 */
class MofaTravelInfoClientTest {
  private static final String KEY = "ab+c/d==";
  private static final String BASE = "https://mofa.test/1262000";
  private static final String ENCODED_KEY = "ab%2Bc%2Fd%3D%3D";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final List<String> uris = new ArrayList<>();

  private MofaTravelInfoClient client(String key) {
    return new MofaTravelInfoClient(builder.build(), key);
  }

  @Test
  void 키가_비어_있으면_부르지_않는다() {
    assertThat(client("").configured()).isFalse();
    assertThat(client("   ").configured()).isFalse();
    assertThat(client(null).configured()).isFalse();

    server.verify();
    assertThat(uris).isEmpty();
  }

  @Test
  void 키는_한_번만_엄격하게_인코딩해_보낸다() {
    respond("fixtures/mofa/empty_flat_synthetic.json");

    assertThat(client(KEY).configured()).isTrue();
    assertThat(client(KEY).advisories()).isEmpty();

    server.verify();
    assertThat(uris).hasSize(1);
    assertThat(uris.getFirst())
        .isEqualTo(
            BASE
                + "/TravelAlarmService2/getTravelAlarmList2?ServiceKey="
                + ENCODED_KEY
                + "&returnType=JSON&numOfRows=300&pageNo=1")
        .doesNotContain("%25");
  }

  @Test
  void 인코딩된_키는_풀어서_한_번만_다시_인코딩한다() {
    respond("fixtures/mofa/empty_flat_synthetic.json");

    client("  " + ENCODED_KEY + " ").advisories();

    server.verify();
    assertThat(uris.getFirst()).contains("ServiceKey=" + ENCODED_KEY + "&").doesNotContain("%25");
    assertThat(MofaTravelInfoClient.decodedKey(ENCODED_KEY)).isEqualTo(KEY);
    assertThat(MofaTravelInfoClient.decodedKey(" " + KEY + " ")).isEqualTo(KEY);
    assertThat(MofaTravelInfoClient.decodedKey("ab%2")).isEqualTo("ab%2");
    assertThat(MofaTravelInfoClient.decodedKey("ab%zz")).isEqualTo("ab%zz");
  }

  @Test
  void 비자_표는_소문자_serviceKey로_보낸다() {
    respond("fixtures/mofa/visa_jp_th_us_cn_synthetic.json");

    List<TravelInfoClientResDTO.VisaRow> rows = client(KEY).entryVisas();

    server.verify();
    assertThat(uris.getFirst())
        .isEqualTo(
            BASE
                + "/EntranceVisaService2/getEntranceVisaList2?serviceKey="
                + ENCODED_KEY
                + "&returnType=JSON&numOfRows=300&pageNo=1");
    assertThat(rows)
        .containsExactly(
            new TravelInfoClientResDTO.VisaRow("392", "JP", "일본", "90일", ""),
            new TravelInfoClientResDTO.VisaRow("764", "TH", "태국", "90일", ""),
            new TravelInfoClientResDTO.VisaRow(
                "840", "US", "미합중국", "90일(ESTA)", "전자여행허가(ESTA) 사전 신청 필요"),
            new TravelInfoClientResDTO.VisaRow("156", "CN", "중국", "X", ""));
  }

  @Test
  void 공식_예시의_두_봉투를_모두_읽는다() {
    respond("fixtures/mofa/advisory_gh_flat_official.json");
    respond("fixtures/mofa/advisory_th_wrapped_derived.json");
    respond("fixtures/mofa/visa_gh_official.json");

    List<TravelInfoClientResDTO.AdvisoryRow> flat = client(KEY).advisories();
    List<TravelInfoClientResDTO.AdvisoryRow> wrapped = client(KEY).advisories();
    List<TravelInfoClientResDTO.VisaRow> visa = client(KEY).entryVisas();

    server.verify();
    assertThat(flat).containsExactly(new TravelInfoClientResDTO.AdvisoryRow("GH", "가나", 0, "", ""));
    assertThat(wrapped)
        .extracting(TravelInfoClientResDTO.AdvisoryRow::level)
        .containsExactly(3, 2, 1);
    assertThat(wrapped.getLast())
        .isEqualTo(
            new TravelInfoClientResDTO.AdvisoryRow(
                "TH", "태국", 1, "일부", "2.3단계 및 특별여행주의보 발령 지역을 제외한 지역"));
    assertThat(visa)
        .containsExactly(
            new TravelInfoClientResDTO.VisaRow("", "GA", "가나", "90일", "단수여권 및 여행증명서 소지자는 사증필요 …"));
  }

  @Test
  void item이_하나면_목록으로_읽는다() {
    respond("fixtures/mofa/advisory_gh_single_item_derived.json");

    assertThat(client(KEY).advisories())
        .containsExactly(new TravelInfoClientResDTO.AdvisoryRow("GH", "가나", 2, "전체", "전 지역"));
  }

  @Test
  void 빈_응답은_빈_목록이다() {
    respond("fixtures/mofa/empty_flat_synthetic.json");
    respond("fixtures/mofa/empty_items_string_synthetic.json");
    respond("fixtures/mofa/empty_item_array_synthetic.json");

    MofaTravelInfoClient client = client(KEY);
    assertThat(client.advisories()).isEmpty();
    assertThat(client.advisories()).isEmpty();
    assertThat(client.entryVisas()).isEmpty();
    server.verify();
  }

  @Test
  void HTML_엔티티를_푼다() {
    respond("fixtures/mofa/advisory_ru_entity_derived.json");

    TravelInfoClientResDTO.AdvisoryRow row = client(KEY).advisories().getFirst();

    assertThat(row.level()).isEqualTo(4);
    assertThat(row.remark()).contains("로스토프·벨고로드·보로네시·브랸스크").doesNotContain("&middot;");
  }

  @Test
  void totalCount까지_여러_쪽을_읽는다() {
    respond("fixtures/mofa/advisory_page1_of2_synthetic.json");
    respond("fixtures/mofa/advisory_page2_of2_synthetic.json");

    List<TravelInfoClientResDTO.AdvisoryRow> rows = client(KEY).advisories();

    server.verify();
    assertThat(rows)
        .extracting(TravelInfoClientResDTO.AdvisoryRow::countryCode)
        .containsExactly("JP", "VN", "GH");
    assertThat(uris.get(0)).endsWith("pageNo=1");
    assertThat(uris.get(1)).endsWith("pageNo=2");
  }

  @Test
  void totalCount보다_적게_오면_실패한다() {
    respond("fixtures/mofa/advisory_page1_of2_synthetic.json");
    respond("fixtures/mofa/empty_flat_synthetic.json");

    assertThatThrownBy(() -> client(KEY).advisories())
        .isInstanceOf(TravelInfoClient.Unavailable.class)
        .hasMessage("incomplete 2/3");
  }

  @Test
  void 게이트웨이_XML_오류는_코드와_함께_실패한다() {
    server
        .expect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                fixture("fixtures/mofa/gateway_error_30_official.xml"), MediaType.TEXT_XML));
    server
        .expect(method(HttpMethod.GET))
        .andRespond(
            withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.TEXT_XML)
                .body(fixture("fixtures/mofa/gateway_error_30_official.xml")));

    assertThatThrownBy(() -> client(KEY).advisories())
        .isInstanceOf(TravelInfoClient.Unavailable.class)
        .hasMessage("gateway 30 SERVICE_KEY_IS_NOT_REGISTERED_ERROR");
    assertThatThrownBy(() -> client(KEY).entryVisas())
        .isInstanceOf(TravelInfoClient.Unavailable.class)
        .hasMessage("gateway 30 SERVICE_KEY_IS_NOT_REGISTERED_ERROR");
  }

  @Test
  void 공급자_오류_코드는_실패한다() {
    respond("fixtures/mofa/provider_error_synthetic.json");

    assertThatThrownBy(() -> client(KEY).advisories())
        .isInstanceOf(TravelInfoClient.Unavailable.class)
        .hasMessage("provider -2");
  }

  @Test
  void HTTP_오류와_연결_실패는_원인_없이_실패하고_메시지에_키가_없다() {
    server.expect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
    server.expect(method(HttpMethod.GET)).andRespond(withException(new SocketTimeoutException()));
    server
        .expect(method(HttpMethod.GET))
        .andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

    TravelInfoClient.Unavailable http =
        catchThrowableOfType(TravelInfoClient.Unavailable.class, () -> client(KEY).advisories());
    TravelInfoClient.Unavailable timeout =
        catchThrowableOfType(TravelInfoClient.Unavailable.class, () -> client(KEY).entryVisas());
    TravelInfoClient.Unavailable unreadable =
        catchThrowableOfType(TravelInfoClient.Unavailable.class, () -> client(KEY).advisories());

    assertThat(http).hasMessage("http 503").hasNoCause();
    assertThat(timeout).hasMessage("unreachable SocketTimeoutException").hasNoCause();
    assertThat(unreadable).hasMessage("unreadable response").hasNoCause();
    for (TravelInfoClient.Unavailable e : List.of(http, timeout, unreadable)) {
      assertThat(e.getMessage())
          .doesNotContain("ab+c")
          .doesNotContain("ab%2B")
          .doesNotContain("ServiceKey");
      assertThat(e.getStackTrace()).isEmpty();
    }
  }

  private void respond(String path) {
    server
        .expect(method(HttpMethod.GET))
        .andExpect(request -> uris.add(request.getURI().toString()))
        .andRespond(withSuccess(fixture(path), MediaType.APPLICATION_JSON));
  }

  private static String fixture(String path) {
    try {
      return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
