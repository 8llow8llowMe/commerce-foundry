package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffNoticeInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffNoticeCode;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ConversationWebContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void swaggerDeclaresEveryStableControlCodeAsAString() throws Exception {
        assertCodes(ConversationWebResponses.Detail.class, "locale", ConversationLocale.values());
        assertCodes(ConversationWebResponses.Detail.class, "channel", ConversationChannel.values());
        assertCodes(ConversationWebResponses.Detail.class, "status", ConversationStatus.values());
        // 회원 이력에 공개되는 배송 상태 자동 답변은 기존 AI 작성자 코드를 쓴다.
        assertCodes(ConversationWebResponses.Message.class, "authorType",
            new MessageAuthorType[]{MessageAuthorType.CUSTOMER, MessageAuthorType.AGENT, MessageAuthorType.AI});
        assertCodes(ConversationWebResponses.Message.class, "status", MessageStatus.values());
    }

    @Test
    void presenterRetainsStringIdentifiersAndControlCodesWithoutMetadata() {
        var presenter = new ConversationWebPresenter();
        for (ConversationStatus state : ConversationStatus.values()) {
            var detail = presenter.detail(new ConversationInfo(123, ConversationLocale.KO, ConversationChannel.WEB, state, 1));
            assertThat(detail.id()).isEqualTo("123");
            assertThat(detail.locale()).isEqualTo("KO");
            assertThat(detail.channel()).isEqualTo("WEB");
            assertThat(detail.status()).isEqualTo(state.name());
        }
        var message = presenter.message(new MessageInfo(456, 123, 1, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, "masked"));
        assertThat(message.id()).isEqualTo("456");
        assertThat(message.conversationId()).isEqualTo("123");
        assertThat(message.authorType()).isEqualTo("CUSTOMER");
        assertThat(message.status()).isEqualTo("COMPLETED");
    }

    /** 영업시간이 꺼져 있거나 상담원 대기가 아니면(안내 없음) 상세는 기존 다섯 키 그대로다 (#471). */
    @Test
    void detailWithoutNoticeKeepsTheExistingShape() {
        var detail = new ConversationWebPresenter().detail(new ConversationInfo(123, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 1));

        assertThat(detail.handoffNotice()).isNull();
        var json = JSON.readTree(JSON.writeValueAsString(detail));
        assertThat(json.propertyNames()).containsExactlyInAnyOrder("id", "locale", "channel", "status", "lastSeq");
    }

    @Test
    void outsideHoursNoticeUsesTheConversationLanguageAndOmitsAbsentValues() {
        var presenter = new ConversationWebPresenter();
        var info = new ConversationInfo(123, ConversationLocale.EN, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 1);

        var outside = JSON.readTree(JSON.writeValueAsString(presenter.detail(info, HandoffNoticeInfo.outside(Instant.parse("2026-12-17T00:00:00Z"), null))));
        var notice = outside.path("handoffNotice");
        assertThat(notice.propertyNames()).containsExactlyInAnyOrder("code", "nextOpenAt");
        assertThat(notice.path("code").path("code").asString()).isEqualTo("RECEIVED_OUTSIDE_HOURS");
        assertThat(notice.path("code").path("name").asString()).isEqualTo(HandoffNoticeCode.RECEIVED_OUTSIDE_HOURS.getDisplayNameEn());
        assertThat(notice.path("nextOpenAt").asString()).isEqualTo("2026-12-17T00:00:00Z");

        var korean = new ConversationInfo(123, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.WAITING_AGENT, 1);
        var within = JSON.readTree(JSON.writeValueAsString(presenter.detail(korean, HandoffNoticeInfo.within(Instant.parse("2026-12-16T09:00:00Z"), 30))));
        notice = within.path("handoffNotice");
        assertThat(notice.propertyNames()).containsExactlyInAnyOrder("code", "closesAt", "expectedResponseMinutes");
        assertThat(notice.path("code").path("name").asString()).isEqualTo(HandoffNoticeCode.RECEIVED_WITHIN_HOURS.getDisplayName());
        assertThat(notice.path("closesAt").asString()).isEqualTo("2026-12-16T09:00:00Z");
        assertThat(notice.path("expectedResponseMinutes").asInt()).isEqualTo(30);

        var unknownOpening = JSON.readTree(JSON.writeValueAsString(presenter.detail(info, HandoffNoticeInfo.outside(null, null)))).path("handoffNotice");
        assertThat(unknownOpening.propertyNames()).containsExactly("code");
    }

    private static void assertCodes(Class<?> response, String field, Enum<?>[] values) throws Exception {
        var accessor = response.getDeclaredMethod(field);
        assertThat(accessor.getReturnType()).isEqualTo(String.class);
        Schema schema = accessor.getAnnotation(Schema.class);
        assertThat(schema).isNotNull();
        assertThat(schema.allowableValues()).containsExactly(Arrays.stream(values).map(Enum::name).toArray(String[]::new));
    }
}
