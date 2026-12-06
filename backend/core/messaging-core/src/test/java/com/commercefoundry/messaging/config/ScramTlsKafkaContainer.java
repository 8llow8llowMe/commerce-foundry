package com.commercefoundry.messaging.config;

import com.commercefoundry.messaging.support.MessagingKafkaContainers;
import com.github.dockerjava.api.command.InspectContainerResponse;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

final class ScramTlsKafkaContainer extends GenericContainer<ScramTlsKafkaContainer> {

    private static final int KAFKA_PORT = 9092;
    private static final String USERNAME = "messaging-integration";

    private final String password = UUID.randomUUID().toString();
    private final String host;
    private final KafkaTestCertificates certificates;

    ScramTlsKafkaContainer(Path directory) throws IOException, InterruptedException {
        super(MessagingKafkaContainers.IMAGE);
        String dockerHost = getHost();
        host = dockerHost.startsWith("[") ? dockerHost.substring(1, dockerHost.length() - 1) : dockerHost;
        certificates = KafkaTestCertificates.forHost(directory, host);

        withExposedPorts(KAFKA_PORT);
        withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx512m");
        withCopyFileToContainer(MountableFile.forHostPath(certificates.brokerStore(), 0444),
            "/tmp/messaging-test-broker.p12");
        withCommand("/bin/bash", "-ec", """
            until [ -f /tmp/messaging-test-ready ]; do sleep 0.1; done
            exec /tmp/messaging-test-start.sh
            """);
        waitingFor(Wait.forLogMessage(".*Kafka Server started.*\\n", 1).withStartupTimeout(Duration.ofSeconds(90)));
    }

    @Override
    protected void containerIsStarting(InspectContainerResponse containerInfo) {
        // Docker has assigned the published port, so Kafka metadata can advertise the same TLS endpoint.
        String properties = """
            process.roles=broker,controller
            node.id=1
            controller.quorum.voters=1@127.0.0.1:9094
            controller.listener.names=CONTROLLER
            listeners=SECURE://0.0.0.0:9092,BROKER://127.0.0.1:9093,CONTROLLER://127.0.0.1:9094
            advertised.listeners=SECURE://%s,BROKER://127.0.0.1:9093
            listener.security.protocol.map=SECURE:SASL_SSL,BROKER:PLAINTEXT,CONTROLLER:PLAINTEXT
            inter.broker.listener.name=BROKER
            sasl.enabled.mechanisms=SCRAM-SHA-512
            listener.name.secure.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;
            ssl.keystore.type=PKCS12
            ssl.keystore.location=/tmp/messaging-test-broker.p12
            ssl.keystore.password=%s
            ssl.key.password=%s
            log.dirs=/tmp/messaging-test-data
            offsets.topic.replication.factor=1
            auto.create.topics.enable=false
            """.formatted(bootstrapServers(), certificates.storePassword(), certificates.storePassword());
        copyFileToContainer(Transferable.of(properties, 0444), "/tmp/messaging-test.properties");
        String startScript = """
            #!/bin/bash
            set -euo pipefail
            /opt/kafka/bin/kafka-storage.sh format --cluster-id "$(/opt/kafka/bin/kafka-storage.sh random-uuid)" \
              --config /tmp/messaging-test.properties --add-scram 'SCRAM-SHA-512=[name=%s,password=%s]'
            exec /opt/kafka/bin/kafka-server-start.sh /tmp/messaging-test.properties
            """.formatted(USERNAME, password);
        copyFileToContainer(Transferable.of(startScript, 0755), "/tmp/messaging-test-start.sh");
        copyFileToContainer(Transferable.of("", 0444), "/tmp/messaging-test-ready");
    }

    String bootstrapServers() {
        String address = host.contains(":") ? "[" + host + "]" : host;
        return address + ":" + getMappedPort(KAFKA_PORT);
    }

    String username() {
        return USERNAME;
    }

    String password() {
        return password;
    }

    String encodedCa() {
        return certificates.encodedCa();
    }
}
