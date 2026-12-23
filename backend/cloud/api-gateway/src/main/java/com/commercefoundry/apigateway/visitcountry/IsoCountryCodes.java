package com.commercefoundry.apigateway.visitcountry;

import java.util.Locale;
import java.util.Set;

/** 하류로 보낼 수 있는 ISO 3166-1 alpha-2 대문자 코드. 하류 operations-service 도 같은 목록({@link Locale#getISOCountries()})으로 다시 본다. */
final class IsoCountryCodes {

    private static final Set<String> CODES = Set.of(Locale.getISOCountries());

    private IsoCountryCodes() {
    }

    static boolean contains(String code) {
        return CODES.contains(code);
    }
}
