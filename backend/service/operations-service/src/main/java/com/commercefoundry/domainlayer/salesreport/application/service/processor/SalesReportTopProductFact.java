package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** 통화별 1위 상품 후보. 상품명은 서버 문장에만 넣고 모델 근거에는 수량 · 금액만 쓴다. */
final class SalesReportTopProductFact {

    private static final String METRIC = "TOP_PRODUCT";
    private static final String SUBJECT = "상품 주문 금액(환불 차감 전) 1위";
    /** 이름 상한 (UTF-16 길이). 넘으면 자르고 줄임표를 붙인다. */
    private static final int MAX_NAME_LENGTH = 40;
    /** 공백으로 분류되지 않지만 빈칸으로 보이는 한글 채움 문자와 빈 점자. 이것만 든 이름은 빈 이름이다. */
    private static final String BLANK_FILLERS = "\u115F\u1160\u3164\uFFA0\u2800";

    private SalesReportTopProductFact() {
    }

    /** 상품 행이 잘린 날이 있거나 1위가 하나로 정해지지 않으면 만들지 않는다. */
    static Optional<SalesReportSummaryFact> from(JsonNode truncatedDates, String currency, JsonNode topProducts) {
        if (!truncatedDates.isArray() || !truncatedDates.isEmpty() || !topProducts.isArray() || topProducts.isEmpty()) {
            return Optional.empty();
        }
        long topAmount = 0;
        for (int index = 0; index < topProducts.size(); index++) {
            JsonNode product = topProducts.get(index);
            Long rank = SalesReportSummaryProcessor.readLong(product.path("rank"));
            Long quantity = SalesReportSummaryProcessor.readLong(product.path("quantity"));
            Long amount = SalesReportSummaryProcessor.readLong(product.path("lineAmount"));
            if (rank == null || rank != index + 1 || quantity == null || amount == null || !product.path("productName").isString()) {
                return Optional.empty();
            }
            if (index == 0) {
                if (quantity <= 0 || amount <= 0) {
                    return Optional.empty();
                }
                topAmount = amount;
            } else if (amount >= topAmount) {
                return Optional.empty();
            }
        }
        JsonNode top = topProducts.get(0);
        String name = displayName(top.path("productName").stringValue());
        String sales = SalesReportSummaryProcessor.count(top.path("quantity").longValue()) + "개, "
            + SalesReportSummaryProcessor.money(currency, topAmount);
        String subject = SalesReportSummaryFact.STORED_TOTALS_PREFIX + currency + " " + SUBJECT;
        String text = subject + "는 ‘" + name + "’(" + sales + ")입니다.";
        if (name.isEmpty() || text.length() > SalesReportSummaryProcessor.MAX_LINE_LENGTH) {
            return Optional.empty();
        }
        return Optional.of(new SalesReportSummaryFact(currency + "_" + METRIC, text,
            subject + " 상품의 이름을 알리는 문장입니다. 그 상품은 " + sales + "입니다."));
    }

    /** 상세 조회가 저장 스냅숏에서 같은 문장을 다시 만들어 대조하므로 결과가 입력에만 달려야 한다. */
    private static String displayName(String productName) {
        StringBuilder cleaned = new StringBuilder(productName.length());
        productName.codePoints().forEach(codePoint -> {
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                if (!cleaned.isEmpty() && cleaned.charAt(cleaned.length() - 1) != ' ') {
                    cleaned.append(' ');
                }
            } else if (codePoint == '‘' || codePoint == '’') {
                // 이름을 감싼 따옴표를 이름이 먼저 닫지 못하게 한다
                cleaned.append('\'');
            } else if (!isInvisible(codePoint)) {
                cleaned.appendCodePoint(codePoint);
            }
        });
        String name = cleaned.toString().strip();
        if (name.length() <= MAX_NAME_LENGTH) {
            return name;
        }
        int end = Character.isHighSurrogate(name.charAt(MAX_NAME_LENGTH - 1)) ? MAX_NAME_LENGTH - 1 : MAX_NAME_LENGTH;
        return name.substring(0, end) + "…";
    }

    /** 양방향 제어 문자는 FORMAT 이다. 짝이 없는 서로게이트는 UTF-8 저장에서 값이 바뀌어 다시 만든 문장과 어긋난다. */
    private static boolean isInvisible(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE || BLANK_FILLERS.indexOf(codePoint) >= 0;
    }
}
