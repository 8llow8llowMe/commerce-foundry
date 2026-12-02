package com.commercefoundry.messaging.config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.security.scram.ScramLoginModule;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

/** Vault에서 전달된 공유 Kafka 접속 설정을 Boot의 세 클라이언트에 적용한다. */
final class KafkaClientSecurity implements BeanPostProcessor {

    private static final String PROTOCOL_KEY = "KAFKA_SECURITY_PROTOCOL";
    private static final String MECHANISM_KEY = "KAFKA_SASL_MECHANISM";
    private static final String USERNAME_KEY = "KAFKA_SASL_USERNAME";
    private static final String PASSWORD_KEY = "KAFKA_SASL_PASSWORD";
    private static final String CA_KEY = "KAFKA_SSL_CA_BASE64";
    private static final String SASL_SSL = "SASL_SSL";
    private static final String SCRAM_SHA_512 = "SCRAM-SHA-512";
    private static final Pattern PEM_CERTIFICATE = Pattern.compile("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\s]+-----END CERTIFICATE-----");

    private Map<String, String> settings = Map.of();

    void configure(ConfigurableEnvironment environment, boolean authenticationRequired, List<String> violations) {
        String protocol = value(environment, PROTOCOL_KEY, violations);
        String mechanism = value(environment, MECHANISM_KEY, violations);
        String username = credential(environment, USERNAME_KEY);
        String password = credential(environment, PASSWORD_KEY);
        String ca = value(environment, CA_KEY, violations);
        if (protocol == null) {
            protocol = value(environment, "spring.kafka.security.protocol", violations);
        }
        if (!SASL_SSL.equalsIgnoreCase(protocol)) {
            if (authenticationRequired || protocol != null && !"PLAINTEXT".equalsIgnoreCase(protocol)
                || mechanism != null || username != null || password != null || ca != null) {
                violations.add(PROTOCOL_KEY + " 은 인증 접속에서 SASL_SSL 이어야 합니다(PLAINTEXT 는 인증 설정을 모두 비운 개발 환경에서만 허용)");
            }
            return;
        }

        int previousViolations = violations.size();
        if (!SCRAM_SHA_512.equals(mechanism)) {
            violations.add(MECHANISM_KEY + " 은 SCRAM-SHA-512 이어야 합니다");
        }
        if (!validCredential(username)) {
            violations.add(USERNAME_KEY + " 은 제어 문자 없는 계정 값이어야 합니다");
        }
        if (!validCredential(password)) {
            violations.add(PASSWORD_KEY + " 는 제어 문자 없는 비밀번호여야 합니다");
        }
        String pem = ca == null ? null : decodeCa(ca);
        if (pem == null) {
            violations.add(CA_KEY + " 는 X.509 CA PEM 묶음을 한 줄로 Base64 인코딩한 값이어야 합니다");
        }
        if (previousViolations == violations.size()) {
            settings = Map.of(
                CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, SASL_SSL,
                SaslConfigs.SASL_MECHANISM, SCRAM_SHA_512,
                SaslConfigs.SASL_JAAS_CONFIG, ScramLoginModule.class.getName() + " required username=" + quote(username) + " password=" + quote(password) + ";",
                SslConfigs.SSL_TRUSTSTORE_TYPE_CONFIG, "PEM",
                SslConfigs.SSL_TRUSTSTORE_CERTIFICATES_CONFIG, pem,
                SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG, "https"
            );
        }
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!settings.isEmpty() && bean instanceof KafkaProperties kafka) {
            apply(kafka.getSecurity(), kafka.getSsl(), kafka.getProperties());
            apply(kafka.getAdmin().getSecurity(), kafka.getAdmin().getSsl(), kafka.getAdmin().getProperties());
            apply(kafka.getProducer().getSecurity(), kafka.getProducer().getSsl(), kafka.getProducer().getProperties());
            apply(kafka.getConsumer().getSecurity(), kafka.getConsumer().getSsl(), kafka.getConsumer().getProperties());
        }
        return bean;
    }

    private void apply(KafkaProperties.Security security, KafkaProperties.Ssl ssl, Map<String, String> properties) {
        // Boot가 연결 정보의 protocol을 나중에 적용하고, 클라이언트별 설정을 공통 설정보다 우선한다.
        security.setProtocol(SASL_SSL);
        ssl.setBundle(null);
        ssl.setTrustStoreLocation(null);
        ssl.setTrustStorePassword(null);
        properties.remove(SslConfigs.SSL_ENGINE_FACTORY_CLASS_CONFIG);
        properties.remove(SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG);
        properties.remove(SslConfigs.SSL_TRUSTSTORE_PASSWORD_CONFIG);
        properties.putAll(settings);
    }

    private static String value(Environment environment, String key, List<String> violations) {
        try {
            return blankToNull(environment.getProperty(key));
        } catch (IllegalArgumentException unresolved) {
            violations.add(key + " 의 값을 읽을 수 없습니다");
            return null;
        }
    }

    private static String credential(ConfigurableEnvironment environment, String key) {
        // Vault가 전달한 자격 증명은 플레이스홀더를 포함해 원문 그대로 SCRAM에 넘긴다.
        for (PropertySource<?> source : environment.getPropertySources()) {
            Object value = source.getProperty(key);
            if (value != null) {
                return blankToNull(value.toString());
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static boolean validCredential(String value) {
        return value != null && value.chars().noneMatch(Character::isISOControl);
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String decodeCa(String encoded) {
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            String pem = new String(decoded, StandardCharsets.US_ASCII);
            if (!PEM_CERTIFICATE.matcher(pem).replaceAll("").isBlank()) {
                return null;
            }
            Collection<? extends Certificate> certificates = CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(decoded));
            return !certificates.isEmpty() && certificates.stream().allMatch(cert -> ((X509Certificate) cert).getBasicConstraints() >= 0)
                ? pem : null;
        } catch (IllegalArgumentException | CertificateException invalid) {
            // 디코더와 인증서 파서의 오류에는 입력이 포함될 수 있으므로 원인은 전달하지 않는다.
            return null;
        }
    }
}
