package com.commercefoundry.apigateway.visitcountry;

import java.net.InetAddress;
import java.util.Optional;

/** {@code gateway.visit-country.enabled=false}(기본)일 때의 구현 — 파일도 스레드도 만들지 않고 늘 국가 미확인이다. */
public final class DisabledVisitCountryLookup implements VisitCountryLookup {

    @Override
    public boolean usable() {
        return false;
    }

    @Override
    public Optional<String> countryOf(InetAddress address) {
        return Optional.empty();
    }
}
