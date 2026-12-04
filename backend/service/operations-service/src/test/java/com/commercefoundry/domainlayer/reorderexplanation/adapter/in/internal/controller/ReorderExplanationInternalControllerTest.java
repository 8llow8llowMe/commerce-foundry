package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationRegistrationUseCase;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ReorderExplanationInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class})
class ReorderExplanationInternalControllerTest {

    private static final String PATH = "/internal/v1/reorder-explanations";
    private static final String CALCULATED_AT = "2026-11-29T00:00:00.123456Z";
    private static final String BODY = """
        {"skuId":9007199254740993,"calculatedAt":"2026-11-29T00:00:00.123456Z","requestedByMemberId":7}
        """;
    private static final String JOB_ID = "9007199254740995";

    @Autowired private MockMvcTester mvc;
    @MockitoBean private ReorderExplanationRegistrationUseCase useCase;

    @Test
    void productCallerRegistersWithStringJobIdAndNoStore() {
        var command = new ReorderExplanationRegistrationCommand(9_007_199_254_740_993L, Instant.parse(CALCULATED_AT), 7);
        given(useCase.register(command)).willReturn(new ReorderExplanationRegistrationResponse(JOB_ID));

        var result = request("product-service", BODY);

        assertThat(result).hasStatus(202).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo(JOB_ID);
    }

    @Test
    void otherServiceAndAnonymousCallerAreDenied() {
        assertThat(request("order-service", BODY)).hasStatus(403);
        assertThat(mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY).exchange()).hasStatus(401);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{", "{\"skuId\":\"1\",\"calculatedAt\":\"2026-11-29T00:00:00Z\",\"requestedByMemberId\":7}",
        "{\"skuId\":1,\"calculatedAt\":\"2026-11-29T00:00:00.123456001Z\",\"requestedByMemberId\":7}"})
    void malformedOrNonCanonicalInputsHaveNoRegistrationSideEffect(String body) {
        var result = request("product-service", body);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("REORDER_EXPLANATION_100");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"SNAPSHOT_NOT_FOUND,404", "SNAPSHOT_STALE,409", "INPUT_CONFLICT,409", "UNAVAILABLE,503"})
    void failureDoesNotDiscloseAJob(ReorderExplanationErrorCode error, int status) {
        given(useCase.register(any())).willThrow(new ReorderExplanationException(error));

        var result = request("product-service", BODY);

        assertThat(result).hasStatus(status).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(error.getCode());
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private MvcTestResult request(String caller, String body) {
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(caller, "operations-service"))
            .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
