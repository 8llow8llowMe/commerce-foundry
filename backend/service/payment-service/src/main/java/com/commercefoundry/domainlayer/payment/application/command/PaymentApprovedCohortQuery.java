package com.commercefoundry.domainlayer.payment.application.command;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;

/** 승인 시각 구간은 [from, to), 통화 생략은 전체 통화다. 커서 두 값은 함께 있거나 함께 없다. */
public record PaymentApprovedCohortQuery(Instant from, Instant to, CurrencyCode currency, Instant afterApprovedAt, Long afterPaymentId) {
}
