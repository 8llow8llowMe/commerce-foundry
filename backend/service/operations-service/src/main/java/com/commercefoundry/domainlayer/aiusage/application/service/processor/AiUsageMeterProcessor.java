package com.commercefoundry.domainlayer.aiusage.application.service.processor;

import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiBudgetExceededException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageOperationConflictException;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageOperationReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageSettleResult;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageBudgetSavepointPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageReservationOperationPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageReservationOperationPort.StoredDecision;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.AiBudgetProcessor.ReserveAttempt;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 원장 예약 · 정산의 돈 경로 하나 (#215 PR-B 의 {@code AiUsageMeterFacade} 루프를 #222 A1 에서 옮겼다). in-process 계량({@code AiUsageMeterFacade} ←
 * {@code AiUsageMeteringInterceptor})과 원장 internal API({@code AiUsageInternalFacade})가 이 Processor 를 같이 쓴다 — 두 진입이 같은 재시도 루프 ·
 * 같은 트랜잭션 경계로 같은 월 한도를 다툰다. 진입마다 다른 것(인터럽트 플래그 처리, 호출자 허용 목록, 오류 번역)은 각 Facade 에 둔다.
 *
 * <p>트랜잭션은 여기서 연다 — 여러 Facade 가 공유하는 "짧은 트랜잭션 단계 묶음" 이고, 예약은 유니크 키 경합으로 월 행을 처음 만드는 일이라
 * 바깥 트랜잭션 하나로 묶을 수 없다 ({@code architecture-guide.md} §3 Facade 트랜잭션 예외).
 */
@Component
public class AiUsageMeterProcessor {

    /** 예약 시도 상한 — 월 행 생성 뒤 재시도 · 경합 재시도를 합친 횟수. */
    public static final int MAX_RESERVE_ATTEMPTS = 3;

    private static final Pattern OPERATION_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");

    private final AiBudgetProcessor aiBudgetProcessor;
    private final Clock clock;
    private final TransactionTemplate settleTransaction;
    private final TransactionTemplate operationTransaction;
    private final AiUsageReservationOperationPort operations;
    private final AiUsageBudgetSavepointPort savepoints;

    public AiUsageMeterProcessor(
        AiBudgetProcessor aiBudgetProcessor, Clock clock, PlatformTransactionManager transactionManager,
        AiUsageReservationOperationPort operations, AiUsageBudgetSavepointPort savepoints
    ) {
        this.aiBudgetProcessor = aiBudgetProcessor;
        this.clock = clock;
        this.settleTransaction = new TransactionTemplate(transactionManager);
        this.operationTransaction = new TransactionTemplate(transactionManager);
        this.operationTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.operations = operations;
        this.savepoints = savepoints;
    }

    /**
     * 바깥 트랜잭션에 합류하지 않는다({@code NOT_SUPPORTED}) — 시도 하나({@link AiBudgetProcessor#tryReserve})가 트랜잭션 하나다. 그 달 첫 예약이면 월 행이 없어 시도가 비고,
     * 월 행을 새 트랜잭션으로 만든 뒤(경합에서 지면 남이 만든 행을 쓴다) 다시 시도한다. 바깥 트랜잭션 안에서 월 행을 만들면 커넥션 둘을 겹쳐 쥐고, PostgreSQL 은
     * 유니크 키 위반 뒤 그 트랜잭션을 중단시켜 같은 트랜잭션에서 다시 시도할 수 없다. 판정 사이에 다른 예약 · 정산과 엇갈리면({@code RETRY}) 그대로 다시 시도하고,
     * 합쳐 {@value #MAX_RESERVE_ATTEMPTS}번을 넘으면 {@link AiUsageErrorCode#RESERVE_CONTENDED}(재시도 가능)다. 월 거절 표시가 커밋된 뒤에 월 초과 예외를 던진다.
     * 일 한도가 적용되는 경우 월 행 초기화도 예약 시도에 포함하고, 일 거절은 그 시도 전체를 롤백한다.
     *
     * @throws AiBudgetExceededException 예약하면 월 한도를 넘는다 — 호출 행을 남기지 않는다
     * @throws AiUsageException          {@code RESERVE_CONTENDED}
     * @throws IllegalStateException     월 한도 · 단가 설정이 없다
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AiUsageReservation reserve(AiUsageReserveCommand command, String ownerService) {
        Instant now = clock.instant();
        for (int attempt = 0; attempt < MAX_RESERVE_ATTEMPTS; attempt++) {
            ReserveAttempt result = aiBudgetProcessor.tryReserve(command, ownerService, now);
            switch (result.outcome()) {
                case RESERVED -> {
                    return result.reservation();
                }
                case EXCEEDED -> throw new AiBudgetExceededException(result.alert(), result.estimateCostMicros(), result.singleCallOverLimit());
                case MONTH_MISSING -> aiBudgetProcessor.openMonth(result.period(), now);
                case RETRY -> {
                    // 그 사이 월 행이 생겼거나 누계가 줄었다 — 다시 판정한다
                }
            }
        }
        throw new AiUsageException(AiUsageErrorCode.RESERVE_CONTENDED);
    }

    /** 작업 키 선점과 예약 또는 거절 판정의 확정이 한 트랜잭션이다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AiUsageOperationReservation reserveOperation(AiUsageReserveCommand command, String ownerService, String operationKey) {
        if (operationKey == null || !OPERATION_KEY.matcher(operationKey).matches()) {
            throw new IllegalArgumentException("AI 예약 작업 키 형식이 올바르지 않습니다.");
        }
        String operationHash = sha256(operationKey);
        String inputHash = fingerprint(command);
        Instant now = clock.instant();
        for (int retry = 0; retry < MAX_RESERVE_ATTEMPTS; retry++) {
            AiUsageOperationReservation result = operationTransaction.execute(status -> {
                if (!operations.claim(ownerService, operationHash, inputHash, now)) {
                    var stored = operations.findDecision(ownerService, operationHash);
                    if (!stored.inputHash().equals(inputHash)) {
                        throw new AiUsageOperationConflictException();
                    }
                    return operationResult(stored, true);
                }

                var attempt = savepoints.attempt(() -> aiBudgetProcessor.tryReserveOperation(command, ownerService, now));
                StoredDecision decision = attempt.isEmpty() ? rejected(inputHash, AiUsageOperationDecision.DAY_LIMIT)
                    : operationDecision(inputHash, attempt.get());
                if (decision == null) {
                    status.setRollbackOnly();
                    return null;
                }
                operations.complete(ownerService, operationHash, decision);
                return operationResult(decision, false);
            });
            if (result != null) {
                return result;
            }
        }
        throw new AiUsageException(AiUsageErrorCode.RESERVE_CONTENDED);
    }

    private static StoredDecision operationDecision(String inputHash, ReserveAttempt attempt) {
        return switch (attempt.outcome()) {
            case RESERVED -> {
                AiUsageReservation receipt = attempt.reservation();
                yield new StoredDecision(inputHash, AiUsageOperationDecision.APPROVED, receipt.callId(), receipt.period(),
                    attempt.dailyBudgetDate(), receipt.estimateCostMicros());
            }
            case EXCEEDED -> rejected(inputHash, AiUsageOperationDecision.MONTH_LIMIT);
            case MONTH_MISSING, RETRY -> null;
        };
    }

    private static StoredDecision rejected(String inputHash, AiUsageOperationDecision decision) {
        return new StoredDecision(inputHash, decision, null, null, null, null);
    }

    private static AiUsageOperationReservation operationResult(StoredDecision stored, boolean replay) {
        AiUsageReservation receipt = stored.callId() == null ? null : new AiUsageReservation(stored.callId(), stored.period(), stored.estimateMicros());
        return new AiUsageOperationReservation(stored.decision(), replay, receipt, stored.dailyBudgetDate());
    }

    private static String fingerprint(AiUsageReserveCommand command) {
        // 버전 1은 시간·가격 정책을 제외한 예약 입력만 사용한다. 길이 접두어가 null, 빈 문자열과 구분자를 구별한다.
        return "v1:" + sha256(field(command.feature()) + field(command.promptVersion()) + field(command.callerRef())
            + field(command.requestedModel()) + field(command.maxTokens()) + field(command.inputChars()) + field(command.imageCount())
            + field(command.structured()) + field(command.provider()));
    }

    private static String field(Object value) {
        if (value == null) {
            return "-1:";
        }
        String text = value.toString();
        return text.length() + ":" + text;
    }

    private static String sha256(String value) {
        try {
            var bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes);
            return HexFormat.of().formatHex(digest.digest());
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("AI 예약 입력을 UTF-8로 인코딩할 수 없습니다.", failure);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", failure);
        }
    }

    /**
     * 호출 행 닫기 · 적용된 카운터 이동 · 월 임계 판정을 한 트랜잭션에서 처리한다.
     * 없거나 다른 소유 서비스의 호출이거나 이미 닫혔으면 아무것도 바꾸지 않고 {@code applied=false} 다.
     *
     * <p>인터럽트 플래그는 보지 않는다 — 플래그가 켜진 채 불릴 수 있는 in-process 진입({@code AiUsageMeterFacade#settle})이 이 메서드를 부르기 전에 내리고 뒤에 되살린다.
     * 트랜잭션은 선언형이 아니라 이 안에서 연다 — 그래서 플래그를 내린 <b>뒤에</b> 커넥션을 얻는다.
     */
    public AiUsageSettleResult settle(AiUsageSettleCommand command, String ownerService) {
        return settleTransaction.execute(status -> aiBudgetProcessor.settle(command, ownerService, clock.instant()));
    }
}
