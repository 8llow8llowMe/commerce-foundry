package com.commercefoundry.apigateway.route;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Gateway 라우트 대상 서비스와 개발 배포 단계의 Eureka UP 확인 목록이 어긋나지 않는지 본다 (#1243).
 *
 * <p>배포 셸({@code Jenkinsfile.backend-common.groovy} 의 {@code verifyDevRegistry})은 Gateway 배포 때 기대 앱 목록 전체를,
 * 서비스 배포 때 자기 이름 하나를 확인한다. 새 라우트 대상 서비스를 {@link ServiceRoute} 에만 추가하고 셸 목록을 빠뜨리면
 * 배포는 그 서비스의 등록 누락을 보지 못한 채 성공한다. 이 테스트는 그 어긋남을 저장소 안에서 먼저 실패시킨다.
 * 배포 구성은 읽기만 하고 바꾸지 않는다. 실패 메시지는 서비스 ID와 고정 코드로만 만든다.
 *
 * <p>읽는 파일은 {@code backend/} 밖(저장소 루트)이라 {@code build.gradle} 의 test 입력으로 선언하지 않는다 — CI 모듈 선택
 * ({@code .github/scripts/backend-ci-matrix.py})이 {@code '../'} 참조를 풀 수 없어 모든 PR 을 전 모듈로 돌리게 된다.
 * CI 는 {@code --no-build-cache} 로 돌므로 api-gateway 가 선택되면 항상 다시 읽는다. 로컬은 {@code cleanTest} 로 확인한다.
 */
class GatewayDeployRegistryDriftTest {

    /** Gradle 테스트 작업 디렉터리(모듈 디렉터리) 기준 저장소 루트. {@code build.gradle} 이 아래 파일을 test 입력으로 선언한다. */
    private static final Path REPO_ROOT = Path.of("../../..");
    private static final Path DEPLOY_PIPELINE = REPO_ROOT.resolve("Jenkinsfile.backend-common.groovy");

    private static final Pattern REGISTRY_FUNCTION = Pattern.compile(
        "^verifyDevRegistry\\(\\)\\s*\\{\\n(.*?)^}", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern GATEWAY_EXPECTED = Pattern.compile(
        "^\\s*api-gateway\\)\\s*expected=\\(([^)]*)\\)", Pattern.MULTILINE);
    private static final Pattern SERVICE_CASE = Pattern.compile(
        "^\\s*([a-z0-9-]+(?:\\|[a-z0-9-]+)+)\\)\\s*\\n\\s*expected=\\(\"\\$\\{service_name\\^\\^}\"\\)", Pattern.MULTILINE);
    private static final Pattern COMPOSE_SERVICE_NAME = Pattern.compile(
        "^\\s*composeServiceName\\s*:\\s*'([^']+)'", Pattern.MULTILINE);

    @Test
    @DisplayName("Gateway 배포의 Eureka 확인 목록은 ServiceRoute 대상 서비스와 정확히 같다")
    void gatewayDeployChecksEveryRoutedService() throws IOException {
        RegistryLists lists = RegistryLists.parse(readDeployPipeline());

        requireSameServices("GATEWAY_REGISTRY_LIST", routedEurekaNames(), lists.gatewayExpected());
    }

    @Test
    @DisplayName("서비스 배포의 Eureka 확인 분기는 ServiceRoute 대상 서비스와 정확히 같다")
    void serviceDeployChecksItsOwnRegistration() throws IOException {
        RegistryLists lists = RegistryLists.parse(readDeployPipeline());

        Set<String> serviceCase = new LinkedHashSet<>();
        lists.serviceCase().forEach(name -> serviceCase.add(name.toUpperCase(Locale.ROOT)));
        requireSameServices("SERVICE_REGISTRY_CASE", routedEurekaNames(), serviceCase);
    }

    @Test
    @DisplayName("실제 배포 셸의 Gateway 목록에는 중복 이름이 없다")
    void gatewayDeployListHasNoDuplicates() throws IOException {
        assertThat(RegistryLists.parse(readDeployPipeline()).gatewayDuplicates()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(ServiceRoute.class)
    @DisplayName("라우트 대상 서비스마다 배포 잡이 있고 Compose 서비스 이름이 Eureka 확인 분기 이름과 같다")
    void eachRoutedServiceHasDeployJobWithMatchingComposeName(ServiceRoute route) throws IOException {
        // 배포 셸은 COMPOSE_SERVICE 에서 -dev 를 뗀 이름으로 분기한다. 이름이 다르면 확인 없이 return 0 으로 지나간다.
        Path job = REPO_ROOT.resolve("Jenkinsfile-" + route.getServiceId());
        if (!Files.isRegularFile(job)) {
            throw failure(route.getServiceId(), "DEPLOY_JOB_MISSING");
        }
        Matcher matcher = COMPOSE_SERVICE_NAME.matcher(Files.readString(job, StandardCharsets.UTF_8));
        if (!matcher.find() || !route.getServiceId().equals(matcher.group(1))) {
            throw failure(route.getServiceId(), "DEPLOY_COMPOSE_NAME_MISMATCH");
        }
    }

    // ── 파서 · 비교 자체의 회귀 ─────────────────────────────────

    @Test
    @DisplayName("합성 셸에서 Gateway 목록이 서비스 하나를 빠뜨리면 그 서비스 ID와 고정 코드로만 실패한다")
    void reportsServiceMissingFromSyntheticGatewayList() {
        RegistryLists lists = RegistryLists.parse(syntheticShell(
            "AUTH-SERVICE PRODUCT-SERVICE ORDER-SERVICE PAYMENT-SERVICE DELIVERY-SERVICE SUPPORT-SERVICE", allServiceIds()));

        assertThatThrownBy(() -> requireSameServices("GATEWAY_REGISTRY_LIST", routedEurekaNames(), lists.gatewayExpected()))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("GATEWAY_REGISTRY_LIST missing=[OPERATIONS-SERVICE] unexpected=[]")
            .hasNoCause();
    }

    @Test
    @DisplayName("합성 셸에서 서비스 분기 이름이 다르면 누락과 예상 밖 이름을 함께 알린다")
    void reportsNameMismatchInSyntheticServiceCase() {
        String services = allServiceIds().replace("support-service", "supports-service");
        RegistryLists lists = RegistryLists.parse(syntheticShell(String.join(" ", routedEurekaNames()), services));

        Set<String> serviceCase = new LinkedHashSet<>();
        lists.serviceCase().forEach(name -> serviceCase.add(name.toUpperCase(Locale.ROOT)));
        assertThatThrownBy(() -> requireSameServices("SERVICE_REGISTRY_CASE", routedEurekaNames(), serviceCase))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("SERVICE_REGISTRY_CASE missing=[SUPPORT-SERVICE] unexpected=[SUPPORTS-SERVICE]")
            .hasNoCause();
    }

    @Test
    @DisplayName("합성 셸에서 Gateway 목록의 중복 이름도 실패로 본다")
    void rejectsDuplicateInSyntheticGatewayList() {
        RegistryLists lists = RegistryLists.parse(syntheticShell(
            String.join(" ", routedEurekaNames()) + " AUTH-SERVICE", allServiceIds()));

        assertThat(lists.gatewayDuplicates()).containsExactly("AUTH-SERVICE");
    }

    @Test
    @DisplayName("verifyDevRegistry 함수나 기대 목록을 찾지 못하면 고정 코드로 실패한다")
    void failsClosedWhenShellShapeChanges() {
        assertThatThrownBy(() -> RegistryLists.parse("verifyDevRegistry() {\n  return 0\n}\n"))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("deploy-shell GATEWAY_REGISTRY_LIST_UNREADABLE");
        assertThatThrownBy(() -> RegistryLists.parse("echo none\n"))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("deploy-shell REGISTRY_FUNCTION_UNREADABLE");
    }

    // ── 도우미 ─────────────────────────────────────────────────

    private static String readDeployPipeline() throws IOException {
        if (!Files.isRegularFile(DEPLOY_PIPELINE)) {
            throw failure("deploy-shell", "DEPLOY_PIPELINE_MISSING");
        }
        return Files.readString(DEPLOY_PIPELINE, StandardCharsets.UTF_8);
    }

    /** Eureka 는 앱 이름을 대문자로 노출한다. 배포 셸도 대문자로 비교한다. */
    private static Set<String> routedEurekaNames() {
        Set<String> names = new LinkedHashSet<>();
        Arrays.stream(ServiceRoute.values()).forEach(route -> names.add(route.getServiceId().toUpperCase(Locale.ROOT)));
        return names;
    }

    private static String allServiceIds() {
        return String.join("|", Arrays.stream(ServiceRoute.values()).map(ServiceRoute::getServiceId).toList());
    }

    private static void requireSameServices(String code, Set<String> routed, Set<String> deployChecked) {
        Set<String> missing = new TreeSet<>(routed);
        missing.removeAll(deployChecked);
        Set<String> unexpected = new TreeSet<>(deployChecked);
        unexpected.removeAll(routed);
        if (!missing.isEmpty() || !unexpected.isEmpty()) {
            throw new AssertionError(code + " missing=" + missing + " unexpected=" + unexpected);
        }
    }

    private static AssertionError failure(String subject, String code) {
        return new AssertionError(subject + " " + code);
    }

    private static String syntheticShell(String gatewayExpected, String serviceCase) {
        return """
            verifyDevRegistry() {
              case "${service_name}" in
                api-gateway) expected=(%s) ;;
                %s)
                  expected=("${service_name^^}")
                  ;;
                *) return 0 ;;
              esac
            }
            """.formatted(gatewayExpected, serviceCase).stripIndent();
    }

    private record RegistryLists(Set<String> gatewayExpected, List<String> gatewayDuplicates, List<String> serviceCase) {

        static RegistryLists parse(String source) {
            Matcher function = REGISTRY_FUNCTION.matcher(source);
            if (!function.find()) {
                throw failure("deploy-shell", "REGISTRY_FUNCTION_UNREADABLE");
            }
            String body = function.group(1);

            Matcher gateway = GATEWAY_EXPECTED.matcher(body);
            if (!gateway.find()) {
                throw failure("deploy-shell", "GATEWAY_REGISTRY_LIST_UNREADABLE");
            }
            Set<String> expected = new LinkedHashSet<>();
            List<String> duplicates = new ArrayList<>();
            for (String name : gateway.group(1).trim().split("\\s+")) {
                if (!name.isEmpty() && !expected.add(name)) {
                    duplicates.add(name);
                }
            }

            Matcher services = SERVICE_CASE.matcher(body);
            if (!services.find()) {
                throw failure("deploy-shell", "SERVICE_REGISTRY_CASE_UNREADABLE");
            }
            return new RegistryLists(expected, duplicates, List.of(services.group(1).split("\\|")));
        }
    }
}
