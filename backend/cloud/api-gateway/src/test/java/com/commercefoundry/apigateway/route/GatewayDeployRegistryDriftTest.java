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
 * <p>배포 셸({@code Jenkinsfile.backend-common.groovy})은 확인할 서비스를 {@code dev_services} 에 정하고 {@code verifyDevRegistry} 가
 * 그 목록을 대문자로 바꿔 확인한다. Gateway 배포 때는 하류 서비스 전체, 서비스 배포 때는 자기 이름 하나다.
 * 새 라우트 대상 서비스를 {@link ServiceRoute} 에만 추가하고 셸 목록을 빠뜨리면 배포는 그 서비스의 등록 누락을 보지 못한 채 성공한다. 이 테스트는 그 어긋남을 저장소 안에서 먼저 실패시킨다.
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
    /** 확인 함수가 {@code dev_services} 를 그대로 쓰는지 본다. 끊기면 아래 목록이 맞아도 실제 확인 대상은 다르다. */
    private static final Pattern REGISTRY_EXPECTED = Pattern.compile(
        "^\\s*local -a expected=\\(\"\\$\\{dev_services\\[@]\\^\\^}\"\\)", Pattern.MULTILINE);
    private static final Pattern DEV_SERVICES_CASE = Pattern.compile(
        "^\\s*case \"\\$\\{dev_deploy_service}\" in\\n(.*?)^\\s*esac", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern GATEWAY_SERVICES = Pattern.compile(
        "^\\s*api-gateway\\)\\s*dev_services=\\(([^)]*)\\)", Pattern.MULTILINE);
    private static final Pattern SERVICE_CASE = Pattern.compile(
        "^\\s*([a-z0-9-]+(?:\\|[a-z0-9-]+)+)\\)\\s*\\n\\s*dev_services=\\(\"\\$\\{dev_deploy_service}\"\\)", Pattern.MULTILINE);
    private static final Pattern COMPOSE_SERVICE_NAME = Pattern.compile(
        "^\\s*composeServiceName\\s*:\\s*'([^']+)'", Pattern.MULTILINE);

    @Test
    @DisplayName("Gateway 배포의 Eureka 확인 목록은 ServiceRoute 대상 서비스와 정확히 같다")
    void gatewayDeployChecksEveryRoutedService() throws IOException {
        RegistryLists lists = RegistryLists.parse(readDeployPipeline());

        requireSameServices("GATEWAY_REGISTRY_LIST", routedServiceIds(), lists.gatewayServices());
    }

    @Test
    @DisplayName("서비스 배포의 Eureka 확인 분기는 ServiceRoute 대상 서비스와 정확히 같다")
    void serviceDeployChecksItsOwnRegistration() throws IOException {
        RegistryLists lists = RegistryLists.parse(readDeployPipeline());

        requireSameServices("SERVICE_REGISTRY_CASE", routedServiceIds(), Set.copyOf(lists.serviceCase()));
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
            "auth-service product-service order-service payment-service delivery-service support-service", allServiceIds()));

        assertThatThrownBy(() -> requireSameServices("GATEWAY_REGISTRY_LIST", routedServiceIds(), lists.gatewayServices()))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("GATEWAY_REGISTRY_LIST missing=[operations-service] unexpected=[]")
            .hasNoCause();
    }

    @Test
    @DisplayName("합성 셸에서 서비스 분기 이름이 다르면 누락과 예상 밖 이름을 함께 알린다")
    void reportsNameMismatchInSyntheticServiceCase() {
        String services = allServiceIds().replace("support-service", "supports-service");
        RegistryLists lists = RegistryLists.parse(syntheticShell(String.join(" ", routedServiceIds()), services));

        assertThatThrownBy(() -> requireSameServices("SERVICE_REGISTRY_CASE", routedServiceIds(), Set.copyOf(lists.serviceCase())))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("SERVICE_REGISTRY_CASE missing=[support-service] unexpected=[supports-service]")
            .hasNoCause();
    }

    @Test
    @DisplayName("합성 셸에서 Gateway 목록의 중복 이름도 실패로 본다")
    void rejectsDuplicateInSyntheticGatewayList() {
        RegistryLists lists = RegistryLists.parse(syntheticShell(
            String.join(" ", routedServiceIds()) + " auth-service", allServiceIds()));

        assertThat(lists.gatewayDuplicates()).containsExactly("auth-service");
    }

    @Test
    @DisplayName("확인 함수나 기대 목록의 형식을 읽지 못하면 고정 코드로 실패한다")
    void failsClosedWhenShellShapeChanges() {
        String shell = syntheticShell(String.join(" ", routedServiceIds()), allServiceIds());

        assertUnreadable("echo none\n", "REGISTRY_FUNCTION_UNREADABLE");
        assertUnreadable(shell.replace("${dev_services[@]^^}", "AUTH-SERVICE"), "REGISTRY_EXPECTED_UNREADABLE");
        assertUnreadable(shell.replace("case \"${dev_deploy_service}\" in", "case \"${service_name}\" in"), "DEV_SERVICES_CASE_UNREADABLE");
        assertUnreadable(shell.replace("api-gateway) dev_services=(", "api-gateway) targets=("), "GATEWAY_REGISTRY_LIST_UNREADABLE");
        assertUnreadable(shell.replace("dev_services=(\"${dev_deploy_service}\")", "dev_services=()"), "SERVICE_REGISTRY_CASE_UNREADABLE");
    }

    // ── 도우미 ─────────────────────────────────────────────────

    private static String readDeployPipeline() throws IOException {
        if (!Files.isRegularFile(DEPLOY_PIPELINE)) {
            throw failure("deploy-shell", "DEPLOY_PIPELINE_MISSING");
        }
        return Files.readString(DEPLOY_PIPELINE, StandardCharsets.UTF_8);
    }

    private static void assertUnreadable(String shell, String code) {
        assertThatThrownBy(() -> RegistryLists.parse(shell))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage("deploy-shell " + code);
    }

    private static Set<String> routedServiceIds() {
        Set<String> names = new LinkedHashSet<>();
        Arrays.stream(ServiceRoute.values()).forEach(route -> names.add(route.getServiceId()));
        return names;
    }

    private static String allServiceIds() {
        return String.join("|", routedServiceIds());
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

    private static String syntheticShell(String gatewayServices, String serviceCase) {
        return """
            dev_services=()
            if [ "${DEPLOY_ENV}" = dev ]; then
              case "${dev_deploy_service}" in
                api-gateway) dev_services=(%s) ;;
                %s)
                  dev_services=("${dev_deploy_service}") ;;
              esac
            fi
            verifyDevRegistry() {
              [ -n "${dev_services[0]:-}" ] || return 0
              local -a expected=("${dev_services[@]^^}")
            }
            """.formatted(gatewayServices, serviceCase).stripIndent();
    }

    private record RegistryLists(Set<String> gatewayServices, List<String> gatewayDuplicates, List<String> serviceCase) {

        static RegistryLists parse(String source) {
            Matcher function = REGISTRY_FUNCTION.matcher(source);
            if (!function.find()) {
                throw failure("deploy-shell", "REGISTRY_FUNCTION_UNREADABLE");
            }
            if (!REGISTRY_EXPECTED.matcher(function.group(1)).find()) {
                throw failure("deploy-shell", "REGISTRY_EXPECTED_UNREADABLE");
            }

            Matcher devServices = DEV_SERVICES_CASE.matcher(source);
            if (!devServices.find()) {
                throw failure("deploy-shell", "DEV_SERVICES_CASE_UNREADABLE");
            }
            String body = devServices.group(1);

            Matcher gateway = GATEWAY_SERVICES.matcher(body);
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
