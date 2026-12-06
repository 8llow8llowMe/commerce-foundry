package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** 결제 승인 코호트의 주문 소유 원자료를 읽는다. */
public interface ContributionMarginOrderSourcePort {

    int PAGE_SIZE = 50;

    Page findOrders(Query query, Cursor after);

    /** 통화가 null이면 전체 통화를 조회한다. */
    record Query(Instant from, Instant to, CurrencyCode currency) {

        private static final Duration MAX_PERIOD = Duration.ofDays(31);
        private static final Instant MAX_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

        public Query {
            if (!validInstant(from) || !validInstant(to) || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_PERIOD) > 0) {
                throw new IllegalArgumentException("승인 주문 조회 기간이 올바르지 않습니다");
            }
        }

        public boolean contains(Instant approvedAt) {
            return validInstant(approvedAt) && !approvedAt.isBefore(from) && approvedAt.isBefore(to);
        }

        private static boolean validInstant(Instant value) {
            return value != null && !value.isBefore(Instant.EPOCH) && !value.isAfter(MAX_AT) && value.getNano() % 1_000 == 0;
        }
    }

    record Cursor(Instant approvedAt, long approvalId) {

        public Cursor {
            if (!Query.validInstant(approvedAt) || approvalId <= 0) {
                throw new IllegalArgumentException("승인 주문 조회 커서가 올바르지 않습니다");
            }
        }

        public boolean canFollow(Cursor previous, int pageSize) {
            int timeOrder = approvedAt.compareTo(previous.approvedAt);
            return timeOrder > 0 || (timeOrder == 0 && approvalId - previous.approvalId >= pageSize);
        }
    }

    record Page(List<ContributionMarginOrderFacts> orders, Cursor next) {

        public Page {
            orders = List.copyOf(orders);
        }
    }
}
