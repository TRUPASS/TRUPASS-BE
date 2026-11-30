package com.trupass.core.domain.place.client.opengraph;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

/**
 * 연결하기 직전에 호스트를 풀고, 공인 주소가 아닌 주소가 하나라도 있으면 연결하지 않는다.
 *
 * <p>요청 전에 호스트를 한 번 검사하는 것({@link OpenGraphLinkPreviewClient#publicHostsOnly()})만으로는 DNS 재바인딩을 막지
 * 못한다. 검사할 때는 공인 주소, 연결할 때는 {@code 127.0.0.1}로 풀리게 만든 도메인이면 서버가 내부 서비스에 붙는다. HTTP 클라이언트가 실제로 연결할
 * 주소를 이 리졸버에서 받게 해서, 검사한 결과와 연결하는 주소가 같게 한다. TLS 인증서 검증과 {@code Host} 헤더는 원래 호스트 이름을 그대로 쓴다.
 */
final class PublicAddressDnsResolver implements DnsResolver {
  private final DnsResolver delegate;

  PublicAddressDnsResolver() {
    this(SystemDefaultDnsResolver.INSTANCE);
  }

  PublicAddressDnsResolver(DnsResolver delegate) {
    this.delegate = delegate;
  }

  @Override
  public InetAddress[] resolve(String host) throws UnknownHostException {
    InetAddress[] addresses = delegate.resolve(host);
    if (addresses == null || addresses.length == 0) {
      throw new UnknownHostException(host);
    }
    for (InetAddress address : addresses) {
      if (!OpenGraphLinkPreviewClient.isPublic(address)) {
        throw new UnknownHostException("not a public address: " + host);
      }
    }
    return addresses;
  }

  @Override
  public String resolveCanonicalHostname(String host) throws UnknownHostException {
    return delegate.resolveCanonicalHostname(host);
  }
}
