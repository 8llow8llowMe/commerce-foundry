package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiContent;
import com.commercefoundry.ai.client.AiTool;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Resource;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Cell;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Column;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Missing;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionGroup;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionValue;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Row;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Sku;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import com.commercefoundry.domainlayer.conversation.application.service.processor.PublicCatalogFactToolProcessor.EvidenceComparison;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class PublicCatalogFactToolProcessorTest {

    private static final long PRODUCT_ID = 9007199254740993L;
    private static final String PRODUCT_TOOL = "read_public_product";
    private static final String SIZE_CHART_TOOL = "read_public_size_chart";
    private static final String ARGUMENTS = "{\"productId\":\"9007199254740993\"}";
    private static final String PRODUCT_SOURCE = "public-product:" + PRODUCT_ID;
    private static final String CHART_SOURCE = "public-size-chart:" + PRODUCT_ID;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PublicCatalogEvidencePort catalog = mock(PublicCatalogEvidencePort.class);
    private final PublicCatalogFactToolProcessor processor = new PublicCatalogFactToolProcessor(catalog);
    private final PublicCatalogFactToolProcessor.RegisteredTools registration = processor.register(PRODUCT_ID, Language.EN);

    @Test
    void exposesOnlyReadDefinitionsWithServerBoundId() {
        assertThat(registration.definitions()).extracting(AiTool::name).containsExactly(PRODUCT_TOOL, SIZE_CHART_TOOL);
        assertThat(registration.definitions()).allSatisfy(tool -> {
            var schema = JSON.readTree(tool.inputSchemaJson());
            assertThat(schema.path("additionalProperties").booleanValue()).isFalse();
            assertThat(schema.path("properties").propertyNames()).containsExactly("productId");
            assertThat(schema.path("properties").path("productId").path("enum").get(0).stringValue())
                .isEqualTo(Long.toString(PRODUCT_ID));
            assertThat(schema.path("required").get(0).stringValue()).isEqualTo("productId");
        });
        assertThatThrownBy(() -> registration.definitions().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> processor.register(0, Language.KO)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(catalog);
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    void registeredIdDoesNotDependOnProcessFormatLocale() {
        var original = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));
            var tools = processor.register(PRODUCT_ID, Language.EN);
            var schema = JSON.readTree(tools.definitions().getFirst().inputSchemaJson());
            assertThat(schema.path("properties").path("productId").path("enum").get(0).stringValue())
                .isEqualTo(Long.toString(PRODUCT_ID));
            when(catalog.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT))).thenReturn(product(PRODUCT_SOURCE, "synthetic"));
            assertThat(tools.execute(call(PRODUCT_TOOL, ARGUMENTS)).error()).isFalse();
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
    }

    @Test
    void dispatchesTheApprovedProductAndLanguageAndKeepsFixedSource() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        when(catalog.read(query)).thenReturn(new Product(PRODUCT_SOURCE, "국문 상품", SaleStatus.SOLD_OUT,
            List.of(new OptionGroup("1", "Color", List.of(new OptionValue("2", "파랑")))),
            List.of(new Sku("3", List.of("2"), SaleStatus.SOLD_OUT))));

        var result = registration.execute(call(PRODUCT_TOOL, ARGUMENTS));
        assertThat(result.error()).isFalse();
        assertThat(result.callId()).isEqualTo("synthetic-call");
        var facts = JSON.readTree(result.content());
        assertThat(facts.propertyNames()).containsExactlyInAnyOrder("sourceId", "name", "status", "optionGroups", "skus");
        assertThat(facts.path("sourceId").stringValue()).isEqualTo(PRODUCT_SOURCE);
        assertThat(facts.path("name").stringValue()).isEqualTo("국문 상품");
        assertThat(facts.path("status").stringValue()).isEqualTo("SOLD_OUT");
        assertThat(facts.path("optionGroups").get(0).path("values").get(0).path("name").stringValue()).isEqualTo("파랑");
        assertThat(facts.path("skus").get(0).path("optionValueIds").get(0).stringValue()).isEqualTo("2");
        verify(catalog).read(query);
    }

    @Test
    void dispatchesSizeChartThroughItsOwnFixedRoute() {
        var query = new Query(PRODUCT_ID, Language.KO, Resource.SIZE_CHART);
        when(catalog.read(query)).thenReturn(sizeChart(CHART_SOURCE));
        var result = processor.register(PRODUCT_ID, Language.KO).execute(call(SIZE_CHART_TOOL, ARGUMENTS));
        assertThat(result.error()).isFalse();
        var facts = JSON.readTree(result.content());
        assertThat(facts.propertyNames()).containsExactlyInAnyOrder("sourceId", "unit", "columns", "rows");
        assertThat(facts.path("sourceId").stringValue()).isEqualTo(CHART_SOURCE);
        assertThat(facts.path("unit").stringValue()).isEqualTo("CM");
        assertThat(facts.path("rows").get(0).path("cells").get(0).path("value").decimalValue()).isEqualByComparingTo("46.25");
        verify(catalog).read(query);
    }

    @ParameterizedTest
    @ValueSource(strings = {"read_order", "write_product", "READ_PUBLIC_PRODUCT", "delivery_lookup", "read_public_product_v2"})
    void rejectsUnregisteredNamesWithoutReading(String name) {
        assertError(registration.execute(call(name, ARGUMENTS)), "TOOL_NOT_REGISTERED");
        verifyNoInteractions(catalog);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}", "{\"productId\":null}", "{\"productId\":9007199254740993}", "{\"productId\":[]}",
        "{\"productId\":\"0\"}", "{\"productId\":\"-1\"}", "{\"productId\":\"09007199254740993\"}",
        "{\"productId\":\"9007199254740994\"}", "{\"productId\":\"9223372036854775808\"}",
        "{\"productId\":\"+9007199254740993\"}", "{\"productId\":\" 9007199254740993\"}"
    })
    void rejectsInvalidOrUnapprovedProductId(String arguments) {
        assertError(registration.execute(call(PRODUCT_TOOL, arguments)), "INVALID_TOOL_ARGUMENTS");
        verifyNoInteractions(catalog);
    }

    @ParameterizedTest
    @ValueSource(strings = {"memberId", "role", "permissions", "language", "resource", "url", "sourceId", "token", "admin"})
    void extraArgumentsCannotOverrideServerApproval(String field) {
        String arguments = ARGUMENTS.replace("}", ",\"" + field + "\":\"attacker-value\"}");
        assertError(registration.execute(call(PRODUCT_TOOL, arguments)), "INVALID_TOOL_ARGUMENTS");
        verifyNoInteractions(catalog);
    }

    @Test
    void inputLimitAndCommonStrictJsonGuardRejectNoiseBeforeReading() {
        assertError(registration.execute(call(PRODUCT_TOOL, " ".repeat(256) + ARGUMENTS)), "INVALID_TOOL_ARGUMENTS");
        assertThatThrownBy(() -> call(PRODUCT_TOOL, ARGUMENTS + "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> call(PRODUCT_TOOL, ARGUMENTS.replace("}", ",\"productId\":\"1\"}")))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(catalog);
    }

    @ParameterizedTest
    @CsvSource({
        "NOT_PUBLIC_OR_MISSING, PUBLIC_PRODUCT_NOT_FOUND, CHANGED_OR_MISSING",
        "NO_SIZE_CHART, NO_PUBLIC_SIZE_CHART, CHANGED_OR_MISSING",
        "TIMEOUT, PUBLIC_SOURCE_TIMEOUT, UNVERIFIABLE",
        "UNAVAILABLE, PUBLIC_SOURCE_UNAVAILABLE, UNVERIFIABLE"
    })
    void missingOrFailedPublicReadKeepsTheToolErrorAndClassifiesReadiness(Missing missing, String code, EvidenceComparison comparison) {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART);
        var call = call(SIZE_CHART_TOOL, ARGUMENTS);
        when(catalog.read(query)).thenReturn(sizeChart(CHART_SOURCE), missing);
        var expected = registration.execute(call);

        assertError(registration.execute(call), code);
        assertThat(registration.compareEvidence(call, expected)).isEqualTo(comparison);
    }

    @Test
    void invalidSourceAndChartAbsenceOnAProductQueryAreUnverifiable() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        var call = call(PRODUCT_TOOL, ARGUMENTS);
        when(catalog.read(query)).thenReturn(product(PRODUCT_SOURCE, "approved"),
            product("public-product:2", "other product"), Missing.NO_SIZE_CHART);
        var expected = registration.execute(call);

        assertThat(registration.compareEvidence(call, expected)).isEqualTo(EvidenceComparison.UNVERIFIABLE);
        assertThat(registration.compareEvidence(call, expected)).isEqualTo(EvidenceComparison.UNVERIFIABLE);
    }

    @Test
    void failureDoesNotEchoAnExceptionOrItsSourceFields() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        when(catalog.read(query)).thenThrow(new IllegalStateException("private-upstream-error"));
        assertError(registration.execute(call(PRODUCT_TOOL, ARGUMENTS)), "PUBLIC_SOURCE_UNAVAILABLE");
        verify(catalog).read(query);
    }

    @Test
    void mismatchedSourcesTypesAndMissingFactsCannotBecomeEvidence() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        when(catalog.read(query)).thenReturn(
            null,
            product("public-product:2", "different product"),
            product("https://example.invalid", "untrusted source"),
            sizeChart(PRODUCT_SOURCE),
            product(PRODUCT_SOURCE, " "),
            new Product(PRODUCT_SOURCE, "name", null, List.of(), List.of()),
            Missing.NO_SIZE_CHART
        );
        for (int i = 0; i < 7; i++) {
            assertError(registration.execute(call(PRODUCT_TOOL, ARGUMENTS)), "INVALID_PUBLIC_EVIDENCE");
        }

        when(catalog.read(new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART)))
            .thenReturn(new SizeChart(CHART_SOURCE, Unit.CM, List.of(new Column("1", "어깨")), List.of(new Row("M", List.of()))));
        assertError(registration.execute(call(SIZE_CHART_TOOL, ARGUMENTS)), "INVALID_PUBLIC_EVIDENCE");
    }

    @Test
    void resultLimitMeasuresUtf8BytesAndDoesNotTruncateEvidence() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        when(catalog.read(query)).thenReturn(product(PRODUCT_SOURCE, "가".repeat(2600)), product(PRODUCT_SOURCE, "가".repeat(2800)));
        var accepted = registration.execute(call(PRODUCT_TOOL, ARGUMENTS));
        assertThat(accepted.error()).isFalse();
        assertThat(accepted.content().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(8192);
        assertError(registration.execute(call(PRODUCT_TOOL, ARGUMENTS)), "PUBLIC_RESULT_TOO_LARGE");
    }

    private static AiToolCall call(String name, String arguments) {
        return new AiToolCall("synthetic-call", name, arguments);
    }

    private static Product product(String source, String name) {
        return new Product(source, name, SaleStatus.ON_SALE, List.of(), List.of());
    }

    private static SizeChart sizeChart(String source) {
        return new SizeChart(source, Unit.CM, List.of(new Column("1", "어깨")),
            List.of(new Row("M", List.of(new Cell("1", new BigDecimal("46.25"))))));
    }

    private static void assertError(AiContent.ToolResult result, String code) {
        assertThat(result.error()).isTrue();
        assertThat(result.callId()).isEqualTo("synthetic-call");
        assertThat(result.content()).isEqualTo("{\"code\":\"" + code + "\"}");
    }
}
