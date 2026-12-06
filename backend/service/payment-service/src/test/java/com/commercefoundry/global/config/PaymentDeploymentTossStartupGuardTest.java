package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.commercefoundry.global.properties.TossPaymentsProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

class PaymentDeploymentTossStartupGuardTest {

    private static final Path COMPOSE_FILE = Path.of("docker-compose-payment-service.yml").toAbsolutePath();
    private static final String SECRET_KEY = "TOSS_SECRET_KEY";
    private static final String PROFILE = "SPRING_PROFILES_ACTIVE";
    private static List<String> compose;
    private static boolean composeAvailable;

    @TempDir
    Path directory;

    @BeforeAll
    static void findComposeCli(@TempDir Path probeDirectory) throws IOException, InterruptedException {
        String binary = System.getenv("TEST_DOCKER_COMPOSE_BINARY");
        boolean explicit = binary != null && !binary.isBlank();
        compose = explicit ? List.of(binary) : List.of("docker", "compose");
        String ci = System.getenv("CI");
        boolean required = explicit || (ci != null && !ci.isBlank() && !ci.equalsIgnoreCase("false") && !ci.equals("0"));
        try {
            int exit = runCompose(probeDirectory, "version", "--short");
            if (exit == 0) {
                composeAvailable = Files.readString(probeDirectory.resolve("stdout")).strip().matches("v?2\\..*");
            }
        } catch (IOException unavailable) {
            if (required) {
                throw new AssertionError("Docker Compose v2 CLI가 필요합니다", unavailable);
            }
        }
        if (required) {
            assertThat(composeAvailable).as("Docker Compose v2 CLI 사용 가능").isTrue();
        }
    }

    @ParameterizedTest(name = "{0}: 키 환경 일치 {2}")
    @CsvSource({"dev, test_, true", "dev, live_, false", "prod, live_, true", "prod, test_, false"})
    void renderedKeyAndProfileReachTheSpringStartupGuard(String profile, String prefix, boolean accepted)
        throws IOException, InterruptedException {
        assumeTrue(composeAvailable, "Docker Compose v2 CLI가 없습니다");
        String syntheticKey = prefix + "sk_synthetic_fixture_not_a_credential";
        assertThat(render(profile, syntheticKey)).as("Compose config 성공").isZero();
        Map<String, Object> rendered = renderedEnvironment(profile);
        assertThat(rendered.get(PROFILE)).isEqualTo(profile);
        assertThat(syntheticKey.equals(rendered.get(SECRET_KEY))).as("합성 키 전달").isTrue();

        new ApplicationContextRunner().withUserConfiguration(GuardOnlyConfiguration.class)
            .withPropertyValues("spring.config.location=classpath:/application.yml")
            .withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, rendered));
                new ConfigDataApplicationContextInitializer().initialize(context);
                assertThat(sources.stream().anyMatch(source -> "${TOSS_SECRET_KEY}".equals(source.getProperty("toss.secret-key"))))
                    .as("실제 application.yml의 Toss 키 자리표시자").isTrue();
            }).run(context -> {
                if (accepted) {
                    assertThat(context).hasNotFailed().hasSingleBean(TossPaymentsStartupGuard.class);
                    assertThat(context.getEnvironment().getActiveProfiles()).containsExactly(profile);
                    assertThat(syntheticKey.equals(context.getBean(TossPaymentsProperties.class).secretKey()))
                        .as("Spring 프로퍼티에 합성 키 바인딩").isTrue();
                } else {
                    assertThat(context).hasFailed();
                    Throwable failure = context.getStartupFailure();
                    assertThat(failure).isInstanceOf(IllegalStateException.class);
                    String message = failure.getMessage();
                    String expected = profile.equals("dev") ? "test_ 키여야 합니다" : "live_ 키여야 합니다";
                    assertThat(message.contains("toss.secret-key") && message.contains(expected))
                        .as("프로파일과 키 접두사 불일치로 기동 거부").isTrue();
                    assertThat(message.contains(syntheticKey)).as("오류에 합성 키 원문 미포함").isFalse();
                }
            });
    }

    @ParameterizedTest(name = "{0}: 빈 키 명시 {1}")
    @CsvSource({"dev, false", "dev, true", "prod, false", "prod, true"})
    void missingOrEmptyInputStopsBeforeSpring(String profile, boolean explicitEmpty) throws IOException, InterruptedException {
        assumeTrue(composeAvailable, "Docker Compose v2 CLI가 없습니다");
        assertThat(render(profile, explicitEmpty ? "" : null)).isNotZero();
        assertThat(Files.readString(directory.resolve("stderr"))).contains("required variable " + SECRET_KEY);
        assertThat(Files.readString(directory.resolve("stdout"))).isBlank();
    }

    private int render(String profile, String key) throws IOException, InterruptedException {
        // Compose config만 렌더링하는 가상 값이다.
        Map<String, String> values = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("EUREKA_HOST", "discovery.invalid"), Map.entry("EUREKA_PASSWORD", "fixture"),
            Map.entry("DB_URL", "jdbc:postgresql://db.invalid/fixture"), Map.entry("DB_USERNAME", "fixture"),
            Map.entry("DB_PASSWORD", "fixture"), Map.entry("SNOWFLAKE_DATACENTER_ID", "0"),
            Map.entry("JWT_PUBLIC_KEY", "fixture-not-a-key"), Map.entry("INTERNAL_JWT_SECRET", "fixture-not-a-secret"),
            Map.entry("PAYMENT_SERVICE_PORT_DEV", "18184"), Map.entry("PAYMENT_SERVICE_PORT_PROD", "18284"),
            Map.entry("COMMERCE_DOCKER_NETWORK", "fixture-payment-network")));
        // env 파일에 반대 프로파일이 있어도 선택한 서비스의 고정값이 사용되어야 한다.
        values.put(PROFILE, profile.equals("dev") ? "prod" : "dev");
        if (key != null) {
            values.put(SECRET_KEY, key);
        }
        Path envFile = directory.resolve("fixture.env");
        StringBuilder env = new StringBuilder();
        values.forEach((name, value) -> env.append(name).append("='").append(value).append("'\n"));
        Files.writeString(envFile, env);
        Files.copy(COMPOSE_FILE, directory.resolve(COMPOSE_FILE.getFileName()));
        return runCompose(directory, "-p", "payment-startup-fixture", "--env-file", envFile.toString(),
            "-f", COMPOSE_FILE.getFileName().toString(), "config", "--no-env-resolution", "--format", "json", "payment-service-" + profile);
    }

    private Map<String, Object> renderedEnvironment(String profile) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Map<?, ?> model = new Yaml(new SafeConstructor(options)).load(Files.readString(directory.resolve("stdout")));
        Map<?, ?> services = (Map<?, ?>) model.get("services");
        String serviceName = "payment-service-" + profile;
        assertThat(services.keySet().stream().map(String::valueOf).toList()).containsExactly(serviceName);
        Map<?, ?> service = (Map<?, ?>) services.get(serviceName);
        Map<?, ?> environment = (Map<?, ?>) service.get("environment");
        Map<String, Object> rendered = new LinkedHashMap<>();
        environment.forEach((key, value) -> rendered.put(String.valueOf(key), value));
        return rendered;
    }

    private static int runCompose(Path workingDirectory, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(compose);
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile())
            .redirectOutput(workingDirectory.resolve("stdout").toFile())
            .redirectError(workingDirectory.resolve("stderr").toFile());
        Map<String, String> childEnvironment = builder.environment();
        childEnvironment.keySet().retainAll(List.of("PATH", "SystemRoot", "PATHEXT", "TEMP", "TMP"));
        childEnvironment.put("DOCKER_CONFIG", Files.createDirectory(workingDirectory.resolve("docker-config")).toString());
        childEnvironment.put("DOCKER_HOST", "tcp://127.0.0.1:1");
        Process process = builder.start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Compose CLI가 30초 안에 종료되지 않았습니다");
        }
        return process.exitValue();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TossPaymentsProperties.class)
    static class GuardOnlyConfiguration {
        @Bean
        static TossPaymentsStartupGuard tossPaymentsStartupGuard(Environment environment) {
            return PaymentServiceBeansConfig.tossPaymentsStartupGuard(environment);
        }
    }
}
