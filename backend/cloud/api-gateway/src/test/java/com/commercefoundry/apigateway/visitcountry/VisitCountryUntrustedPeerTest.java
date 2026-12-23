package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.ratelimit.UpstreamHeaderRecorder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * 국가 판정을 켰지만 신뢰 프록시가 없을 때(테스트 클라이언트 {@code 127.0.0.1} 은 신뢰하지 않는 피어) 피어가 보낸 {@code X-Forwarded-For} 로 국가를 정하지 않는지 본다 (#226).
 */
@GatewayIntegrationTest
@TestPropertySource(properties = {GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY, "gateway.visit-country.enabled=true"})
@Import(VisitCountryTestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitCountryUntrustedPeerTest {

    private static final UpstreamHeaderRecorder UPSTREAM = new UpstreamHeaderRecorder();

    @TempDir
    private static Path directory;

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private VisitCountryLookup lookup;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        UPSTREAM.registerService(registry, "operations-service");
        Path file = directory.resolve("country.mmdb");
        SyntheticMmdb.dualStack(Instant.now()).country("198.51.100.0/24", "KR").writeTo(file);
        registry.add("gateway.visit-country.database-path", file::toString);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @BeforeEach
    void reset() {
        UPSTREAM.clear();
        VisitCountryTestConfig.reset();
    }

    @Test
    @DisplayName("신뢰하지 않는 피어의 X-Forwarded-For · 위조 국가로는 헤더가 실리지 않고 조회도 하지 않는다")
    void untrustedPeerCannotChooseCountry() {
        assertThat(lookup.usable()).as("데이터는 쓸 수 있다").isTrue();

        webTestClient.post().uri(VisitCountryHeaderTest.EVENTS)
            .header("X-Forwarded-For", VisitCountryHeaderTest.VISITOR)
            .header(VisitCountryHeaderFilter.HEADER, "KR", "US")
            .contentType(MediaType.APPLICATION_JSON).bodyValue(VisitCountryHeaderTest.LANDING)
            .exchange()
            .expectStatus().isOk();

        assertThat(UPSTREAM.onlyRequestHeader(VisitCountryHeaderFilter.HEADER)).isEmpty();
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(VisitCountryHeaderTest.LANDING.getBytes(StandardCharsets.UTF_8));
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }
}
