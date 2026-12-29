package com.commercefoundry.apigateway.visitcountry;

import com.commercefoundry.apigateway.ApiGatewayApplication;
import com.commercefoundry.apigateway.GatewayIntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

/** Operations PostgreSQL 시험이 별도 JVM에서 실행하는 루프백 게이트웨이. */
public final class VisitCountryGatewayTestServer {

    private VisitCountryGatewayTestServer() {
    }

    public static void main(String[] args) throws Exception {
        int operationsPort = Integer.parseInt(args[0]);
        Path ready = Path.of(args[1]);
        Path database = ready.resolveSibling("country.mmdb");
        SyntheticMmdb.dualStack(Instant.now())
            .country("198.51.100.0/24", "KR")
            .country("203.0.113.0/24", "US")
            .writeTo(database);

        try (var context = new SpringApplicationBuilder(ApiGatewayApplication.class, VisitCountryTestConfig.class).run(
            "--server.address=127.0.0.1",
            "--server.port=0",
            "--eureka.client.enabled=false",
            "--gateway.dev-routes.enabled=false",
            "--springdoc.api-docs.enabled=false",
            "--springdoc.swagger-ui.enabled=false",
            "--gateway.cors.allowed-origins=" + GatewayIntegrationTest.ALLOWED_ORIGIN,
            "--spring.data.redis.host=127.0.0.1",
            "--spring.data.redis.port=6379",
            "--spring.data.redis.password=gateway-test-only",
            "--" + GatewayIntegrationTest.CLIENT_IP_ENABLED,
            "--" + GatewayIntegrationTest.CLIENT_IP_HASH_KEY,
            "--gateway.client-ip.trusted-proxies=127.0.0.1",
            "--gateway.visit-country.enabled=true",
            "--gateway.visit-country.database-path=" + database,
            "--spring.cloud.discovery.client.simple.instances.operations-service[0].uri=http://127.0.0.1:" + operationsPort
        )) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            Files.writeString(ready, port + "\n");
            // 부모 시험이 표준 입력을 닫으면 실제 서버도 함께 닫는다.
            System.in.read();
        }
    }
}
