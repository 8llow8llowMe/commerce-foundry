package com.commercefoundry.domainlayer.salesreport.application.model;

/** 외부 모델로 보내는 후보. 서버가 저장할 문장을 담을 칸을 두지 않아 상품명이 전송 경로로 넘어가지 않게 한다. */
public record SalesReportSummaryCandidate(String id, String evidence) {
}
