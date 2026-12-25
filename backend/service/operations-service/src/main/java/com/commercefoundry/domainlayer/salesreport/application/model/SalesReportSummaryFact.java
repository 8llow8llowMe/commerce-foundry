package com.commercefoundry.domainlayer.salesreport.application.model;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 저장 리포트의 값으로 서버가 만든 후보 문구. 모델은 지정된 ID만 고른다.
 *
 * @param text 저장하고 운영자에게 보일 문장. 상품명이 들 수 있어 모델로 보내지 않는다
 * @param evidence 모델이 고를 때 읽는 근거. 상품명 · 상품 ID 를 넣지 않는다
 */
public record SalesReportSummaryFact(String id, String text, String evidence) {

    public static final int MIN_SELECTED = 3;
    public static final int MAX_SELECTED = 5;
    public static final String STORED_TOTALS_PREFIX = "저장 집계 기준 ";

    /** 숫자와 통화만 든 문장. 문장이 그대로 모델 근거가 되므로 이름이 드는 문장에는 쓰지 않는다. */
    public static SalesReportSummaryFact numbersOnly(String id, String text) {
        return new SalesReportSummaryFact(id, text, text);
    }

    public SalesReportSummaryCandidate candidate() {
        return new SalesReportSummaryCandidate(id, evidence);
    }

    public static boolean validSelection(List<String> selection, Collection<String> candidateIds) {
        if (selection == null || selection.size() < MIN_SELECTED || selection.size() > MAX_SELECTED) {
            return false;
        }
        Set<String> allowedIds = new HashSet<>(candidateIds);
        return selection.stream().allMatch(allowedIds::remove);
    }
}
