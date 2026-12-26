package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;

/** 운영자가 문서에서 복사하는 DDL · 백필 SQL 이 {@code SocialOnlyAccountPersistenceTest} 가 실제로 돌려 본 SQL 과 같은지 본다 (#1894). */
class PasswordEnabledBackfillDocumentTest {

    private static final Path API_DESIGN_GUIDE = Path.of("../../docs/api-design-guide.md");

    @ParameterizedTest
    @ValueSource(strings = {"ddl/1894-password-enabled-ddl.sql", "ddl/1894-password-enabled-backfill.sql"})
    @DisplayName("api-design-guide 의 #1894 DDL · 백필 SQL 은 시험한 SQL 그대로다")
    void documentMatchesTestedSql(String resource) throws IOException {
        String tested = new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8).strip();

        assertThat(Files.readString(API_DESIGN_GUIDE, StandardCharsets.UTF_8).replace("\r\n", "\n")).contains(tested.replace("\r\n", "\n"));
    }
}
