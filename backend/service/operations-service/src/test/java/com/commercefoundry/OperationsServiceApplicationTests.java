package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity.AiUsageMonthEntity;
import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageMonthRepository;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageSettleResult;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageMeterUseCase;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.domainlayer.job.adapter.in.event.JobRunEventListener;
import com.commercefoundry.domainlayer.job.adapter.in.scheduler.JobLeaseExpiryScheduler;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.notification.application.port.out.OrderOutboxObservationPort;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.scheduler.AssistantFindingScanScheduler;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesQuestionSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingExplanationFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesInquiryFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.OnboardingProperties;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.messaging.outbox.OutboxStore;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 컨텍스트 로딩 게이트. test 프로파일(H2, Eureka 꺼짐)에서 빈 정의가 끝까지 조립되는지와 Swagger 노출 범위를 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OperationsServiceApplicationTests {

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void orderOutboxObservationIsOffByDefault() {
        assertThat(applicationContext.getEnvironment().getProperty("operations.notifications.order-outbox-alert.enabled", Boolean.class)).isFalse();
        assertThat(applicationContext.getBeansOfType(OrderOutboxObservationPort.class)).isEmpty();
    }

    @Test
    @DisplayName("운영 비서 미출고 · 미처리 반품 · 결제 결과 미확정 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증 탐지(#224)는 기본 OFF — 스케줄러 · 전용 스레드 빈이 없고, 실행 경로(UseCase)와 기본 설정은 조립된다")
    void assistantFindingScanIsOffByDefault() {
        Environment environment = applicationContext.getEnvironment();

        assertThat(environment.getProperty("operations.assistant.findings.scan.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.overdue-fulfillment.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.unresolved-return.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.payment-unknown-stuck.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.repeated-cancellation.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.high-value-order.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.shared-shipping-address.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("operations.assistant.findings.payment-failure-spike.enabled", Boolean.class)).isFalse();
        assertThat(applicationContext.getBeanNamesForType(AssistantFindingScanScheduler.class)).isEmpty();
        assertThat(applicationContext.containsBean("assistantFindingScanTaskScheduler")).isFalse();
        assertThat(applicationContext.getBeanNamesForType(AssistantFindingScanSchedulerUseCase.class)).hasSize(1);
        var properties = applicationContext.getBean(AssistantFindingProperties.class);
        assertThat(properties.scan()).isEqualTo(new AssistantFindingProperties.Scan(false, Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(5)));
        assertThat(properties.overdueFulfillment()).isEqualTo(new AssistantFindingProperties.OverdueFulfillment(
            false, Duration.ofHours(48), Duration.ofDays(31), 50, 10, Duration.ZERO));
        assertThat(properties.unresolvedReturn()).isEqualTo(new AssistantFindingProperties.UnresolvedReturn(
            false, Duration.ofHours(48), Duration.ofHours(24), Duration.ofDays(31), 50, 10, Duration.ZERO));
        assertThat(properties.paymentUnknownStuck()).isEqualTo(new AssistantFindingProperties.PaymentUnknownStuck(false, Duration.ofHours(1), Duration.ofDays(90)));
        assertThat(properties.repeatedCancellation()).isEqualTo(new AssistantFindingProperties.RepeatedCancellation(false, Duration.ofDays(30), 3, Duration.ZERO));
        assertThat(properties.highValueOrder()).isEqualTo(new AssistantFindingProperties.HighValueOrder(false, Duration.ofDays(31), 1_000_000L, 100_000L, Duration.ZERO));
        assertThat(properties.sharedShippingAddress()).isEqualTo(new AssistantFindingProperties.SharedShippingAddress(false, Duration.ofDays(30), 3, Duration.ZERO));
        assertThat(properties.paymentFailureSpike()).isEqualTo(new AssistantFindingProperties.PaymentFailureSpike(false, Duration.ofHours(1), 10, 50, Duration.ZERO));
    }


    @Autowired
    private MockMvcTester mockMvc;

    @Autowired
    private OnboardingProperties onboardingProperties;

    @Test
    @DisplayName("국내 배송비 투어가 운영자 온보딩 허용 목록에 배포 버전으로 등록된다")
    void shippingDomesticTourIsConfigured() {
        assertThat(onboardingProperties.find("shipping-domestic"))
            .contains(new OnboardingProperties.Guide("shipping-domestic", 1));
    }

    @Test
    @DisplayName("컨텍스트가 뜨고 global.config 가 import 한 공통 빈이 조립된다")
    void contextLoads() {
        assertThat(applicationContext.getBeanNamesForType(SnowflakeIdGenerator.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(JPAQueryFactory.class)).hasSize(1);
        assertThat(applicationContext.containsBean("jpaAuditingHandler")).isTrue();
        assertThat(applicationContext.getBeansOfType(GroupedOpenApi.class).values())
            .extracting(GroupedOpenApi::getGroup)
            .containsExactlyInAnyOrder("customer", "admin");
    }

    /**
     * 처리기는 플래그와 무관하게 배포 구성에 등록된다 — 공개 접수를 켜기 전에 같은 Kafka 그룹의 모든 워커가 이 종류를 처리할 수 있어야 한다.
     * 플래그가 꺼진 기본 구성에서는 접수가 등록 전에 거절돼 처리할 질문 행이 생기지 않는다.
     */
    @Test
    @DisplayName("운영 비서 질문 처리기(#224)는 REPORT_READ · 시도 2회로 항상 등록되고, 접수 플래그 기본 OFF 에서는 작업 행 없이 503(OPERATIONS_ASSISTANT_502)이다")
    void assistantQuestionHandlerIsRegisteredWhileSubmissionStaysOff() {
        var assistant = applicationContext.getBean(AssistantSalesQuestionFacade.class);
        var handlers = applicationContext.getBean(JobHandlerProcessor.class);
        var jobProperties = applicationContext.getBean(JobProperties.class);
        var registration = applicationContext.getBean(JobRegistrationProcessor.class);
        var requester = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-requester", Instant.parse("2026-12-01T01:00:00Z"));

        assertThat(applicationContext.getEnvironment().getProperty("operations.assistant.question-submission-enabled", Boolean.class)).isFalse();
        assertThat(applicationContext.getBean(OperationsAssistantProperties.class).questionSubmissionEnabled()).isFalse();
        assertThat(jobProperties.worker().enabled()).isTrue();
        assertThat(applicationContext.getBeansOfType(AssistantSalesQuestionJobProcessor.class)).hasSize(1);
        assertThat(handlers.find(AssistantSalesQuestionFacade.JOB_TYPE)).hasValueSatisfying(registered -> {
            assertThat(registered.handler()).isInstanceOf(AssistantSalesQuestionJobProcessor.class);
            assertThat(registered.permission()).isEqualTo(AdminPermission.REPORT_READ);
            assertThat(registered.handler().displayName()).isEqualTo("매출 질문 확인");
            assertThat(registered.options()).isEqualTo(new JobHandlerOptions(null, 2, null, null).orDefaults(jobProperties.defaultHandlerOptions()));
            assertThat(registered.options().maxAttempts()).isNotEqualTo(jobProperties.retry().maxAttempts());
        });
        // 작업 목록 · 상세는 REPORT_READ 보유자에게 이 종류를 연다(요청자 범위는 저장소가 거른다)
        assertThat(handlers.readableTypes(Set.of(AdminPermission.REPORT_READ))).contains(AssistantSalesQuestionFacade.JOB_TYPE);
        assertThat(handlers.readableTypes(Set.of(AdminPermission.INVENTORY_READ))).doesNotContain(AssistantSalesQuestionFacade.JOB_TYPE);

        var key = new UUID(0L, 501L);
        var command = new AssistantSalesQuestionSubmitCommand(key.toString(), "DAILY", "2020-01-12", "KRW", "502");
        assertThatThrownBy(() -> assistant.submit(requester, command)).isInstanceOfSatisfying(AssistantSalesQuestionException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE));
        var request = assistant.toJobRequest(requester, assistant.prepare(requester,
            new Question(SalesReportPeriod.Type.DAILY, LocalDate.of(2020, 1, 12), CurrencyCode.KRW, 502L, key)));
        assertThat(registration.findActiveByDedupKey(request.type(), request.dedupKey())).isEmpty();
    }

    @Test
    @DisplayName("매출 문장 문의 처리기는 AI 구성이 없어도 REPORT_READ · 시도 2회 · 한 번에 하나로 등록되고, 플래그 기본 OFF 에서는 작업 행 없이 503(OPERATIONS_ASSISTANT_502)이다")
    void salesInquiryHandlerIsRegisteredWhileSubmissionStaysOff() {
        var handlers = applicationContext.getBean(JobHandlerProcessor.class);
        var jobProperties = applicationContext.getBean(JobProperties.class);
        var requester = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-requester", Instant.parse("2026-12-01T01:00:00Z"));
        String key = new UUID(0L, 503L).toString();

        assertThat(applicationContext.getEnvironment().getProperty("operations.assistant.sales-inquiry.enabled", Boolean.class)).isFalse();
        assertThat(applicationContext.getBean(AssistantSalesInquiryProperties.class).enabled()).isFalse();
        assertThat(handlers.find(AssistantSalesInquiryJobProcessor.JOB_TYPE)).hasValueSatisfying(registered -> {
            assertThat(registered.handler()).isInstanceOfSatisfying(AssistantSalesInquiryJobProcessor.class,
                handler -> assertThat(handler.modelAvailable()).isFalse());
            assertThat(registered.permission()).isEqualTo(AdminPermission.REPORT_READ);
            assertThat(registered.handler().displayName()).isEqualTo("매출 문장 문의");
            assertThat(registered.options()).isEqualTo(new JobHandlerOptions(null, 2, null, 1).orDefaults(jobProperties.defaultHandlerOptions()));
        });

        var inquiries = applicationContext.getBean(AssistantSalesInquiryFacade.class);
        assertThatThrownBy(() -> inquiries.submit(requester, new AssistantSalesInquirySubmitCommand(key, "지난달 순매출")))
            .isInstanceOfSatisfying(AssistantSalesQuestionException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE));
        assertThat(applicationContext.getBean(JobRegistrationProcessor.class)
            .findActiveByDedupKey(AssistantSalesInquiryJobProcessor.JOB_TYPE, "assistant-sales-inquiry:71:" + key)).isEmpty();
    }

    @Test
    @DisplayName("탐지 결과 설명 처리기는 AI 구성이 없어도 REPORT_READ · 시도 2회 · 한 번에 하나로 등록되고, 플래그 기본 OFF 에서는 작업 행 없이 503(ASSISTANT_FINDING_502)이다")
    void findingExplanationHandlerIsRegisteredWhileSubmissionStaysOff() {
        var handlers = applicationContext.getBean(JobHandlerProcessor.class);
        var jobProperties = applicationContext.getBean(JobProperties.class);
        var requester = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-requester", Instant.parse("2026-12-01T01:00:00Z"));
        String key = new UUID(0L, 504L).toString();

        assertThat(applicationContext.getEnvironment().getProperty("operations.assistant.finding-explanation.enabled", Boolean.class)).isFalse();
        assertThat(applicationContext.getBean(AssistantFindingExplanationProperties.class).enabled()).isFalse();
        assertThat(handlers.find(AssistantFindingExplanationJobProcessor.JOB_TYPE)).hasValueSatisfying(registered -> {
            assertThat(registered.handler()).isInstanceOfSatisfying(AssistantFindingExplanationJobProcessor.class,
                handler -> assertThat(handler.modelAvailable()).isFalse());
            assertThat(registered.permission()).isEqualTo(AdminPermission.REPORT_READ);
            assertThat(registered.handler().displayName()).isEqualTo("탐지 결과 설명");
            assertThat(registered.options()).isEqualTo(new JobHandlerOptions(null, 2, null, 1).orDefaults(jobProperties.defaultHandlerOptions()));
        });

        var explanations = applicationContext.getBean(AssistantFindingExplanationFacade.class);
        assertThatThrownBy(() -> explanations.submit(requester, new AssistantFindingExplanationSubmitCommand(key, "OVERDUE_FULFILLMENT")))
            .isInstanceOfSatisfying(AssistantFindingException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(AssistantFindingErrorCode.EXPLANATION_UNAVAILABLE));
        assertThat(applicationContext.getBean(JobRegistrationProcessor.class)
            .findActiveByDedupKey(AssistantFindingExplanationJobProcessor.JOB_TYPE, "assistant-finding-explanation:71:" + key)).isEmpty();
    }

    @Test
    @DisplayName("업무 시각 Clock 은 UTC 하나이고, 리스 만료 판정이 쓸 @Scheduled 처리기가 켜져 있다")
    void clockAndSchedulingAreConfigured() {
        assertThat(applicationContext.getBeanNamesForType(Clock.class)).hasSize(1);
        assertThat(applicationContext.getBean(Clock.class).getZone()).isEqualTo(ZoneOffset.UTC);
        assertThat(applicationContext.containsBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)).isTrue();
    }

    @Test
    @DisplayName("작업 실행 스레드는 core = max = concurrency(2) · 큐 0 이고, heartbeat 스케줄러는 스레드 하나다")
    void jobWorkerExecutorsAreSized() {
        ThreadPoolTaskExecutor executor = applicationContext.getBean("jobWorkerTaskExecutor", ThreadPoolTaskExecutor.class);
        ThreadPoolTaskScheduler leaseScheduler = applicationContext.getBean("jobLeaseTaskScheduler", ThreadPoolTaskScheduler.class);

        assertThat(executor.getCorePoolSize()).isEqualTo(2);
        assertThat(executor.getMaxPoolSize()).isEqualTo(2);
        assertThat(executor.getQueueCapacity()).isZero();
        assertThat(executor.getThreadNamePrefix()).isEqualTo("job-worker-");
        assertThat(leaseScheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(1);
    }

    /**
     * 작업 워커 전용 실행기 · 스케줄러 빈이 Boot 기본 빈을 밀어내지 않는다 — {@code applicationTaskExecutor} 는 Executor 빈이 하나라도 있으면,
     * {@code taskScheduler} 는 TaskScheduler 빈이 하나라도 있으면 빠지는 조건이다. 밀려나면 {@code @Scheduled} 만료 판정이 heartbeat 스레드를 같이 쓴다.
     */
    @Test
    @DisplayName("Boot 기본 applicationTaskExecutor · taskScheduler 가 그대로 있고, 리스 만료 판정은 그 스케줄러에서 설정 주기(test 200ms)로 돈다")
    void bootDefaultsSurviveAndLeaseSweepIsScheduled() {
        assertThat(applicationContext.containsBean("applicationTaskExecutor")).as("applicationTaskExecutor").isTrue();
        assertThat(applicationContext.containsBean("taskScheduler")).as("taskScheduler").isTrue();
        assertThat(applicationContext.getBean("taskScheduler")).isNotSameAs(applicationContext.getBean("jobLeaseTaskScheduler"));

        List<FixedDelayTask> sweeps = applicationContext.getBeansOfType(ScheduledTaskHolder.class).values().stream()
            .flatMap(holder -> holder.getScheduledTasks().stream())
            .map(ScheduledTask::getTask)
            .filter(FixedDelayTask.class::isInstance)
            .map(FixedDelayTask.class::cast)
            .filter(task -> task.toString().contains(JobLeaseExpiryScheduler.class.getName()))
            .toList();
        assertThat(sweeps).hasSize(1);
        assertThat(sweeps.getFirst().getIntervalDuration()).isEqualTo(Duration.ofMillis(200));
        assertThat(sweeps.getFirst().getInitialDelayDuration()).isEqualTo(Duration.ofMillis(100));
    }

    @Test
    @DisplayName("메시징이 꺼져 있어도 outbox 저장소는 조립되고, 실행 신호 리스너는 만들지 않는다 — 컨텍스트를 재시작해도 컨슈머가 뜨지 않는다")
    void outboxStoreIsWiredAndListenerIsAbsent() {
        assertThat(applicationContext.getBeanNamesForType(OutboxStore.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(JobRunEventListener.class)).isEmpty();
        assertThat(applicationContext.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("job-runner")).isNull();
    }

    @Test
    @DisplayName("서비스 이름 · 포트 · 스키마가 service-inventory.md 와 같다")
    void serviceIdentity() {
        Environment environment = applicationContext.getEnvironment();

        assertThat(environment.getProperty("spring.application.name")).isEqualTo("operations-service");
        assertThat(environment.getProperty("server.port")).isEqualTo("8086");
        assertThat(environment.getProperty("spring.jpa.properties.hibernate.default_schema")).isEqualTo("operations");
    }

    /** 키에 오타가 있으면 Hibernate 가 조용히 무시한다. yml 값이 아니라 실제로 만들어진 SessionFactory 의 설정을 본다. */
    @Test
    @DisplayName("Hibernate IN 절 파라미터 패딩이 켜져 있다 (coding-conventions.md §9-6)")
    void inClauseParameterPaddingIsEnabled() {
        SessionFactoryImplementor sessionFactory = applicationContext.getBean(EntityManagerFactory.class).unwrap(SessionFactoryImplementor.class);

        assertThat(sessionFactory.getSessionFactoryOptions().inClauseParameterPaddingEnabled()).isTrue();
    }

    /** 키 이름 · 들여쓰기가 틀려도 오류 없이 드라이버 기본값(true)으로 돈다. yml 값이 아니라 실제로 만들어진 커넥션 풀이 드라이버에 넘기는 속성을 본다. */
    @Test
    @DisplayName("커넥션 풀이 드라이버에 logServerErrorDetail=false 를 넘긴다 — 제약 위반 로그에 행 값(DETAIL)이 실리지 않는다 (coding-conventions.md §8)")
    void driverOmitsServerErrorDetail() {
        HikariDataSource dataSource = applicationContext.getBean(HikariDataSource.class);

        assertThat(dataSource.getDataSourceProperties()).containsEntry("logServerErrorDetail", "false");
    }

    @Test
    @DisplayName("헬스 체크는 상태만 낸다 — DB 같은 구성 요소 상세를 싣지 않는다")
    void healthExposesStatusOnly() {
        MvcTestResult result = mockMvc.get().uri("/actuator/health").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("UP");
        assertThat(result).bodyJson().doesNotHavePath("$.components").doesNotHavePath("$.details");
    }

    @Test
    @DisplayName("헬스 구성 요소 경로도 닫혀 있다 — show-components 기본값(never)에서는 루트가 아닌 헬스 경로가 404 다")
    void healthComponentPathIsClosed() {
        // DataSource 가 있으니 db 기여자는 있다. 숨겨져서 404 이고, 구성 요소를 보이게 바꾸면 이 경로가 열린다
        assertThat(mockMvc.get().uri("/actuator/health/db")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/configprops", "/actuator/beans", "/actuator/info"})
    @DisplayName("actuator 는 health 만 노출한다 — local 은 .env 값이 Environment 에 그대로 들어 있다")
    void actuatorExposesHealthOnly(String path) {
        assertThat(mockMvc.get().uri(path)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v3/api-docs", "/v3/api-docs/customer", "/v3/api-docs/admin", "/swagger-ui/index.html", "/webjars/swagger-ui/index.html"})
    @DisplayName("Swagger 는 기본 닫힘이다 — 프로파일이 빠진 배포 환경에서 문서가 열리지 않는다")
    void swaggerIsClosedByDefault(String path) {
        assertThat(mockMvc.get().uri(path)).hasStatus(HttpStatus.NOT_FOUND);
    }

    /**
     * AI 원장 설정(test yml)이 바인딩되고, 예약 → 정산의 JPQL 조건부 UPDATE 가 H2 에서도 돈다. 동시성 · 유니크 키 경합은 {@code AiUsageLedgerPostgresTest}(PostgreSQL).
     * 단가 test-small = 입력 1 · 출력 5 USD/MTok — 입력 20자 · 최대 출력 100 의 예상치는 10 + 500 = 510 micro.
     */
    @Test
    @DisplayName("AI 원장 — 예약은 월 행을 만들어 예상치를 쥐고, 정산은 실측으로 옮기며 두 번째 정산은 반영하지 않는다 (H2)")
    void aiUsageReserveAndSettleRoundTrip() {
        AiUsageMeterUseCase meter = applicationContext.getBean(AiUsageMeterUseCase.class);
        AiUsageMonthRepository months = applicationContext.getBean(AiUsageMonthRepository.class);

        AiUsageReservation reservation = meter.reserve(new AiUsageReserveCommand("context-test", null, "job:1", "test-small", 100, 20, 0, false));
        long reservedBefore = months.findByPeriod(reservation.period()).orElseThrow().getReservedMicros();
        AiUsageSettleCommand completed = new AiUsageSettleCommand(
            reservation.callId(), AiUsageStatus.COMPLETED, new AiTokenUsage(10, 10, 0, 0), null, null, null, "msg_context", 5
        );

        AiUsageSettleResult first = meter.settle(completed);
        AiUsageSettleResult second = meter.settle(completed);

        assertThat(reservation.estimateCostMicros()).isEqualTo(510L);
        assertThat(first.applied()).isTrue();
        assertThat(first.costMicros()).isEqualTo(60L);
        assertThat(second.applied()).isFalse();
        AiUsageMonthEntity month = months.findByPeriod(reservation.period()).orElseThrow();
        assertThat(month.getReservedMicros()).isEqualTo(reservedBefore - 510L + 60L);
        assertThat(month.getLimitMicrosSnapshot()).isEqualTo(10_000_000L);
    }

    @Test
    @DisplayName("AI 원장 — 인터럽트 플래그가 켜진 스레드에서도 정산(NOT_SENT)이 실제 커넥션 풀 · 트랜잭션으로 끝나고 플래그는 되살아난다 (H2)")
    void aiUsageSettleSurvivesInterruptFlag() {
        AiUsageMeterUseCase meter = applicationContext.getBean(AiUsageMeterUseCase.class);
        AiUsageReservation reservation = meter.reserve(new AiUsageReserveCommand("context-test", null, null, "test-small", 100, 20, 0, false));

        Thread.currentThread().interrupt();
        AiUsageSettleResult result;
        try {
            result = meter.settle(new AiUsageSettleCommand(reservation.callId(), AiUsageStatus.NOT_SENT, null, null, "BUSY", null, null, 0));
        } finally {
            assertThat(Thread.interrupted()).as("플래그를 되살렸다(여기서 내린다)").isTrue();
        }

        assertThat(result.applied()).isTrue();
        assertThat(result.costMicros()).isZero();
    }

    @Nested
    @TestPropertySource(properties = {
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        // 설정을 달리하는 Swagger 컨텍스트가 종료돼도 다른 테스트의 create-drop 스키마는 유지한다.
        "spring.datasource.url=jdbc:h2:mem:operations-swagger-opened;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
            + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations"
    })
    @DisplayName("Swagger 를 연 프로파일(local · dev)")
    class SwaggerOpened {

        @Autowired
        private MockMvcTester mockMvc;

        @ParameterizedTest
        @ValueSource(strings = {"customer", "admin"})
        @DisplayName("고객 / 어드민 그룹 문서를 내고, 요청 주소는 상대 경로 / 다")
        void servesGroupDocs(String group) {
            assertThat(mockMvc.get().uri("/v3/api-docs/" + group))
                .hasStatusOk()
                .bodyJson().extractingPath("$.servers[0].url").isEqualTo("/");
        }

        @Test
        @DisplayName("그룹 없는 기본 문서는 내지 않는다 — 그룹 경로 필터를 거치지 않아 /internal/** 까지 담기 때문이다")
        void defaultDocsAreClosed() {
            assertThat(mockMvc.get().uri("/v3/api-docs")).hasStatus(HttpStatus.NOT_FOUND);
        }

        @Test
        @DisplayName("Swagger UI 가 열린다")
        void servesSwaggerUi() {
            assertThat(mockMvc.get().uri("/swagger-ui/index.html")).hasStatusOk();
        }
    }
}
