package com.commercefoundry.domainlayer.salesreport.application.model;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 저장 리포트의 숫자로 서버가 만든 후보 문구. 모델은 지정된 ID만 고른다. */
public record SalesReportSummaryFact(String id, String text) {

    public static final int MIN_SELECTED = 3;
    public static final int MAX_SELECTED = 5;
    public static final String STORED_TOTALS_PREFIX = "저장 집계 기준 ";

    public static boolean validSelection(List<String> selection, List<SalesReportSummaryFact> facts) {
        if (selection == null || selection.size() < MIN_SELECTED || selection.size() > MAX_SELECTED) {
            return false;
        }
        Set<String> allowedIds = new HashSet<>();
        facts.forEach(fact -> allowedIds.add(fact.id()));
        return selection.stream().allMatch(allowedIds::remove);
    }
}
