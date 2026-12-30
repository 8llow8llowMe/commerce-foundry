package com.commercefoundry.domainlayer.operationsassistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantJobSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * 운영 비서의 모델 출력이 돈 · 권한을 바꾸는 경로에 닿지 않는 구조를 고정한다 (#1848). 금지 목록이 아니라 허용 목록이다 —
 * 모델 경로에 의존을 더하면 실패하고, 쓰기가 아닌지 확인한 뒤에만 목록에 더한다.
 */
class AssistantModelBoundaryTest {

    private static final String ROOT = "com.commercefoundry.";
    private static final String CONTEXT = "com.commercefoundry.domainlayer.operationsassistant";
    /** 모델 경로가 쓰는 바깥 패키지. HTTP · DB · 메시지 · 이벤트 발행 패키지는 없다. */
    private static final Set<String> LIBRARIES = Set.of("java.lang", "java.lang.annotation", "java.lang.invoke", "java.math", "java.time", "java.time.temporal",
        "java.util", "java.util.function", "java.util.stream", "tools.jackson.databind", "com.fasterxml.jackson.annotation", "lombok",
        "org.springframework.stereotype", "org.springframework.context.annotation",
        "org.springframework.boot.autoconfigure.condition", "org.springframework.transaction.annotation");
    private static final JavaClasses MAIN = new ClassFileImporter()
        .importUrl(OperationsServiceApplication.class.getProtectionDomain().getCodeSource().getLocation());

    @Test
    void everyFeignClientTheAssistantDependsOnDirectlyIsReadOnly() {
        List<JavaClass> own = MAIN.stream().filter(type -> inContext(type) && isFeignClient(type)).toList();
        assertThat(own).as("운영 비서 Feign 클라이언트").isNotEmpty();
        assertThat(own).allSatisfy(client -> assertThat(client.reflect().getMethods()).as(client.getName()).isNotEmpty()
            .allSatisfy(method -> assertThat(httpMethods(method)).as(method.toString()).containsExactly(RequestMethod.GET)));

        assertThat(MAIN.stream().filter(AssistantModelBoundaryTest::inContext).flatMap(type -> dependencies(type).stream())
            .filter(target -> isFeignClient(target) && !inContext(target)).map(JavaClass::getName))
            .as("다른 컨텍스트의 Feign 클라이언트").isEmpty();
    }

    @Test
    void onlyTheSalesJobsReachTheModel() {
        assertThat(usersOf(AssistantModelPort.class)).containsExactlyInAnyOrder("AssistantModelProcessor", "AssistantResponsesAdapter");
        assertThat(usersOf(AssistantModelProcessor.class)).containsExactlyInAnyOrder(
            "AssistantOpenAiConfig", "AssistantSalesQuestionJobProcessor", "AssistantSalesInquiryJobProcessor");
        assertThat(MAIN.stream().filter(type -> inContext(type) && dependencies(type).stream().anyMatch(target -> target.isEquivalentTo(AiClient.class)))
            .map(AssistantModelBoundaryTest::topLevelName).collect(Collectors.toSet()))
            .containsExactlyInAnyOrder("AssistantOpenAiConfig", "AssistantResponsesAdapter");
    }

    /** ai-core 쪽 허용에 도구({@code AiTool}) · 대화 타입이 없다 — 모델에 실행 수단을 넘기려면 여기서 실패한다. */
    @Test
    void theModelPathDependsOnlyOnReadOnlyInputs() {
        // 해석 결과는 정해진 값과 날짜뿐인 record 다
        assertThat(projectDependencies("AssistantModelPort")).containsExactly("AssistantSalesInquiryInterpretation");
        assertThat(projectDependencies("AssistantSalesInquiryInterpretation")).containsExactly("CurrencyCode");
        assertThat(projectDependencies("AssistantModelProcessor")).containsExactlyInAnyOrder(
            "AssistantModelPort", "AssistantSalesQuestionEvidence", "AssistantSalesInquiryInterpretation", "JobExecution", "JobExecutionException", "CurrencyCode");
        assertThat(projectDependencies("AssistantResponsesAdapter")).containsExactlyInAnyOrder(
            "AssistantModelPort", "AssistantSalesInquiryInterpretation", "CurrencyCode", "AiClient", "AiException", "AiRequest", "AiStructuredResult");
        assertThat(projectDependencies("AssistantOpenAiConfig")).containsExactlyInAnyOrder(
            "AssistantModelProcessor", "AssistantResponsesAdapter", "AiClient", "AiProperties");
    }

    /** 모델이 고른 근거 ID 를 받는 유일한 곳. 작업 결과로 돌려줄 뿐 작업 등록 · 이벤트 발행 · 저장소에 닿지 않는다. */
    @Test
    void theJobHoldingTheModelResultOnlyReturnsIt() {
        assertThat(projectDependencies(AssistantSalesQuestionJobProcessor.class.getSimpleName())).containsExactlyInAnyOrder(
            "AssistantModelProcessor", "AssistantSalesQuestionSourceFacade", "AssistantSalesQuestionExecutionAccessPort", "AssistantSalesQuestionExecutionAccess",
            "AssistantSalesAnswerView", "AssistantSalesQuestionEvidence", "JobHandler", "JobExecution", "JobOutcome", "JobHandlerOptions", "AdminPermission");
    }

    /** 작업 처리기가 부르는 읽기 경계. 원천 Facade 가 쓰기도 가진 매출 리포트 처리기에 의존하므로 부르는 메서드까지 고정한다. */
    @Test
    void theJobOnlyReadsThroughTheSourceFacade() {
        assertThat(projectDependencies("AssistantSalesQuestionSourceFacade")).containsExactlyInAnyOrder(
            "AssistantSalesSnapshotProcessor", "AssistantSalesAnswerView", "AssistantSalesQuestionEvidence", "AssistantSalesQuestionExecutionAccess",
            "JobContextReadProcessor", "Job", "JobStatus", "JobExecution", "JobExecutionException", "JobCancelledException",
            "SalesReportStoreProcessor", "SalesReportPeriod", "CurrencyCode");
        assertThat(projectDependencies("AssistantSalesSnapshotProcessor")).containsExactlyInAnyOrder(
            "AssistantSalesQuestionEvidence", "SalesReport", "SalesReportPeriod", "CurrencyCode");

        assertThat(accessedMembers(AssistantSalesQuestionJobProcessor.class, AssistantSalesQuestionSourceFacade.class))
            .containsExactlyInAnyOrder("executionRequester", "observeQuestion");
        assertThat(accessedMembers(AssistantSalesQuestionSourceFacade.class, SalesReportStoreProcessor.class)).containsExactly("findForJobResult");
    }

    /** 문장 문의 처리기. 모델이 준 값은 기간 · 종류 · 통화를 고르는 데만 쓰이고, 숫자는 범위 합계 읽기에서만 온다. */
    @Test
    void theInquiryJobTakesNumbersOnlyFromTheRangeTotals() {
        assertThat(projectDependencies(AssistantSalesInquiryJobProcessor.class.getSimpleName())).containsExactlyInAnyOrder(
            "AssistantSalesInquiryProperties", "AssistantModelProcessor", "AssistantJobSourceFacade", "AssistantSalesInquiryAnswerProcessor",
            "AssistantSalesInquiryStorageProcessor", "AssistantSalesQuestionExecutionAccessPort", "AssistantSalesQuestionExecutionAccess",
            "AssistantSalesInquiryResultView", "SalesRangeTotals",
            "JobHandler", "JobExecution", "JobExecutionException", "JobOutcome", "JobHandlerOptions", "AdminPermission");
        assertThat(projectDependencies("AssistantJobSourceFacade")).containsExactlyInAnyOrder(
            "JobContextReadProcessor", "Job", "JobStatus", "JobExecution", "JobExecutionException", "JobCancelledException",
            "SalesReportStoreProcessor", "SalesRangeTotals");
        assertThat(projectDependencies("AssistantSalesInquiryAnswerProcessor")).containsExactlyInAnyOrder(
            "AssistantSalesInquiryInterpretation", "AssistantSalesInquiryResultView", "SalesRangeTotals", "CurrencyCode");

        assertThat(accessedMembers(AssistantSalesInquiryJobProcessor.class, AssistantJobSourceFacade.class))
            .containsExactlyInAnyOrder("runningRequester", "readSalesTotals");
        assertThat(accessedMembers(AssistantJobSourceFacade.class, SalesReportStoreProcessor.class)).containsExactly("readRangeTotals");
    }

    /** {@code origin} 과 그 중첩 타입이 {@code target} 에서 쓰는 멤버 이름 — 호출 · 메서드 참조 · 필드 접근을 모두 본다. */
    private static Set<String> accessedMembers(Class<?> origin, Class<?> target) {
        return MAIN.stream().filter(type -> topLevelName(type).equals(origin.getSimpleName()))
            .flatMap(type -> type.getAccessesFromSelf().stream()).filter(access -> access.getTargetOwner().isEquivalentTo(target))
            .map(access -> access.getTarget().getName()).collect(Collectors.toSet());
    }

    private static Set<String> usersOf(Class<?> target) {
        return MAIN.stream().filter(type -> !topLevelName(type).equals(target.getSimpleName()))
            .filter(type -> dependencies(type).stream().anyMatch(dependency -> topLevelName(dependency).equals(target.getSimpleName())))
            .map(AssistantModelBoundaryTest::topLevelName).collect(Collectors.toSet());
    }

    /** 최상위 클래스와 그 중첩 타입이 직접 의존하는 프로젝트 타입의 최상위 이름. 그 밖의 의존은 {@link #LIBRARIES} 안에 있어야 한다. */
    private static Set<String> projectDependencies(String name) {
        List<JavaClass> types = MAIN.stream().filter(type -> inContext(type) && topLevelName(type).equals(name)).toList();
        assertThat(types).as(name).isNotEmpty();
        List<JavaClass> targets = types.stream().flatMap(type -> dependencies(type).stream()).filter(target -> !target.isPrimitive()).toList();
        assertThat(targets).filteredOn(target -> !target.getName().startsWith(ROOT)).allSatisfy(target -> assertThat(LIBRARIES).contains(target.getPackageName()));
        return targets.stream().filter(target -> target.getName().startsWith(ROOT))
            .map(AssistantModelBoundaryTest::topLevelName).filter(target -> !target.equals(name)).collect(Collectors.toSet());
    }

    private static Collection<JavaClass> dependencies(JavaClass type) {
        return type.getDirectDependenciesFromSelf().stream().map(dependency -> dependency.getTargetClass().getBaseComponentType()).collect(Collectors.toSet());
    }

    private static Set<RequestMethod> httpMethods(Method method) {
        var mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        return mapping == null ? Set.of() : Arrays.stream(mapping.method()).collect(Collectors.toSet());
    }

    private static boolean inContext(JavaClass type) {
        return type.getPackageName().equals(CONTEXT) || type.getPackageName().startsWith(CONTEXT + ".");
    }

    private static boolean isFeignClient(JavaClass type) {
        return type.isAnnotatedWith(FeignClient.class);
    }

    private static String topLevelName(JavaClass type) {
        String name = type.getName().split("\\$", 2)[0];
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
