package com.commercefoundry.apigateway.visitcountry;

import java.net.InetAddress;
import java.util.Optional;

/**
 * 방문자 주소로 국가를 찾는다 ({@code visit-analytics.md} "국가 코드의 신뢰 경계", #226). 조회는 게이트웨이 메모리 안에서 끝나고 주소를 밖으로 보내지 않는다.
 * 이벤트 루프에서 부르므로 구현은 파일 · 네트워크를 기다리지 않는다.
 */
public interface VisitCountryLookup {

    /** 지금 조회할 수 있는 데이터가 있는지. {@code false} 면 필터가 요청 본문도 읽지 않는다. */
    boolean usable();

    /** @return 데이터에 적힌 국가 코드. 적중하지 않거나 조회하지 못하면 비어 있다. 허용 코드인지는 {@link VisitCountryHeaderFilter} 가 다시 본다 */
    Optional<String> countryOf(InetAddress address);
}
