package com.commercefoundry.apigateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.visitcountry.DisabledVisitCountryLookup;
import com.commercefoundry.apigateway.visitcountry.MmdbVisitCountryLookup;
import com.commercefoundry.apigateway.visitcountry.VisitCountryLookup;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 방문 국가 조회 빈이 설정에 따라 어떻게 만들어지고 정리되는지 본다 (#226). */
@ExtendWith(OutputCaptureExtension.class)
class GatewayVisitCountryConfigTest {

    private static final String THREAD_NAME = "visit-country-refresh";
    private static final String ENABLED = "gateway.visit-country.enabled=true";
    private static final String MISSING_FILE = "gateway.visit-country.database-path=/nonexistent/country.mmdb";
    private static final String NO_VISITOR_ADDRESS = "every visit country stays unknown";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(GatewayRateLimitConfig.class, GatewayVisitCountryConfig.class);

    @Test
    @DisplayName("기본(꺼짐)은 파일도 스레드도 없는 구현이고 WARN 을 남기지 않는다")
    void disabledByDefault(CapturedOutput output) {
        List<Thread> before = refreshThreads();

        runner.run(context -> {
            assertThat(context.getBean(VisitCountryLookup.class)).isInstanceOf(DisabledVisitCountryLookup.class);
            assertThat(refreshThreads()).isEqualTo(before);
        });
        assertThat(output).doesNotContain(NO_VISITOR_ADDRESS);
    }

    @Test
    @DisplayName("켰는데 파일이 없어도 기동하고, 갱신 스레드는 데몬 하나이며 컨텍스트가 닫히면 끝난다")
    void startsWithoutFileAndStopsThread() throws InterruptedException {
        List<Thread> before = refreshThreads();

        runner.withPropertyValues(ENABLED, MISSING_FILE).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(VisitCountryLookup.class)).isInstanceOf(MmdbVisitCountryLookup.class);
            assertThat(context.getBean(VisitCountryLookup.class).usable()).isFalse();
            List<Thread> started = refreshThreads().stream().filter(thread -> !before.contains(thread)).toList();
            assertThat(started).hasSize(1).allMatch(Thread::isDaemon);
        });

        assertThat(eventually(() -> before.containsAll(refreshThreads()))).as("컨텍스트를 닫으면 스레드가 끝난다").isTrue();
    }

    @Test
    @DisplayName("방문자 주소를 확인할 수 없는 구성(client-ip 꺼짐 · 신뢰 프록시 없음)으로 켜면 WARN 한 줄을 남기고 기동한다")
    void warnsWhenVisitorAddressIsUnavailable(CapturedOutput output) {
        runner.withPropertyValues(ENABLED, MISSING_FILE, "gateway.client-ip.trusted-proxies=10.0.0.0/8").run(context -> assertThat(context).hasNotFailed());
        assertThat(output.getAll().split(NO_VISITOR_ADDRESS, -1)).as("client-ip 꺼짐").hasSize(2);

        runner.withPropertyValues(ENABLED, MISSING_FILE, GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY)
            .run(context -> assertThat(context).hasNotFailed());
        assertThat(output.getAll().split(NO_VISITOR_ADDRESS, -1)).as("신뢰 프록시 없음").hasSize(3);
    }

    @Test
    @DisplayName("client-ip 를 켜고 신뢰 프록시를 채웠으면 그 WARN 이 없다")
    void noWarnWhenVisitorAddressIsAvailable(CapturedOutput output) {
        runner.withPropertyValues(ENABLED, MISSING_FILE, "gateway.client-ip.trusted-proxies=10.0.0.0/8",
            GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY).run(context -> assertThat(context).hasNotFailed());

        assertThat(output).doesNotContain(NO_VISITOR_ADDRESS);
    }

    @Test
    @DisplayName("켰는데 경로가 없거나 상대 경로면 기동하지 않는다")
    void invalidPathFailsStartup() {
        runner.withPropertyValues(ENABLED).run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(ENABLED, "gateway.visit-country.database-path=country.mmdb").run(context -> assertThat(context).hasFailed());
    }

    private static List<Thread> refreshThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> THREAD_NAME.equals(thread.getName())).toList();
    }

    private static boolean eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(20);
        }
        return condition.getAsBoolean();
    }
}
