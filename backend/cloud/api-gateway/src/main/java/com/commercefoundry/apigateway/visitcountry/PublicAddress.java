package com.commercefoundry.apigateway.visitcountry;

import com.commercefoundry.apigateway.ratelimit.CidrBlock;
import java.net.InetAddress;

/**
 * 국가를 물을 수 있는 공인 주소인지 본다. 내부망 · 통신사 공유 대역은 GeoIP 로 알 수 있는 위치가 없으므로 조회하지 않는다.
 * 문서용 대역({@code 203.0.113.0/24} · {@code 2001:db8::/32})은 막지 않는다 — 실제 방문에는 나타나지 않고, 합성 데이터로 시험할 때 쓴다.
 */
final class PublicAddress {

    /** 통신사 공유 대역(RFC 6598). JDK 의 {@code isSiteLocalAddress} 에 들어 있지 않다. */
    private static final CidrBlock CARRIER_GRADE_NAT = CidrBlock.parse("100.64.0.0/10");
    /** IPv6 고유 로컬 주소 {@code fc00::/7}(RFC 4193) — 첫 바이트의 앞 7비트. JDK 판정에 없고, {@link CidrBlock} 은 신뢰 프록시용이라 이만큼 넓은 대역을 받지 않는다. */
    private static final int UNIQUE_LOCAL_MASK = 0xFE;
    private static final int UNIQUE_LOCAL_PREFIX = 0xFC;
    private static final int IPV4_BYTES = 4;

    private PublicAddress() {
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
            || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        return bytes.length == IPV4_BYTES ? !CARRIER_GRADE_NAT.contains(address) : (bytes[0] & UNIQUE_LOCAL_MASK) != UNIQUE_LOCAL_PREFIX;
    }
}
