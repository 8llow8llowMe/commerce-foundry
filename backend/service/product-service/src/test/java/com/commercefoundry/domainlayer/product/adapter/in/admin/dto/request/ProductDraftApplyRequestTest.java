package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

class ProductDraftApplyRequestTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {} | PRODUCT_DRAFT_128
        {"generationNo":null} | PRODUCT_DRAFT_128
        {"generationNo":0} | PRODUCT_DRAFT_129
        {"generationNo":4} | PRODUCT_DRAFT_129
        """)
    void generationNoIsRequiredAndBounded(String json, String code) {
        var request = mapper.readValue(json, ProductDraftApplyRequest.class);

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validateProperty(request, "generationNo"))
                .extracting(ConstraintViolation::getMessage)
                .singleElement()
                .asString()
                .startsWith(code + ":");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.9", "\"2\""})
    void rejectsNonIntegerGeneration(String value) {
        assertThatThrownBy(() -> mapper.readValue("{\"generationNo\":" + value + "}", ProductDraftApplyRequest.class))
            .isInstanceOf(MismatchedInputException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void acceptsReviewedGeneration(int generationNo) {
        var request = mapper.readValue("{\"generationNo\":" + generationNo + "}", ProductDraftApplyRequest.class);

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validateProperty(request, "generationNo")).isEmpty();
        }
        assertThat(request.generationNo()).isEqualTo(generationNo);
    }
}
