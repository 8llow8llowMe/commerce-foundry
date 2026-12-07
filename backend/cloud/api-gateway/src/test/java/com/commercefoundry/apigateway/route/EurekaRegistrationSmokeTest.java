package com.commercefoundry.apigateway.route;

import static com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.requireRegistration;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.Service;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import com.netflix.discovery.shared.Application;
import com.netflix.discovery.shared.Applications;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class EurekaRegistrationSmokeTest {

    private static final String UNEXPECTED_NAME = "foreign-registration-fixture";

    @Test
    @DisplayName("기대 그룹이 없거나 다른 이름으로만 등록된 서비스는 누락이다")
    void absentOrUnrelatedRegistrationIsMissing() {
        assertFailure(new Applications(), "operations-service REGISTRATION_MISSING");

        Application unrelated = new Application(UNEXPECTED_NAME, List.of(instance(UNEXPECTED_NAME, InstanceStatus.UP)));
        assertFailure(registryWith(unrelated), "operations-service REGISTRATION_MISSING");
    }

    @Test
    @DisplayName("기대 이름의 인스턴스가 다른 그룹에만 속하면 등록 이름 불일치다")
    void matchingInstanceInWrongGroupHasMismatchedName() {
        Application wrongGroup = new Application(UNEXPECTED_NAME, List.of(instance("Operations-Service", InstanceStatus.UP)));
        assertFailure(registryWith(wrongGroup), "operations-service REGISTRATION_NAME_MISMATCH");
    }

    @Test
    @DisplayName("기대 그룹이 비었거나 DOWN 인스턴스만 있으면 UP 인스턴스 없음이다")
    void emptyOrDownOnlyGroupHasNoUpInstance() {
        assertFailure(registryWith(new Application("operations-service")), "operations-service REGISTRATION_NOT_UP");

        Application downOnly = new Application("operations-service", List.of(instance("OPERATIONS-SERVICE", InstanceStatus.DOWN)));
        assertFailure(registryWith(downOnly), "operations-service REGISTRATION_NOT_UP");
    }

    @Test
    @DisplayName("정상 UP 인스턴스가 있어도 같은 그룹의 이름이 다른 DOWN 인스턴스는 거절한다")
    void wrongNameIsRejectedBeforeFilteringDownInstances() {
        Application mixed = new Application("OPERATIONS-SERVICE", List.of(
            instance("operations-service", InstanceStatus.UP),
            instance(UNEXPECTED_NAME, InstanceStatus.DOWN)));
        assertFailure(registryWith(mixed), "operations-service REGISTRATION_NAME_MISMATCH");
    }

    @Test
    @DisplayName("대소문자가 다른 같은 이름의 UP 인스턴스가 하나 있으면 같은 이름의 DOWN 인스턴스도 허용한다")
    void matchingUpAndDownPassWithCanonicalizedNames() {
        Application mixed = new Application("Operations-Service", List.of(
            instance("OPERATIONS-SERVICE", InstanceStatus.UP),
            instance("operations-service", InstanceStatus.DOWN)));
        assertThatCode(() -> requireRegistration(registryWith(mixed), Service.OPERATIONS)).doesNotThrowAnyException();
    }

    private static void assertFailure(Applications registry, String message) {
        // 전체 메시지를 비교하고 원인 첨부도 검사해 관측 이름이나 인스턴스 데이터가 남지 않게 한다.
        assertThatThrownBy(() -> requireRegistration(registry, Service.OPERATIONS))
            .isExactlyInstanceOf(AssertionError.class)
            .hasMessage(message)
            .hasNoCause();
    }

    private static Applications registryWith(Application application) {
        Applications registry = new Applications();
        registry.addApplication(application);
        registry.shuffleInstances(true);
        return registry;
    }

    private static InstanceInfo instance(String name, InstanceStatus status) {
        return InstanceInfo.Builder.newBuilder()
            .setInstanceId("synthetic-instance-" + status.name())
            .setAppNameForDeser(name)
            .setHostName("synthetic-instance.invalid")
            .setHomePageUrlForDeser("http://synthetic-instance.invalid/home")
            .add("fixture-origin", "synthetic-metadata")
            .setStatus(status)
            .build();
    }
}
