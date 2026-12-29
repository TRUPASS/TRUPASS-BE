package com.trupass.core.global.config;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code trupass.*} 설정. 환경 변수로도 덮어쓸 수 있다(예: {@code TRUPASS_CLIENTS_MERCHANT=supplier}). client 값은
 * enum이라 오타가 있으면 애플리케이션이 뜨지 않는다.
 */
@ConfigurationProperties("trupass")
public record TrupassProperties(
    @DefaultValue Clients clients,
    @DefaultValue Services services,
    @DefaultValue Http http,
    @DefaultValue Cors cors,
    @DefaultValue Audit audit,
    @DefaultValue Auth auth,
    @DefaultValue Search search,
    @DefaultValue Places places,
    @DefaultValue Payment payment,
    @DefaultValue Crypto crypto,
    @DefaultValue Passkey passkey,
    @DefaultValue Documents documents,
    @DefaultValue Supplier supplier,
    @DefaultValue Ops ops,
    @DefaultValue AutoPayment autoPayment) {

  /** 외부 연동 구현체 선택. {@link ClientConfig}가 이 값을 보고 구현체를 하나 고른다. */
  public record Clients(
      @DefaultValue("mock") MerchantClientType merchant,
      @DefaultValue("mock") PaymentClientType payment,
      @DefaultValue("localfile") AuditClientType audit,
      @DefaultValue("duffel") FlightSearchClientType flightSearch,
      @DefaultValue("liteapi") StaySearchClientType staySearch,
      @DefaultValue("mock") PlaceWebSearchClientType placeWebSearch,
      @DefaultValue("mock") ReviewLinkClientType reviewLink,
      @DefaultValue("agent") PlaceSelectionClientType placeSelection,
      @DefaultValue("mock") MailClientType mail) {}

  /** 예약 · 결제를 맡기는 판매자. supplier는 항공을 Duffel, 숙소를 LiteAPI(둘 다 테스트 환경)에 맡긴다. */
  public enum MerchantClientType {
    MOCK,
    SUPPLIER
  }

  /**
   * AI 자동 결제. 검색이 끝나면 조합을 메일로 알리고 3분 뒤 등록된 카드로 결제한다.
   *
   * @param enabled 끄면 새로 켤 수 없고 기다리던 자동 결제도 결제하지 않는다
   * @param userIds 이 회원에게만 연다. 비어 있으면 모두에게 연다. 처음 켤 때 팀 계정으로 먼저 확인하는 데 쓴다
   * @param mailRequired true면 메일이 실제로 나갈 때(clients.mail=ses)만 연다. local 프로필에서만 끈다
   */
  public record AutoPayment(
      @DefaultValue("false") boolean enabled,
      @DefaultValue Set<Long> userIds,
      @DefaultValue("true") boolean mailRequired) {}

  /**
   * 실제 공급사 예약({@code trupass.clients.merchant=supplier}일 때만 쓴다). 키는 검색과 같은 것을 쓴다.
   *
   * @param contactEmail 항공사 · 호텔이 일정 변경을 알릴 Trupass 메일
   * @param contactPhone 국제 형식(E.164) 전화번호
   * @param readTimeout 조회 · 견적
   * @param bookingTimeout 예약 · 결제 · 취소. Duffel은 130초 이상을 권한다
   * @param liteapiBookingBaseUrl 숙소 예약 주소. 검색 주소와 다르다
   */
  public record Supplier(
      @DefaultValue("") String contactEmail,
      @DefaultValue("") String contactPhone,
      @DefaultValue("30s") Duration readTimeout,
      @DefaultValue("130s") Duration bookingTimeout,
      @DefaultValue("https://book.liteapi.travel/v3.0") String liteapiBookingBaseUrl) {}

  public enum PaymentClientType {
    MOCK,
    TOSS
  }

  public enum AuditClientType {
    LOCALFILE,
    S3
  }

  /** 예약 확정 메일 발송. mock은 보내지 않는다. */
  public enum MailClientType {
    MOCK,
    SES
  }

  /** 항공 검색 소스. 소스를 바꿀 때 구현체와 이 값을 하나 더한다. */
  public enum FlightSearchClientType {
    DUFFEL
  }

  /** 숙소 검색 소스. */
  public enum StaySearchClientType {
    LITEAPI
  }

  /** 장소 추천의 웹 근거 검색 엔진. mock은 근거 없이(빈 목록) 장소 데이터만으로 고른다. */
  public enum PlaceWebSearchClientType {
    MOCK,
    SEARXNG,
    TAVILY,
    EXA
  }

  /** 장소 추천 화면의 표시 전용 후기 검색. */
  public enum ReviewLinkClientType {
    MOCK,
    KAKAO
  }

  /** 장소 추천의 LLM 선정. mock은 LLM을 부르지 않고 규칙 순위로 고른다. */
  public enum PlaceSelectionClientType {
    AGENT,
    MOCK
  }

  /**
   * 내부 서비스 주소. {@code agentInternalApiKey}는 agent가 {@code X-Internal-API-Key} 헤더로 확인하는 공유 키다(agent의
   * {@code INTERNAL_API_KEY}와 같은 값). AI 호출은 공통 read-timeout(5초)보다 오래 걸려서 따로 둔다.
   *
   * @param internalApiKeyRequired agent가 core의 {@code /internal/**}을 부를 때도 같은 키를 요구하는지. local만 끈다
   */
  public record Services(
      @DefaultValue("http://localhost:9001") String mockMerchantBaseUrl,
      @DefaultValue("http://localhost:8001") String agentBaseUrl,
      @DefaultValue("") String agentInternalApiKey,
      @DefaultValue("30s") Duration agentReadTimeout,
      @DefaultValue("true") boolean internalApiKeyRequired) {}

  /**
   * 운영 알림.
   *
   * @param webhookUrl Slack 수신 웹훅 주소. Discord면 끝에 {@code /slack}을 붙인다. 비어 있으면 알리지 않는다. 주소 자체가 비밀이라
   *     로그에 남기지 않는다
   */
  public record Ops(@DefaultValue("") String webhookUrl) {
    @Override
    public String toString() {
      return "Ops[webhookUrl=" + (webhookUrl.isBlank() ? "" : "***") + "]";
    }
  }

  /** 외부 HTTP 호출 공통 타임아웃. */
  public record Http(
      @DefaultValue("2s") Duration connectTimeout, @DefaultValue("5s") Duration readTimeout) {}

  /**
   * FE 주소. 둘을 합쳐서 연다.
   *
   * @param allowedOrigins 운영 FE 주소({@code TRUPASS_CORS_ALLOWED_ORIGINS}). 환경 변수가 있으면 설정 파일 값을 통째로
   *     덮는다.
   * @param localOrigins local 프로필에서만 채운다. 이름이 달라서 {@code .env}의 {@code
   *     TRUPASS_CORS_ALLOWED_ORIGINS}가 비어 있거나 운영 주소만 있어도 로컬 FE(5173)가 막히지 않는다.
   */
  public record Cors(
      @DefaultValue("http://localhost:5173") List<String> allowedOrigins,
      @DefaultValue List<String> localOrigins) {

    /** 두 목록을 합친다. 빈 값(환경 변수를 비워 둔 경우)은 뺀다. */
    public List<String> origins() {
      return Stream.concat(allowedOrigins.stream(), localOrigins.stream())
          .filter(origin -> origin != null && !origin.isBlank())
          .map(String::trim)
          .distinct()
          .toList();
    }
  }

  /**
   * 감사 보관소.
   *
   * @param localDir {@code trupass.clients.audit=localfile}일 때 JSON Lines 파일을 두는 폴더
   * @param s3 {@code trupass.clients.audit=s3}일 때 쓰는 버킷
   */
  public record Audit(@DefaultValue("./data/audit") Path localDir, @DefaultValue S3 s3) {

    /**
     * S3 Object Lock 버킷. 버킷은 Object Lock과 기본 보존(Governance)을 켜고 만든다. 자격 증명은 AWS SDK 기본 순서(환경 변수 →
     * 프로필 → EC2 IAM 역할)로 찾는다.
     *
     * @param bucket 버킷 이름. {@code s3}를 골랐는데 비어 있으면 애플리케이션이 뜨지 않는다
     * @param region 버킷 리전
     */
    public record S3(String bucket, @DefaultValue("ap-northeast-2") String region) {}
  }

  /**
   * 여행 문서(영수증 · 확정서 PDF)와 예약 확정 메일.
   *
   * @param testNotice 문서 · 메일 · 캘린더 파일 · 공유한 일정에 "실제 결제 · 예약이 아니다"를 적는다. 판매자와 결제가 모두 실제로 바뀌기 전에는 끄지
   *     않는다
   * @param appUrl FE 주소(끝 슬래시 없이). 메일에 내 여행 링크를 넣는다. 비어 있으면 링크를 넣지 않는다
   */
  public record Documents(
      @DefaultValue("true") boolean testNotice,
      @DefaultValue("") String appUrl,
      @DefaultValue Mail mail) {

    /**
     * {@code trupass.clients.mail=ses}일 때 쓴다. 자격 증명은 AWS SDK 기본 순서(환경 변수 → 프로필 → EC2 IAM 역할)로 찾는다.
     *
     * @param from 보내는 주소. SES에서 확인한 도메인이어야 한다. {@code ses}를 골랐는데 비어 있으면 애플리케이션이 뜨지 않는다
     * @param region SES 리전
     */
    public record Mail(
        @DefaultValue("") String from, @DefaultValue("ap-northeast-2") String region) {}
  }

  /**
   * 항공·숙소 검색. 키가 비어 있어도 애플리케이션은 뜨고, 검색을 부를 때 실패한다. Duffel·LiteAPI는 테스트·샌드박스 키만 받는다(Duffel {@code
   * duffel_test_}, LiteAPI {@code sand_}). Ignav·SerpApi는 실제 키라 운영에서만 켜고, 키가 비어 있으면 켜도 빠진다.
   *
   * @param krwRates 통화별 1단위의 원화 값(예: {@code USD: 1400}). 실시간 환율을 못 받을 때 쓰는 고정 환율이자 실시간 환율의 ±20% 검사
   *     기준이다.
   * @param dailyLimit 한 사용자가 하루(한국 시간)에 시작할 수 있는 검색 수. 외부 API·AI 호출 비용을 막는다. 0 이하면 제한하지 않는다.
   * @param kiwi Duffel과 함께 부르는 항공 공급사. 기본은 꺼짐.
   * @param myrealtrip Duffel·LiteAPI와 함께 부르는 항공·숙소 공급사. 기본은 꺼짐.
   * @param ignav 실제 운임을 주는 유료 항공 공급사. 기본은 꺼짐이고 운영에서만 켠다.
   * @param serpapi Google Hotels(SerpApi) 유료 숙소 공급사. 기본은 꺼짐이고 운영에서만 켠다.
   * @param fx 외화 요금을 원화로 바꿀 실시간 환율. 꺼지면 고정 환율만 쓴다.
   * @param mofa 목적지 배지에 쓰는 외교부 공공데이터(여행경보·무비자). 키가 비어 있으면 부르지 않는다.
   * @param googlePlaces 좌표가 없는 숙소 위치를 찾는 Google Places 검색(유료). 키가 비어 있으면 부르지 않는다.
   * @param providerCachePurgeInterval 유료 공급사 응답 캐시({@code search_provider_responses}) 정리 주기. 서버가 뜬
   *     뒤 1분에 처음 돌고 그 뒤 이 주기마다 돈다. Google Places는 다음 실행 전에 유효기간이 끝날 행까지 미리 지우므로({@code 지금 -
   *     (cache-ttl - 주기)}), 제때 돌면 좌표가 {@code cache-ttl}을 넘겨 남지 않고 아직 유효한 좌표가 최대 한 주기 일찍 사라진다. 나머지
   *     공급사는 이미 만료된 행만 지운다. 서버가 꺼져 있거나 1분을 못 버티고 다시 뜨면 저장할 때의 정리만 남는다. 0 이하거나 Google Places {@code
   *     cache-ttl}보다 길면 서버가 뜨지 않는다(길이 검사는 {@code SearchProviderResponseCleaner} 생성자가 하고, 값은 그
   *     {@code @Scheduled}가 같은 키로 읽는다).
   */
  public record Search(
      @DefaultValue Duffel duffel,
      @DefaultValue LiteApi liteapi,
      @DefaultValue("20s") Duration readTimeout,
      Map<String, BigDecimal> krwRates,
      @DefaultValue("30") int dailyLimit,
      @DefaultValue Kiwi kiwi,
      @DefaultValue MyRealTrip myrealtrip,
      @DefaultValue Ignav ignav,
      @DefaultValue SerpApi serpapi,
      @DefaultValue Fx fx,
      @DefaultValue Mofa mofa,
      @DefaultValue GooglePlaces googlePlaces,
      @DefaultValue("1h") Duration providerCachePurgeInterval) {

    public Search {
      krwRates = krwRates == null ? Map.of() : Map.copyOf(krwRates);
      if (providerCachePurgeInterval == null
          || providerCachePurgeInterval.isZero()
          || providerCachePurgeInterval.isNegative()) {
        throw new IllegalArgumentException(
            "trupass.search.provider-cache-purge-interval must be positive");
      }
    }
  }

  public record Duffel(
      @DefaultValue("https://api.duffel.com") String baseUrl,
      @DefaultValue("") String accessToken) {}

  public record LiteApi(
      @DefaultValue("https://api.liteapi.travel/v3.0") String baseUrl,
      @DefaultValue("") String apiKey) {}

  /**
   * Kiwi.com 항공 검색 MCP 서버. 키 없이 쓸 수 있지만 약관상 서면 허가 없이 상업적으로 쓸 수 없어서 개발·데모에서만 켠다.
   *
   * @param timeout 응답 대기 시간. 실측 p95가 8초 안팎이다.
   */
  public record Kiwi(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("https://mcp.kiwi.com") String baseUrl,
      @DefaultValue("10s") Duration timeout) {}

  /**
   * 마이리얼트립 MCP 서버(항공·숙소, 원화). 키 없이 쓸 수 있지만 약관상 서면 허가가 필요해서 개발·데모에서만 켠다.
   *
   * @param requestsPerMinute 도구 하나를 1분에 부르는 최대 횟수. 서버 한도(도구별 분당 5회)를 모든 사용자가 나눠 쓰므로 그보다 작게 둔다. 넘으면
   *     그 공급사만 건너뛴다.
   */
  public record MyRealTrip(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("https://mcp-servers.myrealtrip.com") String baseUrl,
      @DefaultValue("10s") Duration timeout,
      @DefaultValue("4") int requestsPerMinute) {}

  /**
   * Ignav 항공 운임 API(유료). 무료 1,000회는 한 번뿐이고 HTTP 200마다(결과가 비어도) 1회 차감된다.
   *
   * @param cacheTtl 같은 조건의 응답을 다시 쓰는 시간.
   * @param totalLimit 지금까지 부를 수 있는 전체 횟수. 0 이하면 부르지 않는다.
   * @param dailyLimit 하루(한국 시간)에 부를 수 있는 횟수. 0 이하면 부르지 않는다.
   */
  public record Ignav(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("https://ignav.com/api") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("20s") Duration timeout,
      @DefaultValue("6h") Duration cacheTtl,
      @DefaultValue("800") int totalLimit,
      @DefaultValue("60") int dailyLimit) {}

  /**
   * SerpApi Google Hotels 검색(유료). 무료 플랜은 월 250회·시간당 50회다.
   *
   * @param cacheTtl 같은 검색에 저장한 응답을 다시 쓰는 시간. 조건부 자동 결제가 12시간마다 다시 검색할 때 앞 회차의 가격을 보지 않게 그보다 짧다.
   * @param monthlyLimit 한 달(한국 시간)에 부를 수 있는 횟수. 0 이하면 부르지 않는다.
   * @param dailyLimit 하루에 부를 수 있는 횟수. 0 이하면 부르지 않는다.
   * @param hourlyLimit 한 시간에 부를 수 있는 횟수. 0 이하면 부르지 않는다.
   */
  public record SerpApi(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("https://serpapi.com") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("10s") Duration timeout,
      @DefaultValue("11h") Duration cacheTtl,
      @DefaultValue("200") int monthlyLimit,
      @DefaultValue("30") int dailyLimit,
      @DefaultValue("15") int hourlyLimit) {}

  /** 실시간 환율(키 없음). Frankfurter를 먼저 쓰고, 없으면 ExchangeRate-API(출처 표시 필수)를 쓴다. */
  public record Fx(
      @DefaultValue("false") boolean enabled,
      @DefaultValue("https://api.frankfurter.dev") String frankfurterBaseUrl,
      @DefaultValue("https://open.er-api.com") String erApiBaseUrl,
      @DefaultValue("3s") Duration timeout) {}

  /**
   * Google Places API(New) Text Search. 좌표가 없는 숙소(SerpApi 등)의 위치를 호텔 이름으로 찾는다. 유료라서 같은 이름은 캐시하고 한도를
   * 넘으면 부르지 않는다.
   *
   * @param apiKey Places API 키. 비어 있으면 부르지 않는다.
   * @param cacheTtl 같은 이름의 결과를 다시 쓰는 시간. Google 약관상 좌표는 30일까지 저장할 수 있다.
   * @param monthlyLimit 한 달(한국 시간)에 부를 수 있는 횟수. 0 이하면 부르지 않는다.
   * @param missTtl 위치를 못 찾은 숙소를 다시 찾지 않는 시간(서버 메모리). 지나도 유료 캐시에 남은 빈 결과·먼 좌표는 {@code cache-ttl} 동안
   *     그대로 쓰므로 Google을 다시 부르지는 않는다.
   */
  public record GooglePlaces(
      @DefaultValue("https://places.googleapis.com") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("5s") Duration timeout,
      @DefaultValue("30d") Duration cacheTtl,
      @DefaultValue("1000") int monthlyLimit,
      @DefaultValue("1h") Duration missTtl) {}

  /** 외교부 공공데이터(공공데이터포털). 일반 인증키는 Encoding·Decoding 어느 쪽이든 받는다. */
  public record Mofa(
      @DefaultValue("https://apis.data.go.kr/1262000") String baseUrl,
      @DefaultValue("") String serviceKey,
      @DefaultValue("10s") Duration timeout) {}

  /**
   * 장소 추천 검색(domain/place). 키나 주소가 비어 있어도 애플리케이션은 뜬다. 그 엔진을 부를 때만 {@code PLACE503_1}로 실패하고,
   * service는 근거·후기 없이 장소 데이터만으로 결과를 낸다.
   *
   * @param readTimeout 웹 근거·후기 검색 읽기 타임아웃.
   * @param selectionTimeout AI 장소 선정(agent) 읽기 타임아웃. 넘으면 규칙 순위로 고른다.
   * @param dailyLimit 한 사용자가 하루(한국 시간)에 요청할 수 있는 장소 추천 수. 웹 검색·AI 호출 비용을 막는다. 0 이하면 제한하지 않는다.
   * @param reviewTtl 저장한 표시 전용 후기를 다시 찾기 전까지 쓰는 시간. 검색 결과를 오래 두지 않는다.
   * @param reviewCacheTtl 후기 · 대표 사진 검색 결과와 후기 원문 대표 이미지 주소를 서버 메모리에 두고 다시 쓰는 시간(DB에 저장하지 않는다).
   *     {@code reviewTtl} 뒤 후기를 다시 찾을 때도 메모리에 남아 있으면 검색 API를 다시 부르지 않아, 화면의 후기 · 사진은 최대 {@code
   *     reviewTtl + reviewCacheTtl} 전 결과일 수 있다. 못 찾은 결과("없음")는 이 값과 상관없이 길어도 6시간만 둔다. 0 이하면 두지 않는다.
   * @param googlePhoto 이미지 검색으로 사진을 못 찾은 장소의 Google Places 사진.
   * @param googleMapInfo 추천 장소의 Google Maps 평점과 도보 경로.
   */
  public record Places(
      @DefaultValue("8s") Duration readTimeout,
      @DefaultValue("20s") Duration selectionTimeout,
      @DefaultValue("30") int dailyLimit,
      @DefaultValue("24h") Duration reviewTtl,
      @DefaultValue("48h") Duration reviewCacheTtl,
      @DefaultValue Searxng searxng,
      @DefaultValue Tavily tavily,
      @DefaultValue Exa exa,
      @DefaultValue Kakao kakao,
      @DefaultValue LinkPreview linkPreview,
      @DefaultValue GooglePhoto googlePhoto,
      @DefaultValue GoogleMapInfo googleMapInfo) {}

  /**
   * 이미지 검색으로 대표 사진을 못 찾은 추천 장소의 Google Places 사진. 키와 주소는 {@code trupass.search.google-places} 것을 같이
   * 쓰고, 키가 비어 있으면 부르지 않는다.
   *
   * <p>사진 주소를 받는 호출만 유료다(Place Details Photos). 장소 ID와 사진 목록은 ID만 받는 무료 호출이다. Google 약관상 사진 이름 ·
   * 주소는 저장하면 안 되어 DB에 쓰지 않고 서버 메모리에만 잠깐 둔다. 오래 저장하는 것은 장소 ID뿐이다.
   *
   * @param enabled false면 부르지 않는다.
   * @param monthlyLimit 한 달(한국 시간)에 사진 주소를 받을 수 있는 횟수. 0 이하면 부르지 않는다.
   * @param dailyLimit 하루(한국 시간)에 사진 주소를 받을 수 있는 횟수. 이미지 검색이 장애일 때처럼 대상이 한꺼번에 늘어도 월 한도를 하루에 다 쓰지 않게
   *     한다. 0 이하면 일 한도를 두지 않는다.
   * @param photoTtl 찾은 사진 주소를 다시 쓰는 시간(서버 메모리). 주소가 오래가지 않아 짧게 둔다.
   * @param missTtl 사진이 없는 장소를 다시 찾지 않는 시간(서버 메모리).
   * @param idTtl 찾은 장소 ID(못 찾은 결과 포함)를 다시 쓰는 시간(DB).
   * @param maxWidthPx 받을 사진의 최대 너비.
   * @param timeout 한 응답에서 사진을 기다리는 전체 기한이자 호출 하나의 읽기 타임아웃. 넘으면 그때까지 찾은 사진만 준다.
   */
  public record GooglePhoto(
      @DefaultValue("true") boolean enabled,
      @DefaultValue("900") int monthlyLimit,
      @DefaultValue("100") int dailyLimit,
      @DefaultValue("10m") Duration photoTtl,
      @DefaultValue("6h") Duration missTtl,
      @DefaultValue("30d") Duration idTtl,
      @DefaultValue("480") int maxWidthPx,
      @DefaultValue("3s") Duration timeout) {}

  /**
   * 추천 장소의 Google Maps 평점(Place Details Enterprise)과 도보 경로(Routes API). 키는 {@code
   * trupass.search.google-places} 것을 같이 쓰고, 키가 비어 있으면 부르지 않는다. 약관상 저장할 수 없어 부를 때마다 센다. 한도가 0 이하면
   * 부르지 않는다.
   *
   * @param routesBaseUrl Routes API 주소.
   * @param ratingEnabled 평점을 받을지.
   * @param ratingMonthlyLimit 한 달(한국 시간)에 평점을 받을 수 있는 장소 수.
   * @param ratingDailyLimit 하루(한국 시간)에 평점을 받을 수 있는 장소 수.
   * @param walkEnabled 도보 경로를 받을지.
   * @param walkMonthlyLimit 한 달(한국 시간)에 도보 경로를 물을 수 있는 횟수. 한 번에 최대 20곳을 묻고 요금은 장소마다 붙는다.
   * @param walkDailyLimit 하루(한국 시간)에 도보 경로를 물을 수 있는 횟수.
   * @param timeout 한 응답에서 기다리는 전체 기한이자 호출 하나의 읽기 타임아웃. 넘으면 그때까지 받은 값만 준다.
   */
  public record GoogleMapInfo(
      @DefaultValue("https://routes.googleapis.com") String routesBaseUrl,
      @DefaultValue("true") boolean ratingEnabled,
      @DefaultValue("900") int ratingMonthlyLimit,
      @DefaultValue("120") int ratingDailyLimit,
      @DefaultValue("true") boolean walkEnabled,
      @DefaultValue("450") int walkMonthlyLimit,
      @DefaultValue("60") int walkDailyLimit,
      @DefaultValue("3s") Duration timeout) {}

  /** 자체 호스팅 SearXNG 주소(예: {@code http://localhost:8888}). 비어 있으면 쓰지 않는다. */
  public record Searxng(@DefaultValue("") String baseUrl) {}

  public record Tavily(
      @DefaultValue("https://api.tavily.com") String baseUrl, @DefaultValue("") String apiKey) {}

  /**
   * @param searchType Exa 검색 방식({@code auto}, {@code fast} 등). 크레딧 차감이 방식마다 다르다.
   */
  public record Exa(
      @DefaultValue("https://api.exa.ai") String baseUrl,
      @DefaultValue("") String apiKey,
      @DefaultValue("auto") String searchType) {}

  /** 카카오 REST API 키(Kakao Developers 앱 키). */
  public record Kakao(
      @DefaultValue("https://dapi.kakao.com") String baseUrl,
      @DefaultValue("") String restApiKey) {}

  /**
   * 후기 썸네일용 원문 {@code og:image} 읽기.
   *
   * @param maxBytes 한 페이지에서 읽을 최대 바이트({@code <head>}만 보면 된다).
   */
  public record LinkPreview(
      @DefaultValue("3s") Duration readTimeout, @DefaultValue("262144") int maxBytes) {}

  /** 사용자 결제(PG). {@code clients.payment=toss}일 때만 쓴다. */
  public record Payment(@DefaultValue Toss toss) {}

  /**
   * 토스페이먼츠 API 개별 연동 키(자동결제는 결제위젯 키 {@code test_gsk_}로는 안 된다). 지금은 테스트 키({@code test_sk_})만 받는다.
   * 자동결제 라이브는 토스 추가 심사·계약이 끝난 뒤 연다.
   *
   * @param readTimeout 토스 문서 기준 자동결제 승인은 최대 60초가 걸린다. 그보다 조금 길게 둔다.
   */
  public record Toss(
      @DefaultValue("https://api.tosspayments.com") String baseUrl,
      @DefaultValue("") String secretKey,
      @DefaultValue("65s") Duration readTimeout) {}

  /** 로그인·토큰 설정. */
  public record Auth(@DefaultValue Google google, @DefaultValue Jwt jwt) {}

  /**
   * Google 로그인. {@code clientIds}는 Google Cloud Console의 OAuth 클라이언트 ID다(웹·iOS·Android가 다르면 쉼표로 여러
   * 개). ID 토큰의 {@code aud}가 이 중 하나여야 한다.
   */
  public record Google(@DefaultValue List<String> clientIds) {}

  /**
   * Trupass가 발급하는 토큰. {@code secret}은 HS256 서명 키로 32바이트 이상이어야 한다. access token은 JWT, refresh token은
   * 랜덤 문자열(DB에는 해시만 저장)이다.
   *
   * <p>{@code localDevSecret}은 local 프로필에만 있는 개발용 키다. {@code secret}이 없거나 빈 값이면 이 값을 쓴다. {@code
   * .env}에 {@code TRUPASS_JWT_SECRET=}처럼 빈 값으로 있어도 로컬에서 뜨게 하려는 것이다.
   *
   * <p>세션 수명은 두 한도로 제한한다(#55). 둘 다 0 이하면 서버가 뜨지 않는다("0 = 무제한" 같은 뜻은 없다).
   *
   * @param refreshTokenTtl 미사용 만료. 마지막 재발급(또는 로그인) 뒤 이 시간 안에 다시 재발급하지 않으면 세션이 끝난다.
   * @param sessionMaxAge 절대 만료. 재발급을 계속해도 로그인한 지 이 시간이 지나면 세션이 끝난다. {@link
   *     #MIN_ROTATION_REMAINING}보다 길어야 한다.
   */
  public record Jwt(
      String secret,
      String localDevSecret,
      @DefaultValue("trupass") String issuer,
      @DefaultValue("30m") Duration accessTokenTtl,
      @DefaultValue("3h") Duration refreshTokenTtl,
      @DefaultValue("12h") Duration sessionMaxAge) {

    /** 회전 하한. 세션이 이보다 적게 남았으면 재발급하지 않고 세션 만료로 본다(곧 끝날 토큰 쌍을 새로 주지 않는다). */
    public static final Duration MIN_ROTATION_REMAINING = Duration.ofSeconds(60);

    public Jwt {
      requirePositive(refreshTokenTtl, "trupass.auth.jwt.refresh-token-ttl");
      requirePositive(sessionMaxAge, "trupass.auth.jwt.session-max-age");
      if (sessionMaxAge.compareTo(MIN_ROTATION_REMAINING) <= 0) {
        throw new IllegalArgumentException(
            "trupass.auth.jwt.session-max-age must be longer than "
                + MIN_ROTATION_REMAINING.toSeconds()
                + "s");
      }
    }

    private static void requirePositive(Duration value, String key) {
      if (value == null || value.isZero() || value.isNegative()) {
        throw new IllegalArgumentException(key + " must be positive");
      }
    }

    /** 세션 절대 만료 시각. */
    public Instant sessionExpiresAt(Instant sessionStartedAt) {
      return sessionStartedAt.plus(sessionMaxAge);
    }

    /** access token 만료 시각. 세션 끝을 넘지 않는다. */
    public Instant accessTokenExpiresAt(Instant now, Instant sessionStartedAt) {
      return earlier(now.plus(accessTokenTtl), sessionExpiresAt(sessionStartedAt));
    }

    /** refresh token 만료 시각(미사용 만료). 세션 끝을 넘지 않는다. */
    public Instant refreshTokenExpiresAt(Instant now, Instant sessionStartedAt) {
      return earlier(now.plus(refreshTokenTtl), sessionExpiresAt(sessionStartedAt));
    }

    private static Instant earlier(Instant a, Instant b) {
      return a.isBefore(b) ? a : b;
    }
  }

  /**
   * DB 필드 암호화(결제 토큰 등). {@code encryptionKey}는 base64로 인코딩한 32바이트 AES 키다.
   *
   * <p>{@code localDevEncryptionKey}는 local 프로필에만 있는 개발용 키다. {@code encryptionKey}가 없거나 빈 값이면 이 값을
   * 쓴다. prod에는 개발용 키가 없어서 {@code TRUPASS_ENCRYPTION_KEY}가 없으면 뜨지 않는다.
   */
  public record Crypto(String encryptionKey, String localDevEncryptionKey) {

    public String effectiveEncryptionKey() {
      if (encryptionKey != null && !encryptionKey.isBlank()) {
        return encryptionKey;
      }
      return localDevEncryptionKey;
    }
  }

  /**
   * 패스키 초기화.
   *
   * @param waitTime 요청한 뒤 초기화할 수 있을 때까지 기다리는 시간. 주인이 메일 · 알림을 보고 취소할 시간이다
   * @param window 기다린 뒤 초기화를 끝낼 수 있는 기간. 지나면 다시 요청해야 한다
   * @param mailRequired true면 메일이 실제로 나갈 때(clients.mail=ses)만 초기화를 연다. local 프로필에서만 끈다
   */
  public record PasskeyReset(
      @DefaultValue("72h") Duration waitTime,
      @DefaultValue("7d") Duration window,
      @DefaultValue("true") boolean mailRequired) {

    public PasskeyReset {
      Passkey.requirePositive(waitTime, "trupass.passkey.reset.wait-time");
      Passkey.requirePositive(window, "trupass.passkey.reset.window");
    }
  }

  /**
   * 패스키(WebAuthn) 재확인. {@code rpId} · {@code allowedOrigins}가 맞는지는 여기서 보지 않는다. 비어 있어도 애플리케이션은 떠야
   * 하고, 대신 {@link PasskeyRelyingParty}가 패스키 기능과 민감 동작을 닫는다.
   *
   * @param rpId Relying Party ID. 스킴 · 포트 · 경로 없이 호스트만 적는다
   * @param rpName 인증기 화면에 보이는 서비스 이름
   * @param allowedOrigins 패스키를 쓸 수 있는 FE origin. CORS 허용 origin 안에 있어야 한다
   * @param challengeTtl 등록 · 재확인 challenge 수명
   * @param stepUpTokenTtl 재확인 토큰 수명
   * @param recentLoginWindow 로그인 뒤 패스키 없이 첫 패스키를 등록할 수 있는 시간
   * @param loginTokenMaxAge 로그인에 쓴 Google ID 토큰의 발급 시각이 이보다 오래됐으면 "검증된 최근 로그인"으로 치지 않는다
   * @param deleteApprovalMinAge 나중에 등록한 패스키가 먼저 등록한 패스키의 삭제를 승인하려면 등록 뒤 이만큼 지나야 한다. 0이면 제약이 없다
   * @param maxPerUser 한 사용자가 등록할 수 있는 패스키 수
   * @param reset 패스키를 모두 잃은 사용자의 초기화
   */
  public record Passkey(
      @DefaultValue("localhost") String rpId,
      @DefaultValue("Trupass") String rpName,
      @DefaultValue("http://localhost:5173") List<String> allowedOrigins,
      @DefaultValue("5m") Duration challengeTtl,
      @DefaultValue("5m") Duration stepUpTokenTtl,
      @DefaultValue("10m") Duration recentLoginWindow,
      @DefaultValue("5m") Duration loginTokenMaxAge,
      @DefaultValue("72h") Duration deleteApprovalMinAge,
      @DefaultValue("10") int maxPerUser,
      @DefaultValue PasskeyReset reset) {

    public Passkey {
      requirePositive(challengeTtl, "trupass.passkey.challenge-ttl");
      requirePositive(stepUpTokenTtl, "trupass.passkey.step-up-token-ttl");
      requirePositive(recentLoginWindow, "trupass.passkey.recent-login-window");
      requirePositive(loginTokenMaxAge, "trupass.passkey.login-token-max-age");
      if (deleteApprovalMinAge == null || deleteApprovalMinAge.isNegative()) {
        throw new IllegalArgumentException(
            "trupass.passkey.delete-approval-min-age must not be negative");
      }
      if (maxPerUser < 1) {
        throw new IllegalArgumentException("trupass.passkey.max-per-user must be at least 1");
      }
    }

    private static void requirePositive(Duration value, String key) {
      if (value == null || value.isZero() || value.isNegative()) {
        throw new IllegalArgumentException(key + " must be positive");
      }
    }
  }
}
