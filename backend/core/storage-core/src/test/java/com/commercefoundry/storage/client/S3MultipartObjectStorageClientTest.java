package com.commercefoundry.storage.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.storage.properties.StorageProperties;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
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

    private static StorageProperties properties(String endpoint) {
        return new StorageProperties(true, endpoint, "us-east-1", "quarantine-dev", "test-key", "test-secret", endpoint, true,
            Duration.ofMinutes(10), Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(6));
    }
}
