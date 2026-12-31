package com.commercefoundry.storage.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.storage.properties.StorageProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class S3MultipartObjectStorageClientTest {

    @Test
    void signsOnlyTheSelectedPartAndTheBrowserSuppliesItsLength() {
        String checksum = Base64.getEncoder().encodeToString(new byte[32]);
        String objectKey = "quarantine/04aa33e1-1d92-42de-9f2d-e0a5ca77e001";
        try (var client = ObjectStorageClients.createMultipart(properties("https://internal.example"), properties("https://upload.example"))) {
            var ticket = client.presignPart(objectKey, "part-upload", 7, 32 * 1024 * 1024, checksum, Duration.ofMinutes(2));
            URI url = URI.create(ticket.uploadUrl());
            Map<String, String> query = Arrays.stream(url.getRawQuery().split("&")).map(value -> value.split("=", 2))
                .collect(Collectors.toMap(value -> value[0], value -> URLDecoder.decode(value[1], StandardCharsets.UTF_8)));

            assertThat(url.getHost()).isEqualTo("upload.example");
            assertThat(url.getPath()).isEqualTo("/quarantine-dev/" + objectKey);
            assertThat(query).containsEntry("uploadId", "part-upload")
                .containsEntry("partNumber", "7").containsEntry("X-Amz-Expires", "120").containsKey("X-Amz-Signature");
            assertThat(query.get("X-Amz-SignedHeaders").split(";")).contains("host", "content-length", "x-amz-checksum-sha256");
            assertThat(ticket.headers()).containsExactlyEntriesOf(Map.of("x-amz-checksum-sha256", checksum));
            assertThat(ticket.toString()).doesNotContain("X-Amz-Signature", "part-upload");
        }
    }

    @Test
    void onlyEnabledVersioningOnTheConfiguredInternalBucketAllowsNewUploads() throws IOException {
        var responses = new ConcurrentLinkedQueue<>(List.of(
            new VersioningReply(200, versioningXml("<Status>Enabled</Status>")),
            new VersioningReply(200, versioningXml("<Status>Suspended</Status>")),
            new VersioningReply(200, versioningXml("")),
            new VersioningReply(200, versioningXml("<Status>Unknown</Status>")),
            new VersioningReply(403, "<Error><Code>AccessDenied</Code><Message>Denied</Message></Error>")
        ));
        var requests = new ConcurrentLinkedQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                var reply = responses.remove();
                var bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/xml");
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var client = ObjectStorageClients.createMultipart(properties("http://127.0.0.1:" + server.getAddress().getPort()),
            properties("https://upload.example"))) {
            assertThat(client.isBucketVersioningEnabled()).isTrue();
            assertThat(client.isBucketVersioningEnabled()).isFalse();
            assertThat(client.isBucketVersioningEnabled()).isFalse();
            assertThat(client.isBucketVersioningEnabled()).isFalse();
            assertThatThrownBy(client::isBucketVersioningEnabled).isInstanceOfSatisfying(StorageException.class, exception -> {
                assertThat(exception.reason()).isEqualTo(StorageException.Reason.ACCESS_DENIED);
                assertThat(exception.operation()).isEqualTo(StorageException.Operation.MULTIPART_CHECK_VERSIONING);
            });
        } finally {
            server.stop(0);
        }

        assertThat(requests).hasSize(5).allSatisfy(request ->
            assertThat(request).isIn("GET /quarantine-dev?versioning", "GET /quarantine-dev?versioning="));
        assertThat(responses).isEmpty();
    }

    private static String versioningXml(String status) {
        return "<VersioningConfiguration xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">" + status + "</VersioningConfiguration>";
    }

    private record VersioningReply(int status, String body) {
    }

    private static StorageProperties properties(String endpoint) {
        return new StorageProperties(true, endpoint, "us-east-1", "quarantine-dev", "test-key", "test-secret", endpoint, true,
            Duration.ofMinutes(10), Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(6));
    }
}
