package com.trupass.core.domain.place.client.opengraph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;

class PublicAddressDnsResolverTest {

  @Test
  void 공인_주소만_돌려준다() throws UnknownHostException {
    assertThat(new PublicAddressDnsResolver().resolve("8.8.8.8"))
        .containsExactly(InetAddress.getByName("8.8.8.8"));
  }

  @Test
  void 내부_주소로_풀리면_연결하지_않는다() {
    for (String host : new String[] {"127.0.0.1", "10.0.0.5", "169.254.169.254", "::1"}) {
      assertThatThrownBy(() -> new PublicAddressDnsResolver().resolve(host))
          .as(host)
          .isInstanceOf(UnknownHostException.class);
    }
  }

  @Test
  void 공인_주소와_내부_주소가_섞여_있어도_연결하지_않는다() {
    // DNS 재바인딩: 같은 이름이 공인 주소와 루프백을 함께 돌려주는 경우
    DnsResolver rebinding =
        new DnsResolver() {
          @Override
          public InetAddress[] resolve(String host) throws UnknownHostException {
            return new InetAddress[] {
              InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1")
            };
          }

          @Override
          public String resolveCanonicalHostname(String host) {
            return host;
          }
        };

    assertThatThrownBy(() -> new PublicAddressDnsResolver(rebinding).resolve("rebind.test"))
        .isInstanceOf(UnknownHostException.class)
        .hasMessageContaining("not a public address");
  }
}
