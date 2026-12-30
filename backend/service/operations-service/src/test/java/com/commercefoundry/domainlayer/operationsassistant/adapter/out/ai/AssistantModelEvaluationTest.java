package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.SampleSource;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 비용이 드는 실제 평가 실행기. {@code -Doperations.assistant.evaluation=true} 일 때만 돈다. 주소 · 키는 환경변수로만 받고, 주소가 비면 멈춘다
 * (비워 두면 SDK 가 공식 주소를 쓴다). 원장이 메모리 H2 라 application-test.yml 의 한도 10 USD 는 실행 한 번에만 걸리고
 * 여러 번 돌린 누적은 막지 못한다 — OpenAI 프로젝트의 지출 한도를 함께 건다. 절차는 operations-assistant.md.
 */
@EnabledIfSystemProperty(named = "operations.assistant.evaluation", matches = "true")
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:operations-assistant-evaluation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false", "ai.enabled=true", "ai.provider=anthropic", "ai.api-key=unused-in-evaluation", "ai.base-url=https://ai.invalid",
    "ai.openai.model=gpt-6.1-terra", "ai.allow-insecure-loopback=true"
})
@ActiveProfiles({"test", "assistant-openai"})
class AssistantModelEvaluationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AssistantModelProcessor processor;

    @BeforeAll
    static void requireExplicitTarget() {
        assertThat(System.getenv("AI_OPENAI_BASE_URL")).as("AI_OPENAI_BASE_URL").isNotBlank();
        assertThat(System.getenv("AI_OPENAI_API_KEY") == null || System.getenv("AI_OPENAI_API_KEY").isBlank()).as("AI_OPENAI_API_KEY 가 비었다").isFalse();
    }

    @Test
    void evaluateEveryTier() {
        int repeats = Integer.getInteger("operations.assistant.evaluation.repeats", 1);
        var results = new AssistantModelEvaluation(processor, jdbc).run(AssistantModelEvaluation.cases(), repeats, 1);
        System.out.println(AssistantModelEvaluation.report(results, SampleSource.CONFIGURED_ENDPOINT));

        // 정확도의 합격선은 정하지 않았다 — 여기서는 모든 사례의 비용이 원장에 닫혔는지만 본다
        assertThat(results).filteredOn(result -> result.example().callsModel())
            .allSatisfy(result -> assertThat(result.calls()).as(result.example().id()).isPositive());
        assertThat(results).allSatisfy(result -> assertThat(result.statuses()).as(result.example().id()).doesNotContain("PENDING"));
    }
}
