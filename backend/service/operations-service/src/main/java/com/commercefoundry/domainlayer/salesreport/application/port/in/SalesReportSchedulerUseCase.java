package com.commercefoundry.domainlayer.salesreport.application.port.in;

import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.util.List;
import java.util.Objects;

/** 정기 매출 리포트 등록 주기 ({@code sales-report.md} §7-6). 스케줄러만 부른다. */
public interface SalesReportSchedulerUseCase {

    /**
     * 일간 · 주간 · 월간마다 설정 시각이 지난 가장 최근 완료 기간을 날짜 고정 작업으로 한 번 등록한다. 같은 기간은 중복 방지 키가 막는다.
     * 단위마다 독립이다 — 한 단위의 실패 · 락 경합이 다른 단위 등록을 막지 않는다.
     *
     * @return 단위 순서(일간 · 주간 · 월간)대로 하나씩
     */
    List<Outcome> registerDue();

    /**
     * @param period 이번 주기에 등록하려 한 기간
     * @param registration 등록 결과. 실패면 null
     * @param failure 등록 중 난 예외. 성공 · 경합이면 null
     */
    record Outcome(SalesReportPeriod period, Registration registration, RuntimeException failure) {

        public Outcome {
            Objects.requireNonNull(period, "period");
            if ((registration == null) == (failure == null)) {
                throw new IllegalArgumentException("등록 결과와 실패 중 하나만 둡니다.");
            }
        }

        public static Outcome of(SalesReportPeriod period, Registration registration) {
            return new Outcome(period, Objects.requireNonNull(registration, "registration"), null);
        }

        public static Outcome failed(SalesReportPeriod period, RuntimeException failure) {
            return new Outcome(period, null, Objects.requireNonNull(failure, "failure"));
        }
    }
}
