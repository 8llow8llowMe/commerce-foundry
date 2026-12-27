package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.member.adapter.in.scheduler.AdminAuditLogRetentionScheduler;
import com.commercefoundry.domainlayer.member.adapter.out.client.mail.CustomerPasswordResetSmtpAdapter;
import com.commercefoundry.domainlayer.member.adapter.out.redis.AccessTokenRevocationRedisAdapter;
import com.commercefoundry.domainlayer.member.adapter.out.redis.CustomerPasswordResetRedisAdapter;
import com.commercefoundry.domainlayer.member.adapter.out.redis.LoginAttemptRedisAdapter;
import com.commercefoundry.domainlayer.member.adapter.out.redis.RefreshTokenRedisAdapter;
import com.commercefoundry.domainlayer.member.application.port.in.AdminAuditLogRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.member.application.port.out.AccessTokenRevocationPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.LoginAttemptCounterPort;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.application.service.AdminAuditLogRetentionSchedulerFacade;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptPolicy;
import com.commercefoundry.domainlayer.member.domain.model.LoginGuardPolicy;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.MemberOrderObservationClient;
import com.commercefoundry.global.properties.AdminAuditRetentionProperties;
import com.commercefoundry.global.properties.AgreementProperties;
import com.commercefoundry.global.properties.AuthLoginGuardProperties;
import com.commercefoundry.global.properties.AuthTokenProperties;
import com.commercefoundry.global.properties.WithdrawalProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.internal.InternalTokenIssuer;
import com.commercefoundry.security.issuer.JwtIssuanceProperties;
import com.commercefoundry.security.issuer.JwtIssuer;
import com.commercefoundry.support.TestLoginGuard;
import com.querydsl.jpa.impl.JPAQueryFactory;
import feign.FeignException;
import feign.Request;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Period;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 컨텍스트 로딩 게이트. test 프로파일(H2, Eureka 꺼짐)에서 빈 정의가 끝까지 조립되는지와 Swagger 노출 범위를 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class AuthServiceApplicationTests {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private MockMvcTester mockMvc;

    @Test
    @DisplayName("컨텍스트가 뜨고 global.config 가 import 한 공통 빈이 조립된다")
    void contextLoads() {
        assertThat(applicationContext.getBeanNamesForType(SnowflakeIdGenerator.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(JPAQueryFactory.class)).hasSize(1);
        assertThat(applicationContext.containsBean("jpaAuditingHandler")).isTrue();
        assertThat(applicationContext.getBeansOfType(GroupedOpenApi.class).values())
            .extracting(GroupedOpenApi::getGroup)
            .containsExactlyInAnyOrder("customer", "admin");
    }

    @Test
    @DisplayName("감사 로그 보관은 2년이고, 정리 스케줄러가 등록되며 배치 삭제는 쓰기 트랜잭션이다")
    void auditRetentionIsScheduled() throws NoSuchMethodException {
        assertThat(applicationContext.getBean(AdminAuditRetentionProperties.class).period()).isEqualTo(Period.ofYears(2));

        List<FixedDelayTask> tasks = applicationContext.getBeansOfType(ScheduledTaskHolder.class).values().stream()
            .flatMap(holder -> holder.getScheduledTasks().stream())
            .map(ScheduledTask::getTask)
            .filter(FixedDelayTask.class::isInstance)
            .map(FixedDelayTask.class::cast)
            .filter(task -> task.toString().contains(AdminAuditLogRetentionScheduler.class.getName()))
            .toList();

        assertThat(tasks).hasSize(1);
        assertThat(tasks.getFirst().getIntervalDuration()).isEqualTo(Duration.ofHours(1));
        assertThat(tasks.getFirst().getInitialDelayDuration()).isEqualTo(Duration.ofHours(24));
        assertThat(applicationContext.getBeanNamesForType(Clock.class)).hasSize(1);
        assertThat(AopUtils.isAopProxy(applicationContext.getBean(AdminAuditLogRetentionSchedulerUseCase.class))).isTrue();

        AnnotationTransactionAttributeSource source = new AnnotationTransactionAttributeSource();
        TransactionAttribute deleteBatch = source.getTransactionAttribute(
            AdminAuditLogRetentionSchedulerFacade.class.getMethod("deleteBatch", long.class, int.class), AdminAuditLogRetentionSchedulerFacade.class
        );
        assertThat(deleteBatch).isNotNull();
        assertThat(deleteBatch.isReadOnly()).isFalse();
        assertThat(source.getTransactionAttribute(AdminAuditLogRetentionSchedulerFacade.class.getMethod("cutoffId"), AdminAuditLogRetentionSchedulerFacade.class)).isNull();
    }

    @Test
    @DisplayName("비밀번호 인코더는 BCrypt 하나이고, 약관 버전은 application.yml 값으로 바인딩된다")
    void passwordEncoderAndAgreementVersions() {
        assertThat(applicationContext.getBean(PasswordEncoder.class)).isInstanceOf(BCryptPasswordEncoder.class);
        assertThat(applicationContext.getBean(AgreementProperties.class).versions())
            .isEqualTo(new AgreementProperties.Versions("2026-10-01", "2026-10-01", "2026-10-01"));
    }

    @Test
    @DisplayName("토큰 수명 · 재사용 유예 · family 절대 수명이 application.yml 값으로 바인딩되어 회전 정책 빈 하나가 되고, refresh 저장소는 Redis 어댑터 하나다")
    void tokenPolicy() {
        JwtIssuanceProperties issuance = applicationContext.getBean(JwtIssuanceProperties.class);
        assertThat(issuance.accessTokenTtl()).isEqualTo(Duration.ofMinutes(30));
        assertThat(issuance.refreshTokenTtl()).isEqualTo(Duration.ofDays(14));
        assertThat(applicationContext.getBean(AuthTokenProperties.class)).isEqualTo(new AuthTokenProperties(Duration.ofSeconds(30), 3, Duration.ofDays(30)));
        assertThat(applicationContext.getBean(RefreshTokenRotationPolicy.class))
            .isEqualTo(new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30)));
        assertThat(applicationContext.getBean(RefreshTokenStorePort.class)).isInstanceOf(RefreshTokenRedisAdapter.class);
        assertThat(applicationContext.getBean(AccessTokenRevocationPort.class)).isInstanceOf(AccessTokenRevocationRedisAdapter.class);
        assertThat(applicationContext.getEnvironment().getProperty("management.health.redis.enabled")).isEqualTo("false");
    }

    @Test
    @DisplayName("시도 제한은 application.yml 이 켜고(플레이스홀더 기본값 true, 로그인 5회 · 15분, 가입 5회 · 10분) test 키(application-test.yml)로 바인딩되어 "
        + "정책 빈 하나가 되고, 계수기는 Redis 어댑터 하나다")
    void loginGuard() throws IOException {
        // 켬은 환경변수 플레이스홀더의 기본값이다 — AUTH_LOGIN_GUARD_ENABLED 가 없으면 true 로 풀린다
        assertThat(String.valueOf(loadYaml("application.yml").getFirst().getProperty("auth.login-guard.enabled")))
            .isEqualTo("${AUTH_LOGIN_GUARD_ENABLED:true}");
        AuthLoginGuardProperties properties = applicationContext.getBean(AuthLoginGuardProperties.class);
        assertThat(properties.enabled()).isTrue();
        assertThat(properties.hashKeyBytes()).isEqualTo(TestLoginGuard.properties().hashKeyBytes());
        assertThat(applicationContext.getBean(LoginGuardPolicy.class)).isEqualTo(new LoginGuardPolicy(true,
            new LoginAttemptPolicy(5, Duration.ofMinutes(15)), new LoginAttemptPolicy(5, Duration.ofMinutes(10))));
        assertThat(applicationContext.getBean(LoginAttemptCounterPort.class)).isInstanceOf(LoginAttemptRedisAdapter.class);
    }

    @Test
    @DisplayName("고객 비밀번호 재설정은 application.yml 이 기본으로 끄고(플레이스홀더 기본값 false), 저장소는 Redis · 메일은 SMTP 어댑터 하나씩이다 (#1879)")
    void customerPasswordResetWiring() throws IOException {
        assertThat(String.valueOf(loadYaml("application.yml").getFirst().getProperty("auth.customer-password-reset.enabled")))
            .isEqualTo("${AUTH_CUSTOMER_PASSWORD_RESET_ENABLED:false}");
        assertThat(applicationContext.getBean(CustomerPasswordResetStorePort.class)).isInstanceOf(CustomerPasswordResetRedisAdapter.class);
        assertThat(applicationContext.getBean(CustomerPasswordResetMailPort.class)).isInstanceOf(CustomerPasswordResetSmtpAdapter.class);
    }

    @Test
    @DisplayName("회원 탈퇴 실행은 application.yml 이 기본으로 끄고(플레이스홀더 기본값 false), 꺼져 있으면 탈퇴 토픽을 요구하지 않는다 (#884)")
    void withdrawalIsOffByDefault() throws IOException {
        PropertySource<?> defaults = loadYaml("application.yml").getFirst();

        assertThat(String.valueOf(defaults.getProperty("auth.withdrawal.enabled"))).isEqualTo("${AUTH_WITHDRAWAL_ENABLED:false}");
        assertThat(String.valueOf(defaults.getProperty("auth.withdrawal.recent-login-window"))).isEqualTo("10m");
        assertThat(IntStream.range(0, 10).mapToObj(index -> String.valueOf(defaults.getProperty("commerce.messaging.required-topics[" + index + "]"))))
            .noneMatch(topic -> topic.contains("member-withdrawn"));
    }

    /** 프로파일 yml 이 스위치를 리터럴로 덮으면 그 프로파일에서는 {@code AUTH_LOGIN_GUARD_ENABLED} 로 끄고 켜는 방법이 조용히 먹지 않는다 (security-guide.md §12-4). */
    @ParameterizedTest
    @ValueSource(strings = {"application-local.yml", "application-dev.yml", "application-test.yml"})
    @DisplayName("프로파일 yml(local · dev · test)은 auth.login-guard.enabled 를 덮지 않는다 — 켜고 끄는 값은 application.yml 의 플레이스홀더 하나다")
    void profileYamlsDoNotOverrideLoginGuardSwitch(String file) throws IOException {
        List<PropertySource<?>> sources = loadYaml(file);

        assertThat(sources).isNotEmpty().allSatisfy(source -> assertThat(source.containsProperty("auth.login-guard.enabled")).as(file).isFalse());
    }

    private static List<PropertySource<?>> loadYaml(String file) throws IOException {
        return new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
    }

    @Test
    @DisplayName("서비스 이름 · 포트 · 스키마가 service-inventory.md 와 같다")
    void serviceIdentity() {
        Environment environment = applicationContext.getEnvironment();

        assertThat(environment.getProperty("spring.application.name")).isEqualTo("auth-service");
        assertThat(environment.getProperty("server.port")).isEqualTo("8081");
        assertThat(environment.getProperty("spring.jpa.properties.hibernate.default_schema")).isEqualTo("auth");
    }

    /**
     * 탈퇴 미리보기의 order-service 호출 (#884 BE-3a). 서비스 토큰 발급기는 사용자 access 토큰 발급기와 별개의 빈 하나이고, 관측 클라이언트 타임아웃 · 서킷 4xx 제외 ·
     * 배송 완료 차단 기본값이 yml 대로 조립됐는지 본다. kakao · naver 서킷은 social 설정 그대로다(order-service 설정이 번지지 않는다).
     */
    @Test
    @DisplayName("탈퇴 미리보기 — 서비스 토큰 발급기 · 관측 클라이언트 타임아웃 · order-service 서킷 · 배송 완료 차단 기본값")
    void withdrawalPreviewWiring() {
        Environment environment = applicationContext.getEnvironment();

        assertThat(applicationContext.getBeanNamesForType(InternalTokenIssuer.class)).containsExactly("internalTokenIssuer");
        assertThat(applicationContext.getBeanNamesForType(JwtIssuer.class)).containsExactly("jwtIssuer");
        assertThat(applicationContext.getBeanNamesForType(MemberOrderObservationClient.class)).hasSize(1);
        assertThat(applicationContext.getBean(WithdrawalProperties.class)).isEqualTo(new WithdrawalProperties(false, true, Duration.ofMinutes(10)));
        assertThat(environment.getProperty("spring.cloud.openfeign.client.config.memberOrderObservationClient.connect-timeout")).isEqualTo("1000");
        assertThat(environment.getProperty("spring.cloud.openfeign.client.config.memberOrderObservationClient.read-timeout")).isEqualTo("3000");

        CircuitBreakerRegistry circuitBreakers = applicationContext.getBean(CircuitBreakerRegistry.class);
        CircuitBreakerConfig orderService = circuitBreakers.circuitBreaker("order-service").getCircuitBreakerConfig();
        assertThat(orderService.getIgnoreExceptionPredicate().test(FeignException.errorStatus("observe", feignResponse(401)))).isTrue();
        assertThat(orderService.getIgnoreExceptionPredicate().test(FeignException.errorStatus("observe", feignResponse(503)))).isFalse();
        assertThat(orderService.getSlidingWindowSize()).isEqualTo(20);
        assertThat(orderService.getMinimumNumberOfCalls()).isEqualTo(10);
        assertThat(orderService.getSlowCallDurationThreshold()).isEqualTo(Duration.ofSeconds(2));
        assertThat(orderService.getSlowCallRateThreshold()).isEqualTo(80f);
        CircuitBreakerConfig kakao = circuitBreakers.circuitBreaker("kakao").getCircuitBreakerConfig();
        assertThat(kakao.getSlidingWindowSize()).isEqualTo(10);
        assertThat(kakao.getMinimumNumberOfCalls()).isEqualTo(5);
        assertThat(kakao.getIgnoreExceptionPredicate().test(FeignException.errorStatus("observe", feignResponse(401)))).isFalse();
    }

    private static feign.Response feignResponse(int status) {
        Request request = Request.create(Request.HttpMethod.GET, "http://order-service/x", Map.of(), null, StandardCharsets.UTF_8, null);
        return feign.Response.builder().status(status).request(request).headers(Map.of()).build();
    }

    /** 키에 오타가 있으면 Hibernate 가 조용히 무시한다. yml 값이 아니라 실제로 만들어진 SessionFactory 의 설정을 본다. */
    @Test
    @DisplayName("Hibernate IN 절 파라미터 패딩이 켜져 있다 (coding-conventions.md §9-6)")
    void inClauseParameterPaddingIsEnabled() {
        SessionFactoryImplementor sessionFactory = applicationContext.getBean(EntityManagerFactory.class).unwrap(SessionFactoryImplementor.class);

        assertThat(sessionFactory.getSessionFactoryOptions().inClauseParameterPaddingEnabled()).isTrue();
    }

    @Test
    @DisplayName("헬스 체크는 상태만 낸다 — DB 같은 구성 요소 상세를 싣지 않는다")
    void healthExposesStatusOnly() {
        MvcTestResult result = mockMvc.get().uri("/actuator/health").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("UP");
        assertThat(result).bodyJson().doesNotHavePath("$.components").doesNotHavePath("$.details");
    }

    @Test
    @DisplayName("헬스 구성 요소 경로도 닫혀 있다 — show-components 기본값(never)에서는 루트가 아닌 헬스 경로가 404 다")
    void healthComponentPathIsClosed() {
        // DataSource 가 있으니 db 기여자는 있다. 숨겨져서 404 이고, 구성 요소를 보이게 바꾸면 이 경로가 열린다
        assertThat(mockMvc.get().uri("/actuator/health/db")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/configprops", "/actuator/beans", "/actuator/info"})
    @DisplayName("actuator 는 health 만 노출한다 — local 은 .env 값이 Environment 에 그대로 들어 있다")
    void actuatorExposesHealthOnly(String path) {
        assertThat(mockMvc.get().uri(path)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v3/api-docs", "/v3/api-docs/customer", "/v3/api-docs/admin", "/swagger-ui/index.html", "/webjars/swagger-ui/index.html"})
    @DisplayName("Swagger 는 기본 닫힘이다 — 프로파일이 빠진 배포 환경에서 문서가 열리지 않는다")
    void swaggerIsClosedByDefault(String path) {
        assertThat(mockMvc.get().uri(path)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Nested
    @TestPropertySource(properties = {"springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"})
    @DisplayName("Swagger 를 연 프로파일(local · dev)")
    class SwaggerOpened {

        @Autowired
        private MockMvcTester mockMvc;

        @ParameterizedTest
        @ValueSource(strings = {"customer", "admin"})
        @DisplayName("고객 / 어드민 그룹 문서를 내고, 요청 주소는 상대 경로 / 다")
        void servesGroupDocs(String group) {
            assertThat(mockMvc.get().uri("/v3/api-docs/" + group))
                .hasStatusOk()
                .bodyJson().extractingPath("$.servers[0].url").isEqualTo("/");
        }

        @Test
        @DisplayName("관리자 로그인 · 어드민 회원 조회는 어드민 그룹에만 있고 고객 그룹에는 없다 (#6)")
        void adminApisAreInAdminGroupOnly() {
            assertThat(mockMvc.get().uri("/v3/api-docs/admin")).bodyJson()
                .extractingPath("$.paths").asMap().containsKeys("/api/v1/auth/admin/login", "/api/v1/admin/members");
            assertThat(mockMvc.get().uri("/v3/api-docs/customer")).bodyJson()
                .extractingPath("$.paths").asMap().containsKey("/api/v1/auth/login").doesNotContainKeys("/api/v1/auth/admin/login", "/api/v1/admin/members");
        }

        @Test
        @DisplayName("그룹 없는 기본 문서는 내지 않는다 — 그룹 경로 필터를 거치지 않아 /internal/** 까지 담기 때문이다")
        void defaultDocsAreClosed() {
            assertThat(mockMvc.get().uri("/v3/api-docs")).hasStatus(HttpStatus.NOT_FOUND);
        }

        @Test
        @DisplayName("Swagger UI 가 열린다")
        void servesSwaggerUi() {
            assertThat(mockMvc.get().uri("/swagger-ui/index.html")).hasStatusOk();
        }
    }

    /**
     * 키 이름 · 들여쓰기가 틀려도 오류 없이 드라이버 기본값(true)으로 돈다. yml 값이 아니라 실제로 만들어진 커넥션 풀이 드라이버에 넘기는 속성을 본다.
     * PostgreSQL 에서의 효과(로그 · 예외 메시지에 행 값이 없다)는 {@code ShippingAddressPersistenceAdapterTest} 가 본다.
     */
    @Test
    @DisplayName("커넥션 풀이 드라이버에 logServerErrorDetail=false 를 넘긴다 — 제약 위반 로그에 행 값(DETAIL)이 실리지 않는다 (coding-conventions.md §8)")
    void driverOmitsServerErrorDetail() {
        HikariDataSource dataSource = applicationContext.getBean(HikariDataSource.class);

        assertThat(dataSource.getDataSourceProperties()).containsEntry("logServerErrorDetail", "false");
    }
}
