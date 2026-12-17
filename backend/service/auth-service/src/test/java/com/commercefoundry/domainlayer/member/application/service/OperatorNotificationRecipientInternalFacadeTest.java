package com.commercefoundry.domainlayer.member.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.OperatorNotificationRecipientInternalPresenter;
import com.commercefoundry.domainlayer.member.application.service.processor.OperatorNotificationRecipientQueryProcessor;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OperatorNotificationRecipientInternalFacadeTest {

    private final OperatorNotificationRecipientQueryProcessor processor = mock(OperatorNotificationRecipientQueryProcessor.class);
    private final OperatorNotificationRecipientInternalFacade facade =
        new OperatorNotificationRecipientInternalFacade(processor, new OperatorNotificationRecipientInternalPresenter());

    @Test
    @DisplayName("권한 · 커서 · 크기를 Processor 에 그대로 넘기고 아이디를 문자열로만 내린다")
    void delegatesAndPresentsStringIds() {
        when(processor.findIds("FULFILLMENT_READ", 3L, 2)).thenReturn(List.of(4L, 9007199254740993L));

        var response = facade.list("FULFILLMENT_READ", 3L, 2);

        assertThat(response.memberIds()).containsExactly("4", "9007199254740993");
        verify(processor).findIds("FULFILLMENT_READ", 3L, 2);
    }

    @Test
    @DisplayName("수신자가 없으면 빈 배열이다")
    void emptyPage() {
        when(processor.findIds("SETTLEMENT_READ", 0L, 100)).thenReturn(List.of());

        assertThat(facade.list("SETTLEMENT_READ", 0L, 100).memberIds()).isEmpty();
    }
}
