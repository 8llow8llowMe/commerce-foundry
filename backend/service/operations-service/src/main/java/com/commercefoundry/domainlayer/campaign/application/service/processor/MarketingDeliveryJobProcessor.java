package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 마케팅 발송 예약 실행 작업 {@code MARKETING_DELIVERY} (#230 PR-C1). 예약 시각에 워커가 부른다. 순서:
 * <ol>
 *   <li>자동 실행이 끝난 예약이면 채널을 다시 호출하지 않는다.</li>
 *   <li>기능이 꺼져 있으면 보내지 않고 실패로 끝낸다({@code MARKETING_DELIVERY_DISABLED}, 예약은 그대로).</li>
 *   <li>지금이 야간 창이면 보내지 않고 재시도한다({@code MARKETING_DELIVERY_QUIET_HOURS}). 시도가 다하면 예약은 보내지 않은 채 남는다 — 야간에는 절대 보내지 않는다.</li>
 *   <li><b>실행 직전 수신 동의를 다시 확인한다</b> — 예약 당시 동의만으로 보내지 않는다. 조회 실패 · 응답 누락은 보내지 않고 재시도한다. 철회 · 탈퇴면 {@code SKIPPED_NO_CONSENT} 로 멈춘다.</li>
 *   <li>동의가 있으면 발송 선점 전에 야간 창을 다시 확인한다. {@code OUTCOME_UNKNOWN}을 먼저 저장한 실행만 채널을 호출한다.</li>
 * </ol>
 * 조회 · 발송은 DB 트랜잭션 밖이다. 호출 전 미확정 상태와 버전이 커밋되므로 응답 기록이 실패하거나 실행이 중단돼도 자동 재호출은 없다.
 * 채널 호출 전 저장 경합에서 미동의로 이미 끝난 예약을 확인하면 완료 기록을 보존하고 성공으로 끝낸다.
 * 작업 상태는 실행 시점의 관측이다. 임대를 잃은 동안 늦게 도착한 확정 응답은 예약 행에 남을 수 있다.
 * 작업 payload 는 발송 예약 아이디뿐이다.
 */
@Component
@RequiredArgsConstructor
public class MarketingDeliveryJobProcessor implements JobHandler {

    public static final String TYPE = "MARKETING_DELIVERY";

    private static final String QUIET_HOURS = "MARKETING_DELIVERY_QUIET_HOURS";
    private static final String CHANNEL_REJECTED = "MARKETING_CHANNEL_REJECTED";
    private static final String OUTCOME_UNKNOWN = "MARKETING_CHANNEL_OUTCOME_UNKNOWN";
    private static final Pattern PAYLOAD = Pattern.compile("\\{\"deliveryId\":\"([1-9][0-9]{0,18})\"}");

    private final MarketingDeliveryProcessor marketingDeliveryProcessor;
    private final MarketingMessageSenderPort marketingMessageSenderPort;
    private final MarketingDeliveryProperties properties;
    private final Clock clock;

    public static String payloadOf(long deliveryId) {
        return "{\"deliveryId\":\"" + deliveryId + "\"}";
    }

    public static String dedupKeyOf(long deliveryId) {
        return "marketing-delivery:" + deliveryId;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.CS_READ;
    }

    @Override
    public String displayName() {
        return "마케팅 메시지 발송(시험 채널)";
    }

    @Override
    public String failureNotice(String errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case "MARKETING_DELIVERY_DISABLED" -> "마케팅 메시지 발송이 꺼져 있어 보내지 않았습니다.";
            case QUIET_HOURS -> "야간 발송 제한 시간이라 보내지 않았습니다.";
            case "MARKETING_CONSENT_UNAVAILABLE" -> "수신 동의를 확인하지 못해 보내지 않았습니다.";
            case CHANNEL_REJECTED -> "마케팅 채널이 메시지 요청을 거절했습니다.";
            case OUTCOME_UNKNOWN -> "작업 실행에서 마케팅 채널의 처리 결과를 확인하지 못했습니다.";
            default -> "마케팅 메시지를 보내지 않았습니다.";
        };
    }

    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, 3, null, null);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public JobOutcome execute(JobExecution execution) {
        long deliveryId = deliveryIdOf(execution.payloadJson());
        MarketingDelivery delivery = marketingDeliveryProcessor.find(deliveryId)
            .orElseThrow(() -> new JobExecutionException("MARKETING_DELIVERY_NOT_FOUND", false));
        if (delivery.status().finished()) {
            return jobOutcome(delivery.status());
        }
        if (!properties.enabled()) {
            throw new JobExecutionException("MARKETING_DELIVERY_DISABLED", false);
        }
        requireOutsideQuietHours(clock.instant());
        boolean hasConsent = agreed(delivery.memberId());
        if (hasConsent) {
            execution.checkpoint(50, "메시지를 넘기는 중");
        }
        Instant decisionAt = clock.instant();
        if (hasConsent) {
            requireOutsideQuietHours(decisionAt);
        }
        MarketingDelivery decision = hasConsent ? delivery.beginChannelAttempt(decisionAt) : delivery.skipWithoutConsent(decisionAt);
        MarketingDelivery prepared = saveConsentDecision(decision);
        if (prepared.status() == MarketingDeliveryStatus.SKIPPED_NO_CONSENT) {
            return JobOutcome.empty();
        }
        MarketingChannelResult result = send(prepared);
        if (result == MarketingChannelResult.UNKNOWN) {
            return jobOutcome(prepared.status());
        }
        MarketingDelivery recorded = marketingDeliveryProcessor.finish(prepared.recordChannelResult(result, clock.instant()));
        return jobOutcome(recorded.status());
    }

    private void requireOutsideQuietHours(Instant now) {
        if (properties.quietHours().contains(now)) {
            throw new JobExecutionException(QUIET_HOURS, true);
        }
    }

    private MarketingDelivery saveConsentDecision(MarketingDelivery decision) {
        try {
            return marketingDeliveryProcessor.finish(decision);
        } catch (OptimisticLockingFailureException exception) {
            // 실패한 저장 트랜잭션이 종료된 뒤 같은 예약의 미동의 종료를 확인한다.
            return marketingDeliveryProcessor.find(decision.id())
                .filter(current -> current.status() == MarketingDeliveryStatus.SKIPPED_NO_CONSENT)
                .orElseThrow(() -> exception);
        }
    }

    private MarketingChannelResult send(MarketingDelivery delivery) {
        try {
            MarketingChannelResult result = marketingMessageSenderPort.send(delivery);
            return result == null ? MarketingChannelResult.UNKNOWN : result;
        } catch (RuntimeException exception) {
            // 예외에는 채널 응답 원문이 들어갈 수 있다. 미확정 분류만 저장된 결과로 사용한다.
            return MarketingChannelResult.UNKNOWN;
        }
    }

    private static JobOutcome jobOutcome(MarketingDeliveryStatus status) {
        return switch (status) {
            case CHANNEL_REJECTED -> throw new JobExecutionException(CHANNEL_REJECTED, false);
            case OUTCOME_UNKNOWN -> throw new JobExecutionException(OUTCOME_UNKNOWN, false);
            default -> JobOutcome.empty();
        };
    }

    private boolean agreed(long memberId) {
        try {
            return marketingDeliveryProcessor.agreed(memberId);
        } catch (CampaignException exception) {
            throw new JobExecutionException("MARKETING_CONSENT_UNAVAILABLE", true);
        }
    }

    private static long deliveryIdOf(String payloadJson) {
        Matcher matcher = PAYLOAD.matcher(payloadJson);
        if (!matcher.matches()) {
            throw new JobExecutionException("MARKETING_DELIVERY_PAYLOAD_INVALID", false);
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw new JobExecutionException("MARKETING_DELIVERY_PAYLOAD_INVALID", false);
        }
    }
}
