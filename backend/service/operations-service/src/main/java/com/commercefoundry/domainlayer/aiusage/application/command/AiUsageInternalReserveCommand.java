package com.commercefoundry.domainlayer.aiusage.application.command;

import java.util.Objects;

/**
 * 원장 internal API 의 예약 입력 (#222 A1) — 원격 계량 인터셉터가 보낸 예약에 호출 서비스를 붙인다. 호출 서비스는 컨트롤러가 검증된 서비스 토큰의
 * {@code iss}({@code ServicePrincipal#serviceId})에서 꺼내 문자열로만 넘긴다 — 보안 주체 타입은 application 으로 오지 않는다({@code security-guide.md} §9-4).
 *
 * @param callerService 호출 서비스 ID — 기능 허용 목록({@code operations.ai.internal.allowed-features})의 키
 * @param reservation   예약 — in-process 경로와 같은 커맨드라 같은 돈 경로({@code AiUsageMeterProcessor#reserve})를 탄다
 */
public record AiUsageInternalReserveCommand(String callerService, AiUsageReserveCommand reservation) {

    public AiUsageInternalReserveCommand {
        Objects.requireNonNull(callerService, "callerService");
        Objects.requireNonNull(reservation, "reservation");
    }
}
