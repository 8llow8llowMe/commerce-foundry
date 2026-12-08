package com.commercefoundry.domainlayer.payment.application.command;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;

/** 승인 시각 구간은 [from, to), 통화 생략은 전체 통화다. */
public record PaymentApprovedCohortQuery(Instant from, Instant to, CurrencyCode currency) {
}
