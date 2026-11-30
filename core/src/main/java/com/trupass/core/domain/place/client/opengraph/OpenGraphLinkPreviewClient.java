package com.trupass.core.domain.place.client.opengraph;

import com.trupass.core.domain.place.client.LinkPreviewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 원문 페이지의 {@code og:image}(없으면 {@code twitter:image}, {@code link rel=image_src})를 읽는다. 카카오톡·슬랙이
 * 링크에 썸네일을 붙이는 방식과 같다. 이미지는 내려받지 않는다.
 *
 * <p>검색 결과가 준 임의의 주소를 서버가 직접 여는 것이라 SSRF를 막는다.
 *
 * <ul>
 *   <li>http·https만, 포트는 기본(80·443)만 연다.
 *   <li>호스트가 사설·루프백·링크 로컬 주소로 풀리면 열지 않는다({@link #publicHostsOnly()}).
 *   <li>리다이렉트는 따라가지 않고 직접 처리해서, 옮겨 간 주소도 같은 검사를 한다(최대 {@value #MAX_REDIRECTS}번).
 *   <li>HTML만, 앞부분 {@code maxBytes}만 읽는다({@code <head>}에 태그가 있다).
 * </ul>
 *
 * <p>DNS 재바인딩(검사할 때와 연결할 때 다른 주소로 풀리게 만든 도메인)은 {@link #requestFactory}가 막는다. 연결 직전에 푼 주소를 {@link
 * PublicAddressDnsResolver}가 다시 검사하고, HTTP 클라이언트는 그 주소로만 연결한다. 프록시는 쓰지 않는다(프록시를 거치면 대상 주소를 프록시가 풀어서
 * 이 검사가 무력해진다).
 */
public class OpenGraphLinkPreviewClient implements LinkPreviewClient {
  static final int MAX_REDIRECTS = 3;
  private static final String USER_AGENT =
      "Mozilla/5.0 (compatible; TrupassLinkPreview/1.0; +https://www.trupass.online)";
  private static final List<String> IMAGE_SELECTORS =
      List.of(
          "meta[property=og:image:secure_url]",
          "meta[property=og:image]",
          "meta[name=og:image]",
          "meta[name=twitter:image]",
          "meta[property=twitter:image]",
          "meta[name=twitter:image:src]",
          "link[rel=image_src]");
  private static final Logger log = LoggerFactory.getLogger(OpenGraphLinkPreviewClient.class);

  /** 호스트를 열어도 되는지. 테스트에서 바꿔 끼운다. */
  @FunctionalInterface
  public interface HostGuard {
    boolean allowed(String host);
  }

  private final RestClient restClient;
  private final int maxBytes;
  private final HostGuard hostGuard;

  /**
   * @param restClient 리다이렉트를 따라가지 않는 클라이언트(JDK HttpClient 기본값).
   */
  public OpenGraphLinkPreviewClient(RestClient restClient, int maxBytes, HostGuard hostGuard) {
    this.restClient = restClient;
    this.maxBytes = maxBytes;
    this.hostGuard = hostGuard;
  }

  @Override
  public Optional<String> imageOf(String pageUrl) {
    try {
      URI uri = fetchUri(URI.create(pageUrl.strip()));
      for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
        if (!openable(uri)) {
          return Optional.empty();
        }
        Page page = fetch(uri);
        if (page.location() != null) {
          uri = uri.resolve(page.location().strip());
          continue;
        }
        return page.html() == null ? Optional.empty() : imageIn(page.html(), uri);
      }
      return Optional.empty();
    } catch (RuntimeException | IOException e) {
      log.debug("link preview failed: url={}, error={}", pageUrl, e.toString());
      return Optional.empty();
    }
  }

  /**
   * 네이버 블로그 PC 주소({@code blog.naver.com})는 본문을 iframe으로 감싸서 바깥 HTML만으로는 글 이미지를 알기 어렵다. 같은 글의 모바일
   * 주소로 연다.
   */
  static URI fetchUri(URI uri) {
    if ("blog.naver.com".equalsIgnoreCase(uri.getHost())) {
      return URI.create(
          uri.toString().replaceFirst("(?i)//blog\\.naver\\.com", "//m.blog.naver.com"));
    }
    return uri;
  }

  private boolean openable(URI uri) {
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) {
      return false;
    }
    int port = uri.getPort();
    if (port != -1 && port != 80 && port != 443) {
      return false;
    }
    return uri.getHost() != null && hostGuard.allowed(uri.getHost());
  }

  private Page fetch(URI uri) {
    return restClient
        .get()
        .uri(uri)
        .header(HttpHeaders.USER_AGENT, USER_AGENT)
        .accept(MediaType.TEXT_HTML, MediaType.APPLICATION_XHTML_XML)
        .exchange(
            (request, response) -> {
              if (response.getStatusCode().is3xxRedirection()) {
                return new Page(response.getHeaders().getFirst(HttpHeaders.LOCATION), null);
              }
              MediaType type = response.getHeaders().getContentType();
              boolean html =
                  type == null
                      || MediaType.TEXT_HTML.includes(type)
                      || MediaType.APPLICATION_XHTML_XML.includes(type);
              if (!response.getStatusCode().is2xxSuccessful() || !html) {
                return new Page(null, null);
              }
              try (InputStream body = response.getBody()) {
                return new Page(null, body.readNBytes(maxBytes));
              }
            },
            true);
  }

  /** 문자셋은 jsoup이 {@code <meta charset>}을 보고 정한다(EUC-KR 블로그 포함). */
  static Optional<String> imageIn(byte[] html, URI pageUri) throws IOException {
    Document document = Jsoup.parse(new ByteArrayInputStream(html), null, pageUri.toString());
    for (String selector : IMAGE_SELECTORS) {
      for (Element element : document.select(selector)) {
        String url =
            element.hasAttr("content") ? element.absUrl("content") : element.absUrl("href");
        if (url.startsWith("https://") || url.startsWith("http://")) {
          return Optional.of(url);
        }
      }
    }
    return Optional.empty();
  }

  /**
   * 이 client 전용 요청 팩토리. 연결 직전 DNS 결과를 검사하고({@link PublicAddressDnsResolver}), 리다이렉트는 따라가지
   * 않으며(client가 직접 따라가며 다시 검사한다), 프록시와 재시도를 쓰지 않는다.
   */
  public static ClientHttpRequestFactory requestFactory(
      Duration connectTimeout, Duration readTimeout) {
    PoolingHttpClientConnectionManager connections =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(new PublicAddressDnsResolver())
            .setDefaultConnectionConfig(
                ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.of(connectTimeout))
                    .setSocketTimeout(Timeout.of(readTimeout))
                    .build())
            .build();
    CloseableHttpClient httpClient =
        HttpClients.custom()
            .setConnectionManager(connections)
            .disableRedirectHandling()
            .disableAutomaticRetries()
            .disableCookieManagement()
            .build();
    HttpComponentsClientHttpRequestFactory factory =
        new HttpComponentsClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(readTimeout);
    return factory;
  }

  /** 공인 주소로만 풀리는 호스트를 연다. 풀리지 않으면 열지 않는다. */
  public static HostGuard publicHostsOnly() {
    return host -> {
      if (host.equalsIgnoreCase("localhost") || host.toLowerCase(Locale.ROOT).endsWith(".local")) {
        return false;
      }
      try {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        for (InetAddress address : addresses) {
          if (!isPublic(address)) {
            return false;
          }
        }
        return addresses.length > 0;
      } catch (UnknownHostException e) {
        return false;
      }
    };
  }

  static boolean isPublic(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) {
      return false;
    }
    byte[] bytes = address.getAddress();
    if (address instanceof Inet4Address) {
      int first = bytes[0] & 0xff;
      int second = bytes[1] & 0xff;
      // 0.0.0.0/8, 100.64.0.0/10(CGNAT), 192.0.0.0/24, 198.18.0.0/15(벤치마크)
      return first != 0
          && !(first == 100 && second >= 64 && second <= 127)
          && !(first == 192 && second == 0 && (bytes[2] & 0xff) == 0)
          && !(first == 198 && (second == 18 || second == 19));
    }
    if (address instanceof Inet6Address) {
      // fc00::/7(Unique Local), IPv4를 품은 주소: ::/96(IPv4-compatible), 64:ff9b::/96(NAT64),
      // 2002::/16(6to4)
      boolean uniqueLocal = (bytes[0] & 0xfe) == 0xfc;
      boolean ipv4Compatible = allZero(bytes, 0, 12);
      boolean nat64 =
          (bytes[0] & 0xff) == 0x00
              && (bytes[1] & 0xff) == 0x64
              && (bytes[2] & 0xff) == 0xff
              && (bytes[3] & 0xff) == 0x9b
              && allZero(bytes, 4, 12);
      boolean sixToFour = (bytes[0] & 0xff) == 0x20 && (bytes[1] & 0xff) == 0x02;
      return !uniqueLocal && !ipv4Compatible && !nat64 && !sixToFour;
    }
    return false;
  }

  private static boolean allZero(byte[] bytes, int from, int to) {
    for (int i = from; i < to; i++) {
      if (bytes[i] != 0) {
        return false;
      }
    }
    return true;
  }

  private record Page(String location, byte[] html) {}
}
