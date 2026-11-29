package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto.SettlementReconcileInternalRequest;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto.SettlementReconcileInternalResponse;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * payment PG 정산 수집 · 대사 internal (#219, 허용 호출자 {@code SERVICE_operations-service}). 서킷 · 예외 변환은
 * {@code SettlementReconcileInternalResponseSupport} 가 한다(서킷 {@code payment-settlement} — 결제 관측 조회의 {@code payment-service} 서킷과 분리).
 *
 * <p>읽기 타임아웃은 yml 의 이 contextId 설정이다 — 서버 최악 처리 시간이 약 13분(claim 5초 + PG 수집 12분 + 저장 · 대사 1분)이라 기본 3초가 아니라
 * 15분이다({@code payment-guide.md} §10: 13분 이상 · payment 매출일 리스 15분 이하). 작업 워커 스레드에서만 부른다.
 */
@FeignClient(name = "${feign-client.target-services.payment-service:payment-service}", contextId = "settlementReconcileClient",
    configuration = InternalFeignClientConfiguration.class)
public interface SettlementReconcileClient {

    @PostMapping("/internal/v1/settlements/reconcile")
    Response<SettlementReconcileInternalResponse> reconcile(@RequestBody SettlementReconcileInternalRequest request);
}
