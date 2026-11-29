package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto.SettlementReconcileInternalResponse;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure.Kind;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.LocalDate;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * payment 정산 대사 호출의 서킷 · 예외 변환 (선례: {@code ProductDraftGenerationInputInternalResponseSupport}). 서킷은 전용 {@code payment-settlement}
 * (yml {@code resilience4j.circuitbreaker.instances.payment-settlement}, 4xx 는 {@code ignore-exceptions})다 — 호출 한 번이 최대 15분이라
 * 결제 관측 조회의 {@code payment-service} 서킷을 흔들지 않게 나눴다. 하루 7번 부르는 작업이라 서킷이 열릴 일은 드물다.
 *
 * <ul>
 *   <li>409 — 봉투의 {@code resultCode} 가 {@code SETTLEMENT_002}(같은 매출일의 다른 실행이 진행 중 · 넘겨받음)면 {@link Kind#IN_PROGRESS}, {@code SETTLEMENT_001}(기능 꺼짐)이면
 *       {@link Kind#DISABLED}. 그 밖의 409 와 모든 4xx(날짜 범위 · 인가 · 형식 · 봉투가 깨진 경우)는 {@link Kind#REJECTED} 다.</li>
 *   <li>5xx(PG 수집 실패 {@code 003} · 시간 초과 {@code 004} 포함) · 전송 실패 · 읽기 타임아웃 · 디코딩 실패 · 서킷 열림 — {@link Kind#UNAVAILABLE}.</li>
 *   <li>2xx 인데 봉투 · 본문이 계약과 다르면(실패 봉투 · 요청과 다른 매출일 · 건수 누락 · 음수) {@link Kind#REJECTED} — 같은 응답이 다시 와도 같다.</li>
 * </ul>
 * 4xx 해석은 <b>서킷 밖</b>에서 한다 — 서킷 안에서는 {@code FeignClientException} 을 그대로 둬 업무 거절이 서킷 실패로 세지 않게 한다
 * ({@code coding-conventions.md} §10). 원격 본문 · 원인 · 메시지는 실패에 싣지 않는다 — 봉투는 코드 비교에만 쓰고 버린다.
 */
@Component
public class SettlementReconcileInternalResponseSupport {

    static final String CIRCUIT = "payment-settlement";
    static final String DISABLED_CODE = "SETTLEMENT_001";
    static final String IN_PROGRESS_CODE = "SETTLEMENT_002";
    /** 오류 본문에서 {@code resultCode} 를 읽을지 정하는 기준. 이보다 길면 파싱을 건너뛰어 거절로 본다. */
    private static final int MAX_ERROR_BODY_CHARS = 4096;
    private static final int CONFLICT = 409;

    private final CircuitBreaker circuitBreaker;
    private final ObjectMapper mapper;

    public SettlementReconcileInternalResponseSupport(CircuitBreakerRegistry registry, ObjectMapper mapper) {
        this.circuitBreaker = registry.circuitBreaker(CIRCUIT);
        this.mapper = mapper;
    }

    public <T> T call(Supplier<T> call) {
        try {
            return circuitBreaker.executeSupplier(call);
        } catch (FeignException.FeignClientException exception) {
            throw new SettlementReconcileFailure(classify(exception));
        } catch (FeignException | CallNotPermittedException exception) {
            throw new SettlementReconcileFailure(Kind.UNAVAILABLE);
        }
    }

    public SettlementReconcileQueryResult toQueryResult(Response<SettlementReconcileInternalResponse> response, LocalDate expectedSoldDate) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            throw invalid();
        }
        SettlementReconcileInternalResponse body = response.dataBody();
        if (!expectedSoldDate.toString().equals(body.soldDate()) || !nonNegative(body.itemCount()) || !nonNegative(body.mismatchCount())
            || !nonNegative(body.newMismatchCount())) {
            throw invalid();
        }
        return new SettlementReconcileQueryResult(expectedSoldDate, body.itemCount(), body.mismatchCount(), body.newMismatchCount());
    }

    private static boolean nonNegative(Long value) {
        return value != null && value >= 0;
    }

    private Kind classify(FeignException.FeignClientException exception) {
        if (exception.status() != CONFLICT) {
            return Kind.REJECTED;
        }
        String resultCode = resultCode(exception);
        if (IN_PROGRESS_CODE.equals(resultCode)) {
            return Kind.IN_PROGRESS;
        }
        if (DISABLED_CODE.equals(resultCode)) {
            return Kind.DISABLED;
        }
        return Kind.REJECTED;
    }

    /** 오류 봉투의 {@code dataHeader.resultCode}. 읽을 수 없으면 null — 값을 로그로 내지 않는다. */
    private String resultCode(FeignException exception) {
        String body = exception.contentUTF8();
        if (body == null || body.isEmpty() || body.length() > MAX_ERROR_BODY_CHARS) {
            return null;
        }
        try {
            JsonNode code = mapper.readTree(body).path("dataHeader").path("resultCode");
            return code.isString() ? code.stringValue() : null;
        } catch (JacksonException ignored) {
            return null;
        }
    }

    private static SettlementReconcileFailure invalid() {
        return new SettlementReconcileFailure(Kind.REJECTED);
    }
}
