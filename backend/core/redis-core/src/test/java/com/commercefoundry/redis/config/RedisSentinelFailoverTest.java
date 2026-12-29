package com.commercefoundry.redis.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

@EnabledIfEnvironmentVariable(named = "CF_TEST_REDIS_SENTINEL", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class RedisSentinelFailoverTest {

    private static final String DATA_PASSWORD = "fixture-only-data-password";
    private static final String SENTINEL_PASSWORD = "fixture-only-sentinel-password";

    @Test
    void sameSentinelClientWritesAfterPromotionAndOldStandaloneSignalsReadOnly(CapturedOutput output) throws IOException {
        int masterPort;
        int replicaPort;
        int sentinelPort;
        try (ServerSocket master = reservePort(); ServerSocket replica = reservePort(); ServerSocket sentinel = reservePort()) {
            masterPort = master.getLocalPort();
            replicaPort = replica.getLocalPort();
            sentinelPort = sentinel.getLocalPort();
        }

        String fixture = """
            set -eu
            redis-server --bind 127.0.0.1 --port %1$d --requirepass %4$s --masterauth %4$s --save '' --appendonly no --daemonize yes
            redis-server --bind 127.0.0.1 --port %2$d --requirepass %4$s --masterauth %4$s --save '' --appendonly no \
              --replicaof 127.0.0.1 %1$d --daemonize yes
            cat >/tmp/fixture-sentinel.conf <<'CONF'
            bind 127.0.0.1
            port %3$d
            requirepass %5$s
            sentinel monitor fixture-master 127.0.0.1 %1$d 1
            sentinel auth-pass fixture-master %4$s
            sentinel down-after-milliseconds fixture-master 1000
            sentinel failover-timeout fixture-master 10000
            CONF
            exec redis-server /tmp/fixture-sentinel.conf --sentinel
            """.formatted(masterPort, replicaPort, sentinelPort, DATA_PASSWORD, SENTINEL_PASSWORD);

        try (GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withNetworkMode("host")
            .withCommand("sh", "-c", fixture)
            .waitingFor(Wait.forLogMessage(".*\\+monitor master fixture-master.*\\n", 1))) {
            redis.start();
            await(() -> command(redis, replicaPort, "INFO", "replication").contains("master_link_status:up"));
            await(() -> sentinel(redis, sentinelPort, "REPLICAS", "fixture-master").contains("127.0.0.1:" + replicaPort));

            ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
                .withUserConfiguration(RedisConfigurer.class)
                .withPropertyValues(
                    "spring.data.redis.host=127.0.0.1",
                    "spring.data.redis.port=" + masterPort,
                    "spring.data.redis.password=" + DATA_PASSWORD,
                    "spring.data.redis.timeout=1s", "spring.data.redis.connect-timeout=2s");

            runner.run(standalone -> {
                assertThat(standalone).hasNotFailed();
                var oldProbe = new RedisWriteProbe(standalone.getBean(StringRedisTemplate.class), "auth");
                oldProbe.check();
                runner.withPropertyValues("spring.data.redis.sentinel.master=fixture-master",
                        "spring.data.redis.sentinel.nodes=127.0.0.1:" + sentinelPort,
                        "spring.data.redis.sentinel.username=",
                        "spring.data.redis.sentinel.password=" + SENTINEL_PASSWORD)
                    .run(sentinel -> {
                        assertThat(sentinel).hasNotFailed();
                        var client = sentinel.getBean(StringRedisTemplate.class);
                        client.opsForValue().set("auth:failover-test:before", "before", Duration.ofMinutes(2));
                        await(() -> "before".equals(command(redis, replicaPort, "GET", "auth:failover-test:before").strip()));

                        assertThat(sentinel(redis, sentinelPort, "FAILOVER", "fixture-master").strip()).isEqualTo("OK");
                        await(() -> sentinel(redis, sentinelPort, "GET-MASTER-ADDR-BY-NAME", "fixture-master")
                            .strip().equals("127.0.0.1\n" + replicaPort));
                        await(() -> command(redis, masterPort, "ROLE").startsWith("slave"));
                        assertThat(command(redis, masterPort, "SET", "auth:failover-test:old", "value", "EX", "60"))
                            .contains("READONLY");
                        oldProbe.check();
                        oldProbe.check();
                        assertThat(output.getAll()).contains("REDIS_WRITE_PROBE_DOWN");

                        await(() -> canWrite(client));
                        assertThat(command(redis, replicaPort, "GET", "auth:failover-test:after").strip()).isEqualTo("after");
                        assertThat(client.opsForValue().get("auth:failover-test:before")).isEqualTo("before");
                    });
            });
        }
    }

    private static boolean canWrite(StringRedisTemplate client) {
        try {
            client.opsForValue().set("auth:failover-test:after", "after", Duration.ofMinutes(2));
            return true;
        } catch (DataAccessException e) {
            return false;
        }
    }

    private static ServerSocket reservePort() throws IOException {
        return new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    }

    private static String command(GenericContainer<?> redis, int port, String... args) {
        return redisCli(redis, port, DATA_PASSWORD, args);
    }

    private static String sentinel(GenericContainer<?> redis, int port, String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "SENTINEL";
        System.arraycopy(args, 0, command, 1, args.length);
        return redisCli(redis, port, SENTINEL_PASSWORD, command);
    }

    private static String redisCli(GenericContainer<?> redis, int port, String password, String[] args) {
        var command = new ArrayList<>(List.of(
            "redis-cli", "--raw", "-p", Integer.toString(port), "--no-auth-warning", "-a", password));
        command.addAll(List.of(args));
        try {
            var result = redis.execInContainer(command.toArray(String[]::new));
            assertThat(result.getExitCode()).isZero();
            return result.getStdout();
        } catch (IOException e) {
            throw new AssertionError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("Redis 테스트 토폴로지 전환 제한 시간").isLessThan(deadline);
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
