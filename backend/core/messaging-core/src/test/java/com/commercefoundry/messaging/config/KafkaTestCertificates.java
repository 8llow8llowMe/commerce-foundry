package com.commercefoundry.messaging.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

record KafkaTestCertificates(Path brokerStore, String storePassword, String encodedCa) {

    static KafkaTestCertificates forHost(Path directory, String host) throws IOException, InterruptedException {
        Path caStore = directory.resolve("ca.p12");
        Path caCertificate = directory.resolve("ca.pem");
        Path brokerStore = directory.resolve("broker.p12");
        Path brokerRequest = directory.resolve("broker.csr");
        Path brokerCertificate = directory.resolve("broker.pem");
        String password = UUID.randomUUID().toString();
        String subjectAlternativeName = host.contains(":") || host.matches("[0-9.]+") ? "IP:" + host : "DNS:" + host;

        keytool(caStore, password, "-genkeypair", "-alias", "ca", "-keyalg", "RSA",
            "-dname", "CN=Kafka integration test CA", "-validity", "2", "-ext", "bc=ca:true",
            "-ext", "ku=keyCertSign,cRLSign");
        keytool(caStore, password, "-exportcert", "-alias", "ca", "-rfc", "-file", caCertificate.toString());
        keytool(brokerStore, password, "-genkeypair", "-alias", "broker", "-keyalg", "RSA",
            "-dname", "CN=Kafka integration test broker", "-validity", "1");
        keytool(brokerStore, password, "-certreq", "-alias", "broker", "-file", brokerRequest.toString());
        keytool(caStore, password, "-gencert", "-alias", "ca", "-rfc", "-infile", brokerRequest.toString(),
            "-outfile", brokerCertificate.toString(), "-validity", "1", "-ext", "san=" + subjectAlternativeName,
            "-ext", "ku=digitalSignature,keyEncipherment", "-ext", "eku=serverAuth");
        keytool(brokerStore, password, "-importcert", "-noprompt", "-alias", "ca",
            "-file", caCertificate.toString());
        keytool(brokerStore, password, "-importcert", "-noprompt", "-alias", "broker",
            "-file", brokerCertificate.toString());

        return new KafkaTestCertificates(brokerStore, password,
            Base64.getEncoder().encodeToString(Files.readAllBytes(caCertificate)));
    }

    private static void keytool(Path store, String password, String... arguments)
        throws IOException, InterruptedException {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        List<String> command = new ArrayList<>(List.of(
            Path.of(System.getProperty("java.home"), "bin", executable).toString(),
            "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", password
        ));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                throw new IOException("keytool timed out: " + arguments[0]);
            }
            if (process.exitValue() != 0) {
                throw new IOException("keytool " + arguments[0] + " exited with " + process.exitValue());
            }
        } finally {
            process.destroyForcibly();
        }
    }
}
