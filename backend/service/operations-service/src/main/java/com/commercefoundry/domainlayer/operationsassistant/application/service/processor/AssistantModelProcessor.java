package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Failure;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 모델에는 검증된 집계나 접수한 질문만 보내고, 결과에는 서버가 발급한 근거 ID 나 정해진 해석 값만 남긴다. */
public final class AssistantModelProcessor {

    private final AssistantModelPort model;

    public AssistantModelProcessor(AssistantModelPort model) {
        this.model = model;
    }

    public List<String> selectSalesFacts(AssistantSalesQuestionEvidence evidence, JobExecution execution) {
        String currency = evidence.currency().name();
        List<Fact> facts = new ArrayList<>();
        facts.add(new Fact("period-total", amount(currency, evidence.periodNetSales())));
        for (var day : evidence.dailyNetSales()) {
            facts.add(new Fact("day-" + day.date(), amount(currency, day.netAmount())));
        }
        return select(Task.NET_SALES, facts, execution);
    }

    public List<String> select(Task task, List<Fact> facts, JobExecution execution) {
        try {
            var tier = model.classify(task, execution.jobId());
            if (!task.matches(tier)) {
                throw new Failure(Failure.Reason.INVALID_CLASSIFICATION, false);
            }
            execution.checkpoint(70, "운영 비서 작업 분류를 확인했습니다.");
            return model.selectFacts(task, tier, facts, execution.jobId());
        } catch (Failure failure) {
            throw executionFailure(failure);
        }
    }

    /** 매출 문장 문의 해석. 모델 호출은 한 번이고, 답에 쓸 숫자 · 문장은 받지 않는다. */
    public AssistantSalesInquiryInterpretation interpretSalesQuestion(String question, LocalDate askedOn, JobExecution execution) {
        try {
            return model.interpretSalesQuestion(question, askedOn, execution.jobId());
        } catch (Failure failure) {
            throw executionFailure(failure);
        }
    }

    private static JobExecutionException executionFailure(Failure failure) {
        return new JobExecutionException("ASSISTANT_AI_" + failure.reason().name(), failure.retryable());
    }

    /** 천 단위로 끊는다. 이어 쓴 숫자는 전송 전 개인정보 마스킹이 전화번호로 보고 가려 모델이 금액을 받지 못한다(예: 15000000). */
    private static String amount(String currency, long minorUnits) {
        return currency + " " + String.format(Locale.ROOT, "%,d", minorUnits);
    }
}
