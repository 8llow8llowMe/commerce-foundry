package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.conversation.adapter.in.scheduler.ConversationRetentionScheduler;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.global.properties.SupportRetentionProperties;
import com.commercefoundry.global.properties.SupportRetentionProperties.Mode;
import com.commercefoundry.global.properties.SupportRetentionProperties.RetentionPeriod;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Period;
import java.util.Map;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.CronTask;

/** 상담 본문 보존 정리 스위치(#470) — 켜야만 스케줄러 · 스레드 · 락이 생기고, 켜기만 해서는 미리보기다. 값은 실제 application.yml 로 읽는다. */
class SupportRetentionConfigTest {

    private static final String SCHEDULER_BEAN = "supportRetentionTaskScheduler";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(SupportRetentionConfig.class, ConversationRetentionScheduler.class, Scheduling.class)
        .withBean(ConversationRetentionSchedulerUseCase.class, () -> mock(ConversationRetentionSchedulerUseCase.class))
        .withBean(DataSource.class, () -> mock(DataSource.class)).withBean(Clock.class, Clock::systemUTC);

    @Test
    @DisplayName("환경 변수가 없거나 꺼져 있으면 스케줄러 · 전용 스레드 · 락 · 설정 빈이 없고, 잘못된 모드도 기동을 막지 않는다")
    void offByDefault() {
        withApplicationYml(Map.of()).run(context -> {
            assertThat(context.getEnvironment().getProperty("support.retention.enabled")).isEqualTo("false");
            assertNothingRegistered(context);
        });
        withApplicationYml(Map.of("SUPPORT_RETENTION_ENABLED", "false", "SUPPORT_RETENTION_MODE", "ERASE"))
            .run(SupportRetentionConfigTest::assertNothingRegistered);
        withApplicationYml(Map.of("SUPPORT_RETENTION_MODE", "typo")).run(SupportRetentionConfigTest::assertNothingRegistered);
    }

    @Test
    @DisplayName("켜면 확정한 기본값으로 정기 작업 하나가 전용 스레드에 등록되고, LockProvider 와 기본 TaskScheduler 후보는 늘지 않는다")
    void enabledRegistersOneTaskWithTheDefaults() {
        withApplicationYml(Map.of("SUPPORT_RETENTION_ENABLED", "true")).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ConversationRetentionScheduler.class).hasSingleBean(SupportRetentionLock.class)
                .doesNotHaveBean(LockProvider.class);
            assertThat(context.getBean(SupportRetentionProperties.class)).isEqualTo(new SupportRetentionProperties(Mode.PREVIEW, "0 20 4 * * *",
                new RetentionPeriod(Period.ofYears(3), Period.ofYears(1), Period.ofDays(30)), 100, 2_000, Duration.ofMinutes(10)));

            var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(tasks).singleElement().satisfies(task -> assertThat(((CronTask) task.getTask()).getExpression()).isEqualTo("0 20 4 * * *"));
            var threads = context.getBean(SCHEDULER_BEAN, ThreadPoolTaskScheduler.class);
            assertThat(threads.getScheduledThreadPoolExecutor().getQueue()).hasSize(1);
            assertThat(threads.getThreadNamePrefix()).isEqualTo("support-retention-");
            assertThat(context.getBean(InjectedTaskScheduler.class).value()).isNull();
        });
    }

    @Test
    @DisplayName("모드를 따로 켜야만 지운다")
    void erasureNeedsItsOwnSwitch() {
        withApplicationYml(Map.of("SUPPORT_RETENTION_ENABLED", "true", "SUPPORT_RETENTION_MODE", "ERASE"))
            .run(context -> assertThat(context.getBean(SupportRetentionProperties.class).mode()).isEqualTo(Mode.ERASE));
        withApplicationYml(Map.of("SUPPORT_RETENTION_ENABLED", "true", "SUPPORT_RETENTION_MODE", ""))
            .run(context -> assertThat(context.getBean(SupportRetentionProperties.class).mode()).isEqualTo(Mode.PREVIEW));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "mode=typo", "period.dispute=P2Y", "period.member=P1M", "period.guest=P4Y", "batch-size=501",
        "max-conversations-per-run=0", "max-run-time=0s", "cron=-"
    })
    @DisplayName("켰는데 설정이 잘못되면 기동하지 않는다")
    void invalidSettingsFailStartup(String setting) {
        withApplicationYml(Map.of("SUPPORT_RETENTION_ENABLED", "true")).withPropertyValues("support.retention." + setting)
            .run(context -> assertThat(context).hasFailed());
    }

    private static void assertNothingRegistered(AssertableApplicationContext context) {
        assertThat(context).hasNotFailed().doesNotHaveBean(ConversationRetentionScheduler.class).doesNotHaveBean(SCHEDULER_BEAN)
            .doesNotHaveBean(SupportRetentionLock.class).doesNotHaveBean(LockProvider.class).doesNotHaveBean(SupportRetentionProperties.class);
        assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
    }

    private ApplicationContextRunner withApplicationYml(Map<String, Object> environment) {
        return runner.withPropertyValues("spring.config.location=classpath:/application.yml").withInitializer(context -> {
            String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            context.getEnvironment().getPropertySources().replace(name, new SystemEnvironmentPropertySource(name, environment));
            new ConfigDataApplicationContextInitializer().initialize(context);
        });
    }

    /** {@code @Configuration} 으로 두면 {@code com.commercefoundry} 를 직접 훑는 다른 시험 컨텍스트에 섞인다. */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    @EnableConfigurationProperties(MessagingProperties.class)
    static class Scheduling {

        @Bean
        InjectedTaskScheduler injectedTaskScheduler(ObjectProvider<TaskScheduler> scheduler) {
            return new InjectedTaskScheduler(scheduler.getIfAvailable());
        }
    }

    /** 타입으로 주입받는 자리에 무엇이 들어가는지. */
    private record InjectedTaskScheduler(TaskScheduler value) {
    }
}
