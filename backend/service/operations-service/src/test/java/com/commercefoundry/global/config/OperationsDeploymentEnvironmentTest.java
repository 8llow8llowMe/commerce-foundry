package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24DetailImageStorageConfig;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.config.StorageConfigurer;
import com.commercefoundry.storage.config.StoragePropertiesConfig;
import com.commercefoundry.storage.properties.StorageProperties;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 배포 Compose 의 해석 결과를 실제 yml 과 저장소 · 카페24 이관 설정 빈까지 연결한다 (#1881). 값은 모두 합성이고 어디에도 접속하지 않는다.
 *
 * <p>Docker 데몬 없이 Compose CLI 만 쓴다. CLI 가 없는 로컬은 건너뛰고 CI 에서는 실패한다. 독립 실행 파일은 {@code TEST_DOCKER_COMPOSE_BINARY} 로 지정한다(테스트 전용).
 */
class OperationsDeploymentEnvironmentTest {

    private static final Path COMPOSE_FILE = Path.of("docker-compose-operations-service.yml").toAbsolutePath();
    private static final String RESULT_BUCKET = "fixture-result-bucket";
    private static final String STAGING_BUCKET = "fixture-staging-bucket";
    private static final String PUBLIC_BUCKET = "fixture-public-bucket";
    private static final String STAGING_KEY = "fixture-staging-access";
    private static final String PUBLIC_KEY = "fixture-public-access";
    private static final List<String> SECRETS = List.of("fixture-result-secret", "fixture-staging-secret", "fixture-public-secret");
    private static List<String> compose;
    private static boolean composeAvailable;

    @TempDir
    Path directory;

    @BeforeAll
    static void findComposeCli(@TempDir Path probeDirectory) throws IOException, InterruptedException {
        String binary = System.getenv("TEST_DOCKER_COMPOSE_BINARY");
        boolean explicit = binary != null && !binary.isBlank();
        compose = explicit ? List.of(binary) : List.of("docker", "compose");
        boolean required = explicit || Boolean.parseBoolean(System.getenv("CI"));
        try {
            composeAvailable = runCompose(probeDirectory, "version") == 0;
        } catch (IOException unavailable) {
            composeAvailable = false;
        }
        assertThat(composeAvailable || !required).as("Compose CLI 가 필요하다. CI 에서는 누락을 건너뛰지 않는다").isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void startsWithEverythingOffAndIgnoresTheProductStorageKeys(String profile) throws Exception {
        // product 가 쓰는 STORAGE_* 는 같은 Vault 경로에 있다. 켜짐까지 들어 있어도 operations 에 닿지 않아야 한다.
        var environment = render(profile, productStorage());
        assertThat(environment).containsEntry("STORAGE_ENABLED", "false").containsEntry("CAFE24_DETAIL_IMAGE_ENABLED", "false")
            .containsEntry("SPRING_PROFILES_INCLUDE_0", "assistant-off");
        assertThat(environment.values().stream().map(String::valueOf)).noneMatch(value -> value.contains("product-"));

        application(environment).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(S3Client.class);
            var storage = context.getBean(StorageProperties.class);
            assertThat(storage.enabled()).isFalse();
            assertThat(storage.bucket()).isNullOrEmpty();
            assertThat(context.getBean(Cafe24DetailImageProperties.class).enabled()).isFalse();
            // assistant-off 는 설정 파일이 없는 이름이다. 운영 비서의 모델 설정이 하나도 올라오지 않아야 한다.
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactlyInAnyOrder("assistant-off", profile);
            assertThat(context.getEnvironment().getProperty("ai.features.assistant-financial.provider")).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void passesTheDedicatedKeysToTheResultStorage(String profile) throws Exception {
        var values = productStorage();
        values.putAll(resultStorage());

        application(render(profile, values)).run(context -> {
            assertThat(context).hasNotFailed();
            var storage = context.getBean(StorageProperties.class);
            assertThat(storage.enabled()).isTrue();
            assertThat(storage.endpoint()).isEqualTo("https://result.example.com");
            assertThat(storage.region()).isEqualTo("result-region");
            assertThat(storage.bucket()).isEqualTo(RESULT_BUCKET);
            assertThat(storage.accessKey()).isEqualTo("fixture-result-access");
            assertThat(storage.secretKey()).isEqualTo("fixture-result-secret");
            assertThat(storage.publicBaseUrl()).isEqualTo("https://result-base.example.com");
            assertThat(context.getBean(Cafe24DetailImageProperties.class).enabled()).isFalse();
        });
    }

    /** 스위치만 옮기고 값을 빠뜨리면 product 값으로 대신 뜨지 않고 멈춘다. */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void refusesToStartWhenOnlyTheProductKeysAreFilled(String profile) throws Exception {
        var values = productStorage();
        values.put("OPERATIONS_STORAGE_ENABLED", "true");

        application(render(profile, values)).run(context -> assertStartupFailure(context.getStartupFailure(), "storage.bucket"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void connectsEveryCafe24ImageSetting(String profile) throws Exception {
        application(render(profile, cafe24())).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Cafe24ManagedImageStoragePort.class).hasSingleBean(Cafe24StagedImageStoragePort.class);
            var properties = context.getBean(Cafe24DetailImageProperties.class);
            assertThat(properties.enabled()).isTrue();
            assertThat(properties.allowedHosts()).containsExactly("images.example.com", "cdn.example.com");
            assertThat(properties.mediaBaseUrl()).isEqualTo("https://media.example.com");
            assertStorage(properties.stagingStorage(), "https://staging.example.com", "staging-region", STAGING_BUCKET, STAGING_KEY, "fixture-staging-secret");
            assertStorage(properties.storage(), "https://public.example.com", "public-region", PUBLIC_BUCKET, PUBLIC_KEY, "fixture-public-secret");
        });
    }

    /** 기동 검사가 막는 조합이 배포 값에서도 그대로 막힌다. 오류에는 비밀값이 없어야 한다. */
    @ParameterizedTest(name = "{0}: {1}={2}")
    @CsvSource({
        "dev, CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET, fixture-public-bucket, staging-storage.bucket",
        "prod, CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET, fixture-public-bucket, staging-storage.bucket",
        "dev, CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY, fixture-public-access, staging-storage.access-key",
        "prod, CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY, fixture-public-access, staging-storage.access-key",
        "dev, OPERATIONS_STORAGE_BUCKET, fixture-public-bucket, 작업 결과 저장소의 버킷",
        "prod, OPERATIONS_STORAGE_BUCKET, fixture-public-bucket, 작업 결과 저장소의 버킷",
        "dev, OPERATIONS_STORAGE_ENABLED, false, storage.enabled",
        "prod, OPERATIONS_STORAGE_ENABLED, false, storage.enabled",
        "prod, CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL, '', media-base-url",
        "prod, CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY, '', storage.secret-key"
    })
    void refusesUnsafeOrIncompleteCafe24Settings(String profile, String variable, String value, String problem) throws Exception {
        var values = cafe24();
        values.put(variable, value);

        application(render(profile, values)).run(context -> assertStartupFailure(context.getStartupFailure(), problem));
    }

    @ParameterizedTest
    @CsvSource({"dev, update", "prod, none"})
    void addsTheAssistantProfileWithoutReplacingTheEnvironmentProfile(String profile, String ddlAuto) throws Exception {
        application(render(profile, Map.of("OPERATIONS_ASSISTANT_PROVIDER", "openai"))).run(context -> {
            assertThat(context).hasNotFailed();
            var environment = context.getEnvironment();
            assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("assistant-openai", profile);
            assertThat(environment.getProperty("ai.features.assistant-financial.provider")).isEqualTo("openai");
            assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo(ddlAuto);
            // 지표의 환경 이름은 spring.profiles.active 를 그대로 쓴다. 프로파일을 더해도 dev · prod 로 남아야 한다.
            assertThat(environment.getProperty("spring.profiles.active")).isEqualTo(profile);
        });
    }

    /** 잘못된 값이 비용을 내거나 반대 환경의 프로파일을 섞지 않는다. */
    @ParameterizedTest
    @CsvSource({"prod, dev", "prod, false", "dev, prod", "dev, true"})
    void anyOtherAssistantProviderLeavesTheAssistantOff(String profile, String provider) throws Exception {
        application(render(profile, Map.of("OPERATIONS_ASSISTANT_PROVIDER", provider))).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactlyInAnyOrder("assistant-" + provider, profile);
            assertThat(context.getEnvironment().getProperty("ai.features.assistant-financial.provider")).isNull();
        });
    }

    /** 쉼표로 여러 프로파일을 끼워 넣는 값은 일부만 적용되지 않고 기동을 멈춘다. */
    @ParameterizedTest
    @CsvSource({"prod, 'openai,dev'", "prod, 'openai, dev'", "prod, ',dev'", "dev, 'openai,prod'"})
    void refusesAnAssistantProviderThatListsProfiles(String profile, String provider) throws Exception {
        var rendered = render(profile, Map.of("OPERATIONS_ASSISTANT_PROVIDER", provider));

        assertThatThrownBy(() -> application(rendered).run(context -> assertThat(context).hasNotFailed())).hasStackTraceContaining("assistant-" + provider);
    }

    private static Map<String, String> productStorage() {
        return new LinkedHashMap<>(Map.of(
            "STORAGE_ENABLED", "true", "STORAGE_ENDPOINT", "https://product-storage.example.com", "STORAGE_REGION", "product-region",
            "STORAGE_BUCKET", "product-bucket", "STORAGE_ACCESS_KEY", "product-access", "STORAGE_SECRET_KEY", "product-secret",
            "STORAGE_PUBLIC_BASE_URL", "https://product-cdn.example.com"));
    }

    private static Map<String, String> resultStorage() {
        return Map.of(
            "OPERATIONS_STORAGE_ENABLED", "true", "OPERATIONS_STORAGE_ENDPOINT", "https://result.example.com", "OPERATIONS_STORAGE_REGION", "result-region",
            "OPERATIONS_STORAGE_BUCKET", RESULT_BUCKET, "OPERATIONS_STORAGE_ACCESS_KEY", "fixture-result-access",
            "OPERATIONS_STORAGE_SECRET_KEY", "fixture-result-secret", "OPERATIONS_STORAGE_PUBLIC_BASE_URL", "https://result-base.example.com");
    }

    private static Map<String, String> cafe24() {
        var values = new LinkedHashMap<>(resultStorage());
        values.put("CAFE24_DETAIL_IMAGE_ENABLED", "true");
        values.put("CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS", "images.example.com,cdn.example.com");
        values.put("CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL", "https://media.example.com");
        values.put("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ENDPOINT", "https://staging.example.com");
        values.put("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_REGION", "staging-region");
        values.put("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET", STAGING_BUCKET);
        values.put("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY", STAGING_KEY);
        values.put("CAFE24_DETAIL_IMAGE_STAGING_STORAGE_SECRET_KEY", "fixture-staging-secret");
        values.put("CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT", "https://public.example.com");
        values.put("CAFE24_DETAIL_IMAGE_STORAGE_REGION", "public-region");
        values.put("CAFE24_DETAIL_IMAGE_STORAGE_BUCKET", PUBLIC_BUCKET);
        values.put("CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY", PUBLIC_KEY);
        values.put("CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY", "fixture-public-secret");
        return values;
    }

    private static void assertStorage(Cafe24DetailImageProperties.Storage storage, String endpoint, String region, String bucket, String accessKey, String secretKey) {
        assertThat(List.of(storage.endpoint(), storage.region(), storage.bucket(), storage.accessKey(), storage.secretKey()))
            .containsExactly(endpoint, region, bucket, accessKey, secretKey);
    }

    private static void assertStartupFailure(Throwable failure, String problem) {
        assertThat(failure).as("기동 실패").isNotNull();
        var trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).contains(problem).doesNotContain(SECRETS).doesNotContain("product-secret");
    }

    /** 컨테이너 환경변수만 남기고 실제 yml(application · 프로파일)을 읽는다. */
    private static ApplicationContextRunner application(Map<String, Object> rendered) {
        return new ApplicationContextRunner()
            .withUserConfiguration(StoragePropertiesConfig.class, StorageConfigurer.class, Cafe24DetailImageStorageConfig.class)
            .withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, rendered));
                new ConfigDataApplicationContextInitializer().initialize(context);
            });
    }

    private Map<String, Object> render(String profile, Map<String, String> inputs) throws IOException, InterruptedException {
        assumeTrue(composeAvailable, "Compose CLI 없음 — CI 에서 실제 배포 설정을 검증한다");
        Map<String, String> values = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("EUREKA_HOST", "discovery.invalid"), Map.entry("EUREKA_PASSWORD", "fixture"),
            Map.entry("DB_URL", "jdbc:postgresql://db.invalid/fixture"), Map.entry("DB_USERNAME", "fixture"), Map.entry("DB_PASSWORD", "fixture"),
            Map.entry("SNOWFLAKE_DATACENTER_ID", "0"), Map.entry("JWT_PUBLIC_KEY", "fixture-not-a-key"), Map.entry("INTERNAL_JWT_SECRET", "fixture-not-a-secret"),
            Map.entry("OPERATIONS_SERVICE_PORT_DEV", "18186"), Map.entry("OPERATIONS_SERVICE_PORT_PROD", "18286"),
            Map.entry("COMMERCE_DOCKER_NETWORK", "fixture-operations-network"),
            // 배포 값에 반대 프로파일이 있어도 서비스에 고정한 값이 이긴다.
            Map.entry("SPRING_PROFILES_ACTIVE", profile.equals("dev") ? "prod" : "dev")));
        values.putAll(inputs);
        StringBuilder env = new StringBuilder();
        values.forEach((name, value) -> env.append(name).append("='").append(value).append("'\n"));
        Files.writeString(directory.resolve("fixture.env"), env);
        Files.copy(COMPOSE_FILE, directory.resolve(COMPOSE_FILE.getFileName()));
        String service = "operations-service-" + profile;
        int exit = runCompose(directory, "-p", "operations-deployment-fixture", "--env-file", "fixture.env", "-f", COMPOSE_FILE.getFileName().toString(),
            "config", "--no-env-resolution", "--format", "json", service);
        assertThat(exit).as("%s 의 Compose config 해석", profile).isZero();

        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Map<?, ?> model = new Yaml(new SafeConstructor(options)).load(Files.readString(directory.resolve("stdout")));
        Map<?, ?> container = (Map<?, ?>) ((Map<?, ?>) model.get("services")).get(service);
        Map<String, Object> rendered = new LinkedHashMap<>();
        ((Map<?, ?>) container.get("environment")).forEach((key, value) -> rendered.put(String.valueOf(key), value));
        return rendered;
    }

    private static int runCompose(Path workingDirectory, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(compose);
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile())
            .redirectOutput(workingDirectory.resolve("stdout").toFile())
            .redirectError(workingDirectory.resolve("stderr").toFile());
        // 실제 환경변수가 합성 env 파일보다 우선하지 않게 실행에 필요한 것만 남긴다.
        Map<String, String> childEnvironment = builder.environment();
        childEnvironment.keySet().retainAll(List.of("PATH", "SystemRoot", "PATHEXT", "TEMP", "TMP"));
        childEnvironment.put("DOCKER_CONFIG", Files.createDirectory(workingDirectory.resolve("docker-config")).toString());
        childEnvironment.put("DOCKER_HOST", "tcp://127.0.0.1:1");
        Process process = builder.start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Compose CLI 가 30초 안에 종료되지 않았다");
        }
        return process.exitValue();
    }
}
