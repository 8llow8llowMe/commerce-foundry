package com.commercefoundry.domainlayer.customercareguide.application.exception;

public final class CustomerCareGuideValidationMessage {
    public static final int MAX_TEXT_LENGTH = 4000;
    public static final String LOCALE_PATTERN = "ko|en";
    public static final String TEXT_PATTERN = "[\\r\\n\\t[^\\p{Cc}\\p{Cs}]]*";

    public static final String LOCALE = "CUSTOMER_CARE_GUIDE_101:언어는 ko 또는 en이어야 합니다.";
    public static final String DELIVERY_PERIOD = "CUSTOMER_CARE_GUIDE_102:배송 기간 안내는 허용된 문자를 사용하여 4000자 이하로 입력해 주세요.";
    public static final String EXCHANGE_RETURN = "CUSTOMER_CARE_GUIDE_103:교환·반품 안내는 허용된 문자를 사용하여 4000자 이하로 입력해 주세요.";
    public static final String EXPECTED_VERSION = "CUSTOMER_CARE_GUIDE_104:편집 버전은 0 이상이어야 합니다.";
    public static final String REVIEW_CONFIRMED = "CUSTOMER_CARE_GUIDE_105:검토 확인 여부를 입력해 주세요.";

    private CustomerCareGuideValidationMessage() {}
}
