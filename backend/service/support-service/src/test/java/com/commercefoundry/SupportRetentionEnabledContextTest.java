package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.adapter.in.scheduler.ConversationRetentionScheduler;
import com.commercefoundry.global.config.SupportRetentionLock;
import com.commercefoundry.global.properties.SupportRetentionProperties;
import com.commercefoundry.global.properties.SupportRetentionProperties.Mode;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.CronTask;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.config.annotation.DelegatingWebSocketConfiguration;

/** 상담 본문 보존 정리(#470)를 켠 전체 컨텍스트. 스케줄링 · WebSocket · Boot 기본 스케줄러가 한 컨텍스트에서 이름 · 타입으로 부딪히지 않는지 본다. */
@SpringBootTest(properties = "support.retention.enabled=true")
@ActiveProfiles("test")
class SupportRetentionEnabledContextTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("켜도 기동하고, 정기 작업은 전용 스레드에 하나만 걸리고, 모드는 미리보기다")
    void startsWithTheRetentionTask() {
        assertThat(context.getBeanNamesForType(DelegatingWebSocketConfiguration.class)).isNotEmpty();
        assertThat(context.getBeanNamesForType(ConversationRetentionScheduler.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(SupportRetentionLock.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(LockProvider.class)).isEmpty();
        assertThat(context.getBean(SupportRetentionProperties.class).mode()).isEqualTo(Mode.PREVIEW);
        assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).singleElement()
            .satisfies(task -> assertThat(task.getTask()).isInstanceOf(CronTask.class));
        // Boot 기본 스케줄러가 물러나면 앞으로 생길 다른 정기 작업이 이 스레드를 나눠 쓴다
        assertThat(context.containsBean("taskScheduler")).isTrue();
        assertThat(context.getBean("supportRetentionTaskScheduler", ThreadPoolTaskScheduler.class).getScheduledThreadPoolExecutor().getQueue()).hasSize(1);
    }
}
