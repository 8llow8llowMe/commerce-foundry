package com.commercefoundry.apigateway.route;

import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import com.netflix.discovery.shared.Application;
import com.netflix.discovery.shared.Applications;
import java.util.List;
import java.util.Locale;

/** 합성 Eureka 스냅샷을 검사한다. 실패 메시지는 기대 서비스 ID와 고정 코드로 제한한다. */
final class EurekaRegistrationSmoke {

    private EurekaRegistrationSmoke() {
    }

    static void requireRegistration(Applications registry, Service service) {
        // Eureka 의 이름 조회가 대소문자를 정규화한다.
        Application application = registry.getRegisteredApplications(service.id());
        if (application == null) {
            // 기대 그룹이 없을 때 기대 이름의 인스턴스가 다른 그룹에 속해 있는지 확인한다.
            boolean registeredUnderDifferentName = registry.getRegisteredApplications().stream()
                .flatMap(group -> group.getInstancesAsIsFromEureka().stream())
                .anyMatch(instance -> service.matchesName(instance.getAppName()));
            if (registeredUnderDifferentName) {
                throw failure(service, Failure.REGISTRATION_NAME_MISMATCH);
            }
            throw failure(service, Failure.REGISTRATION_MISSING);
        }

        // UP 필터링 전 목록을 사용해야 DOWN 인스턴스의 이름 불일치도 발견한다.
        List<InstanceInfo> instances = application.getInstancesAsIsFromEureka();
        if (instances.stream().anyMatch(instance -> !service.matchesName(instance.getAppName()))) {
            throw failure(service, Failure.REGISTRATION_NAME_MISMATCH);
        }
        // 이름에 맞는 그룹이 비어 있는 경우도 UP 인스턴스 없음으로 분류한다.
        if (instances.stream().noneMatch(instance -> instance.getStatus() == InstanceStatus.UP)) {
            throw failure(service, Failure.REGISTRATION_NOT_UP);
        }
    }

    static AssertionError failure(Service service, Failure failure) {
        return new AssertionError(service.id() + " " + failure.name());
    }

    enum Failure {
        ROUTE_LOOKUP_FAILED,
        ROUTE_ID_MISMATCH,
        ROUTE_DESTINATION_MISMATCH,
        APPLICATION_NAME_UNREADABLE,
        APPLICATION_NAME_MISMATCH,
        REGISTRATION_MISSING,
        REGISTRATION_NAME_MISMATCH,
        REGISTRATION_NOT_UP,
        SYNTHETIC_UPSTREAM_FAILED,
        ROUTING_FAILED
    }

    enum Service {
        AUTH("auth-service"),
        PRODUCT("product-service"),
        ORDER("order-service"),
        PAYMENT("payment-service"),
        DELIVERY("delivery-service"),
        OPERATIONS("operations-service"),
        SUPPORT("support-service");

        private final String id;

        Service(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }

        boolean matchesName(Object candidate) {
            return candidate instanceof String name && id.toUpperCase(Locale.ROOT).equals(name.toUpperCase(Locale.ROOT));
        }
    }
}
