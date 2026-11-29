package com.commercefoundry.global.properties;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 결제 후 고객 취소 설정 (#16 PR-2).
 *
 * @param allowWhileMaking 제작 중(MAKING) 주문도 고객이 취소할 수 있는가. 기본 false — 맞춤 제작이 들어간 뒤의 취소는 운영자가 본다
 * @param retry 환불 · 재고 복원 재시도 스케줄러
 * @param partialEnabled 결제 후 고객 부분 취소를 받는가 (#684, {@code order.cancellation.partial-enabled}). 기본 false — 켜는 순서는 {@code deploy-guide.md}
 *     "결제 후 부분 취소 켜기"다. 켜도 재시도 스케줄러가 꺼져 있으면 받지 않는다({@link #partialCancellationOpen()})
 */
@ConfigurationProperties("order.cancellation")
public record OrderCancellationProperties(
    @DefaultValue("false") boolean allowWhileMaking,
    @DefaultValue @NestedConfigurationProperty Retry retry,
    @DefaultValue("false") boolean partialEnabled
) {
    /** 바인딩은 이 생성자로만 한다 — 아래 호환 생성자(부분 취소 꺼짐)는 시험 · 직접 생성용이다. */
    @ConstructorBinding
    public OrderCancellationProperties {
        Objects.requireNonNull(retry, "retry");
    }

    /** 부분 취소 플래그 전의 생성자 호환 — 부분 취소는 꺼져 있다. */
    public OrderCancellationProperties(boolean allowWhileMaking, Retry retry) {
        this(allowWhileMaking, retry, false);
    }

    /**
     * 결제 후 고객 취소를 받는가 — 재시도 스케줄러가 켜져 있을 때만이다. 꺼진 채 받으면 미확정 환불 · 재고 복원이 영영 따라오지 않는다
     * (돈은 나갔는데 주문 · 재고가 남는다). 닫혀 있으면 결제 후 상태의 취소는 503 {@code ORDER_035} 이고 {@code cancelable} 도 false 다.
     */
    public boolean paidCancellationOpen() {
        return retry.enabled();
    }

    /**
     * 결제 후 고객 부분 취소를 받는가 (#684) — 부분 취소 플래그와 결제 후 취소 게이트({@link #paidCancellationOpen()})가 둘 다 열려 있을 때만이다.
     * 닫혀 있으면 부분 취소 접수는 503 {@code ORDER_035} 다(이미 받은 같은 키의 재생은 된다).
     */
    public boolean partialCancellationOpen() {
        return partialEnabled && paidCancellationOpen();
    }

    /**
     * 미확정 환불 · 재고 복원의 재시도 (#16 PR-2). 다음 시각은 {@code min(maxBackoff, initialBackoff × 2^횟수)} 다.
     * 환불 단계에서 {@code maxAttempts} 를 넘으면 REFUND_FAILED 로 어드민에 넘긴다 — payment 의 취소 키 유효 기간(14일) 안에서 끝나야 한다.
     *
     * @param enabled 스케줄러를 켜는가. 기본 false — 운영 개방은 결제 개방(#15)과 함께 정한다. 꺼져 있으면 결제 후 고객 취소도 받지 않는다({@link #paidCancellationOpen()})
     * @param interval 스케줄러 주기
     * @param batchSize 한 번에 집는 클레임 수 (1~100). 한 번 실행은 {@code lease} 의 절반을 넘기면 남은 행을 다음 실행으로 넘긴다
     * @param maxAttempts 단계별 재시도 횟수 상한 (1~1000) — 한 단계는 첫 시도 + 재시도 {@code maxAttempts} 회까지 하고, 그다음 미확정이면 종결 실패(*_UNCONFIRMED)다
     * @param initialBackoff 첫 재시도 간격
     * @param maxBackoff 재시도 간격 상한 — {@code initialBackoff} 이상
     * @param lease 고객 요청이 접수한 클레임을 직접 처리할 시간(30초~1시간). 접수 때 다음 시도 시각을 {@code now + lease} 로 두어 스케줄러가 처리 중인 클레임을
     *     겹쳐 집지 않게 한다. <b>결제 취소 read timeout({@code spring.cloud.openfeign.client.config.paymentCancelClient.read-timeout}, 10초)보다
     *     충분히 커야 한다</b> — 작으면 응답을 기다리는 동안 스케줄러가 같은 환불을 다시 보낸다(멱등이라 돈은 한 번이지만 낭비 · 경합이다)
     */
    public record Retry(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("1m") Duration interval,
        @DefaultValue("50") int batchSize,
        @DefaultValue("48") int maxAttempts,
        @DefaultValue("1m") Duration initialBackoff,
        @DefaultValue("1h") Duration maxBackoff,
        @DefaultValue("2m") Duration lease
    ) {
        public Retry {
            Objects.requireNonNull(interval, "interval");
            Objects.requireNonNull(initialBackoff, "initialBackoff");
            Objects.requireNonNull(maxBackoff, "maxBackoff");
            Objects.requireNonNull(lease, "lease");
            if (lease.compareTo(Duration.ofSeconds(30)) < 0 || lease.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("order.cancellation.retry.lease must be 30s~1h (longer than payment cancel read timeout): " + lease);
            }
            if (interval.compareTo(Duration.ofSeconds(1)) < 0 || interval.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("order.cancellation.retry.interval must be 1s~1h: " + interval);
            }
            if (batchSize < 1 || batchSize > 100 || maxAttempts < 1 || maxAttempts > 1000) {
                throw new IllegalArgumentException("order.cancellation.retry batch-size must be 1~100 and max-attempts 1~1000");
            }
            if (initialBackoff.compareTo(Duration.ofSeconds(1)) < 0 || maxBackoff.compareTo(initialBackoff) < 0 || maxBackoff.compareTo(Duration.ofDays(1)) > 0) {
                throw new IllegalArgumentException("order.cancellation.retry backoff must be initial >= 1s and initial <= max <= 1d");
            }
            // 환불 키 유효 기간(14일) 안에서 상한까지 다 돌아야 REFUND_FAILED 판정이 같은 키로 끝난다
            if (maxBackoff.multipliedBy(maxAttempts).compareTo(Duration.ofDays(14)) > 0) {
                throw new IllegalArgumentException("order.cancellation.retry max-backoff × max-attempts must be within 14d (payment cancellation key lifetime)");
            }
        }
    }
}
