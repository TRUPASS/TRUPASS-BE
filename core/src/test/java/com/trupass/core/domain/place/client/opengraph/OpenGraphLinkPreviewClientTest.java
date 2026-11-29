package com.trupass.core.domain.place.client.opengraph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenGraphLinkPreviewClientTest {
  private static final Set<String> BLOCKED = Set.of("internal.test");

  private final RestClient.Builder builder = RestClient.builder();
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final OpenGraphLinkPreviewClient client =
      new OpenGraphLinkPreviewClient(builder.build(), 262_144, host -> !BLOCKED.contains(host));

  private static String page(String head) {
    return "<!doctype html><html><head>" + head + "</head><body><img src=/a.jpg></body></html>";
  }

  @Test
  void og_image를_읽고_상대_주소는_페이지_기준으로_바꾼다() {
    server
        .expect(requestTo("https://blog.test/post/1"))
        .andExpect(header(HttpHeaders.USER_AGENT, org.hamcrest.Matchers.containsString("Trupass")))
        .andRespond(
            withSuccess(
                page("<meta property=\"og:image\" content=\"/images/cover.jpg\">"),
                MediaType.TEXT_HTML));

    assertThat(client.imageOf("https://blog.test/post/1"))
        .contains("https://blog.test/images/cover.jpg");
  }

  @Test
  void og_image가_없으면_twitter_image를_쓴다() {
    server
        .expect(requestTo("https://blog.test/post/2"))
        .andRespond(
            withSuccess(
                page("<meta name=\"twitter:image\" content=\"https://cdn.test/t.png\">"),
                MediaType.TEXT_HTML));

    assertThat(client.imageOf("https://blog.test/post/2")).contains("https://cdn.test/t.png");
  }

  @Test
  void 대표_이미지_태그가_없으면_빈_값이다() {
    server
        .expect(requestTo("https://blog.test/post/3"))
        .andRespond(withSuccess(page("<title>제목</title>"), MediaType.TEXT_HTML));

    assertThat(client.imageOf("https://blog.test/post/3")).isEmpty();
  }

  @Test
  void 리다이렉트를_직접_따라가고_옮겨_간_주소도_검사한다() {
    server
        .expect(requestTo("https://short.test/a"))
        .andRespond(
            withStatus(HttpStatus.MOVED_PERMANENTLY)
                .header(HttpHeaders.LOCATION, "https://blog.test/real"));
    server
        .expect(requestTo("https://blog.test/real"))
        .andRespond(
            withSuccess(
                page("<meta property=\"og:image\" content=\"https://cdn.test/r.jpg\">"),
                MediaType.TEXT_HTML));

    assertThat(client.imageOf("https://short.test/a")).contains("https://cdn.test/r.jpg");
    server.verify();
  }

  @Test
  void 내부_주소로_옮겨_가면_열지_않는다() {
    server
        .expect(requestTo("https://short.test/b"))
        .andRespond(
            withStatus(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, "http://internal.test/admin"));
    server.expect(never(), requestTo("http://internal.test/admin"));

    assertThat(client.imageOf("https://short.test/b")).isEmpty();
    server.verify();
  }

  @Test
  void http_https가_아니거나_기본_포트가_아니면_열지_않는다() {
    assertThat(client.imageOf("file:///etc/passwd")).isEmpty();
    assertThat(client.imageOf("ftp://blog.test/x")).isEmpty();
    assertThat(client.imageOf("http://blog.test:8080/x")).isEmpty();
    assertThat(client.imageOf("not a url")).isEmpty();
    server.verify();
  }

  @Test
  void HTML이_아닌_응답은_읽지_않는다() {
    server
        .expect(requestTo("https://blog.test/file.pdf"))
        .andRespond(withSuccess(new byte[] {1, 2, 3}, MediaType.APPLICATION_PDF));

    assertThat(client.imageOf("https://blog.test/file.pdf")).isEmpty();
  }

  @Test
  void EUC_KR_페이지도_meta_charset을_보고_읽는다() {
    String html =
        "<html><head><meta charset=\"euc-kr\"><title>여행</title>"
            + "<meta property=\"og:image\" content=\"https://cdn.test/여행.jpg\"></head></html>";
    server
        .expect(requestTo("https://old.test/post"))
        .andRespond(withSuccess(html.getBytes(Charset.forName("EUC-KR")), MediaType.TEXT_HTML));

    assertThat(client.imageOf("https://old.test/post")).contains("https://cdn.test/여행.jpg");
  }

  @Test
  void 네이버_블로그_PC_주소는_모바일_주소로_연다() {
    assertThat(
            OpenGraphLinkPreviewClient.fetchUri(
                URI.create("https://blog.naver.com/sample_user/223456789012")))
        .isEqualTo(URI.create("https://m.blog.naver.com/sample_user/223456789012"));
    assertThat(OpenGraphLinkPreviewClient.fetchUri(URI.create("https://example.com/a")))
        .isEqualTo(URI.create("https://example.com/a"));
  }

  @Test
  void 사설_루프백_CGNAT_ULA_주소는_공인_주소가_아니다() throws UnknownHostException {
    for (String address :
        new String[] {
          "127.0.0.1",
          "10.0.0.1",
          "192.168.0.1",
          "172.16.0.1",
          "169.254.169.254",
          "100.64.0.1",
          "0.0.0.0",
          "::1",
          "fd00::1",
          "fe80::1"
        }) {
      assertThat(OpenGraphLinkPreviewClient.isPublic(InetAddress.getByName(address)))
          .as(address)
          .isFalse();
    }
    // IPv4를 품은 IPv6(IPv4-compatible, NAT64, 6to4)도 막는다
    for (String address : new String[] {"::127.0.0.1", "64:ff9b::a00:5", "2002:7f00:1::"}) {
      assertThat(OpenGraphLinkPreviewClient.isPublic(InetAddress.getByName(address)))
          .as(address)
          .isFalse();
    }
    assertThat(OpenGraphLinkPreviewClient.isPublic(InetAddress.getByName("8.8.8.8"))).isTrue();
    assertThat(OpenGraphLinkPreviewClient.isPublic(InetAddress.getByName("2001:4860:4860::8888")))
        .isTrue();
  }

  @Test
  void localhost는_DNS를_보기_전에_막는다() {
    assertThat(OpenGraphLinkPreviewClient.publicHostsOnly().allowed("localhost")).isFalse();
    assertThat(OpenGraphLinkPreviewClient.publicHostsOnly().allowed("printer.local")).isFalse();
  }
}
