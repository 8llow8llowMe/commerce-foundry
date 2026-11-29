package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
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
import org.springframework.stereotype.Component;

/**
 * 마케팅 발송 예약 실행 작업 {@code MARKETING_DELIVERY} (#230 PR-C1). 예약 시각에 워커가 부른다. 순서:
 * <ol>
 *   <li>끝난 예약이면 아무것도 하지 않는다(재시도 · 중복 신호 멱등).</li>
 *   <li>기능이 꺼져 있으면 보내지 않고 실패로 끝낸다({@code MARKETING_DELIVERY_DISABLED}, 예약은 그대로).</li>
 *   <li>지금이 야간 창이면 보내지 않고 재시도한다({@code MARKETING_DELIVERY_QUIET_HOURS}). 시도가 다하면 예약은 보내지 않은 채 남는다 — 야간에는 절대 보내지 않는다.</li>
 *   <li><b>실행 직전 수신 동의를 다시 확인한다</b> — 예약 당시 동의만으로 보내지 않는다. 조회 실패 · 응답 누락은 보내지 않고 재시도한다. 철회 · 탈퇴면 {@code SKIPPED_NO_CONSENT} 로 멈춘다.</li>
 *   <li>동의가 있으면 발송 채널에 넘긴다. C1 의 채널은 스텁이라 실제로 나가지 않고 {@code STUB_ACCEPTED} 로 끝난다.</li>
 * </ol>
 * 조회 · 발송은 DB 트랜잭션 밖이고 상태 기록만 짧은 트랜잭션이다. 작업 payload 는 발송 예약 아이디뿐이다.
 */
@Component
@RequiredArgsConstructor
public class MarketingDeliveryJobProcessor implements JobHandler {

    public static final String TYPE = "MARKETING_DELIVERY";

    private static final Pattern PAYLOAD = Pattern.compile("\\{\"deliveryId\":\"([1-9][0-9]{0,18})\"}");

    private final MarketingDeliveryProcessor marketingDeliveryProcessor;
    private final MarketingMessageSenderPort marketingMessageSenderPort;
    private final MarketingDeliveryProperties properties;
    private final Clock clock;

    public static String payloadOf(long deliveryId) {
        return "{\"deliveryId\":\"" + deliveryId + "\"}";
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
            case "MARKETING_DELIVERY_QUIET_HOURS" -> "야간 발송 제한 시간이라 보내지 않았습니다.";
            case "MARKETING_CONSENT_UNAVAILABLE" -> "수신 동의를 확인하지 못해 보내지 않았습니다.";
            default -> "마케팅 메시지를 보내지 않았습니다.";
        };
    }

    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, 3, null, null);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        long deliveryId = deliveryIdOf(execution.payloadJson());
        MarketingDelivery delivery = marketingDeliveryProcessor.find(deliveryId)
            .orElseThrow(() -> new JobExecutionException("MARKETING_DELIVERY_NOT_FOUND", false));
        if (delivery.status().finished()) {
            return JobOutcome.empty();
        }
        if (!properties.enabled()) {
            throw new JobExecutionException("MARKETING_DELIVERY_DISABLED", false);
        }
        Instant now = clock.instant();
        if (properties.quietHours().contains(now)) {
            throw new JobExecutionException("MARKETING_DELIVERY_QUIET_HOURS", true);
        }
        if (!agreed(delivery.memberId())) {
            marketingDeliveryProcessor.finish(delivery.skipWithoutConsent(now));
            return JobOutcome.empty();
        }
        execution.checkpoint(50, "메시지를 넘기는 중");
        marketingMessageSenderPort.send(delivery);
        marketingDeliveryProcessor.finish(delivery.acceptByStub(clock.instant()));
        return JobOutcome.empty();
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
