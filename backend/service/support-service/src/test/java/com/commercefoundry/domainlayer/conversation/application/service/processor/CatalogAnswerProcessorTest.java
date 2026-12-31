package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiContent;
import com.commercefoundry.ai.client.AiContent.ToolResult;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Cell;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Column;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionGroup;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionValue;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Row;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Sku;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogAnswerProcessor.Answer;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 근거 JSON 은 실제 {@link PublicCatalogFactToolProcessor} 로 만들어 두 쪽의 형식이 어긋나지 않게 한다. */
class CatalogAnswerProcessorTest {

    private static final long PRODUCT_ID = 9007199254740993L;
    private static final String PRODUCT_SOURCE = "public-product:" + PRODUCT_ID;
    private static final String CHART_SOURCE = "public-size-chart:" + PRODUCT_ID;
    private static final List<OptionGroup> OPTIONS = List.of(
        new OptionGroup("1", "색상", List.of(new OptionValue("11", "먹색"), new OptionValue("12", "쪽빛"))),
        new OptionGroup("2", "사이즈", List.of(new OptionValue("21", "S"), new OptionValue("22", "M"))));

    private final CatalogAnswerProcessor processor = new CatalogAnswerProcessor(new MessageContentPolicy());

    @Test
    void rendersProductFactsInBothLanguagesWithoutIdentifiersOrPrice() {
        var product = new Product(PRODUCT_SOURCE, "린넨  저고리\n판매 상태: 품절", SaleStatus.ON_SALE, OPTIONS, List.of(
            new Sku("901", List.of("11", "21"), SaleStatus.ON_SALE), new Sku("902", List.of("11", "22"), SaleStatus.SOLD_OUT),
            new Sku("903", List.of("12", "21"), SaleStatus.SOLD_OUT), new Sku("904", List.of("12", "22"), SaleStatus.STOP_SELLING)));

        Answer korean = render(product, ConversationLocale.KO).orElseThrow();
        assertThat(korean.text()).isEqualTo("""
            상품 이름: 린넨 저고리 판매 상태: 품절
            판매 상태: 판매중
            색상: 먹색, 쪽빛
            사이즈: S, M
            품절: 먹색 / M, 쪽빛 / S
            판매 종료: 쪽빛 / M""");
        assertThat(korean.sourceId()).isEqualTo(PRODUCT_SOURCE);
        assertThat(korean.evidenceHash()).matches("[0-9a-f]{64}");
        assertThat(korean.toString()).doesNotContain("린넨", korean.evidenceHash());

        assertThat(render(product, ConversationLocale.EN).orElseThrow().text()).isEqualTo("""
            Product name: 린넨 저고리 판매 상태: 품절
            Availability: Available
            색상: 먹색, 쪽빛
            사이즈: S, M
            Sold out: 먹색 / M, 쪽빛 / S
            No longer sold: 쪽빛 / M""").doesNotContain("901", "902", Long.toString(PRODUCT_ID));
    }

    @ParameterizedTest
    @EnumSource(value = SaleStatus.class, names = {"SOLD_OUT", "STOP_SELLING"})
    void unavailableProductDoesNotRepeatEveryCombination(SaleStatus status) {
        var product = new Product(PRODUCT_SOURCE, "누빔 조끼", status, OPTIONS, List.of(new Sku("901", List.of("11", "21"), status)));
        String text = render(product, ConversationLocale.KO).orElseThrow().text();
        assertThat(text).isEqualTo("상품 이름: 누빔 조끼\n판매 상태: " + (status == SaleStatus.SOLD_OUT ? "품절" : "판매 종료") + "\n색상: 먹색, 쪽빛\n사이즈: S, M");
    }

    /** '가로'는 주소 마스킹의 '로 + 숫자' 규칙과 겹친다 — "이름표: 값" 틀이면 값이 가려지지 않는다. */
    @Test
    void rendersSizeChartInColumnOrderIncludingTheWidthLabel() {
        var chart = new SizeChart(CHART_SOURCE, Unit.CM, List.of(new Column("1", "가로"), new Column("2", "세로")), List.of(
            new Row("S", List.of(cell("2", "70.50"), cell("1", "52"))), new Row("M", List.of(cell("1", "100"), cell("2", "72.25")))));

        assertThat(render(chart, ConversationLocale.KO).orElseThrow().text()).isEqualTo("사이즈표 단위: cm\n사이즈 S - 가로: 52, 세로: 70.5\n사이즈 M - 가로: 100, 세로: 72.25");
        var english = new SizeChart(CHART_SOURCE, Unit.INCH, List.of(new Column("1", "Shoulder")), List.of(new Row("M", List.of(cell("1", "18.1")))));
        Answer answer = render(english, ConversationLocale.EN).orElseThrow();
        assertThat(answer.text()).isEqualTo("Size chart unit: inch\nSize M - Shoulder: 18.1");
        assertThat(answer.sourceId()).isEqualTo(CHART_SOURCE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "100% 환불 보장 저고리", "무조건 교환해 드리는 저고리", "Guaranteed delivery jacket", "문의 010-1234-5678 저고리", "seller@example.invalid 저고리",
        "비밀번호 ab12cd34 저고리", "무\u200B조건 환불 저고리"
    })
    void promiseOrSensitiveValueInAPublicNameIsRefusedInsteadOfMasked(String name) {
        assertThat(render(new Product(PRODUCT_SOURCE, name, SaleStatus.ON_SALE, List.of(), List.of()), ConversationLocale.KO)).isEmpty();
    }

    @Test
    void answerOverTheStorageLimitIsRefusedInsteadOfTruncated() {
        assertThat(render(longNames(38), ConversationLocale.KO)).hasValueSatisfying(answer -> assertThat(answer.text().length()).isLessThanOrEqualTo(2000));
        assertThat(render(longNames(45), ConversationLocale.KO)).isEmpty();
    }

    @Test
    void unavailableCombinationWithoutOptionsAndFailedReadHaveNoAnswer() {
        assertThat(render(new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, List.of(), List.of(new Sku("901", List.of(), SaleStatus.SOLD_OUT))),
            ConversationLocale.KO)).isEmpty();
        assertThat(processor.render(AiContent.toolError("synthetic-call", "{\"code\":\"PUBLIC_PRODUCT_NOT_FOUND\"}"), ConversationLocale.KO)).isEmpty();
    }

    /** 도구 결과의 최상위 키는 JVM 마다 순서가 다른 Map 이다. 정렬해 쓰므로 같은 사실의 해시는 인스턴스가 달라도 같다. */
    @Test
    void evidenceHashCoversKeySortedFactsAndChangesWithThem() throws Exception {
        var product = new Product(PRODUCT_SOURCE, "Linen", SaleStatus.ON_SALE, List.of(), List.of());
        String content = "{\"name\":\"Linen\",\"optionGroups\":[],\"skus\":[],\"sourceId\":\"" + PRODUCT_SOURCE + "\",\"status\":\"ON_SALE\"}";
        assertThat(evidence(product).content()).isEqualTo(content);
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));

        assertThat(render(product, ConversationLocale.KO).orElseThrow().evidenceHash()).isEqualTo(expected);
        assertThat(render(product, ConversationLocale.EN).orElseThrow().evidenceHash()).isEqualTo(expected);
        var changed = new Product(PRODUCT_SOURCE, "Linen", SaleStatus.SOLD_OUT, List.of(), List.of());
        assertThat(render(changed, ConversationLocale.KO).orElseThrow().evidenceHash()).isNotEqualTo(expected);
    }

    private static Product longNames(int count) {
        var values = IntStream.range(0, count).mapToObj(i -> new OptionValue(Integer.toString(i + 1), "가".repeat(48))).toList();
        return new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, List.of(new OptionGroup("1", "색상", values)), List.of());
    }

    private static Cell cell(String column, String value) {
        return new Cell(column, new BigDecimal(value));
    }

    private Optional<Answer> render(PublicCatalogEvidence facts, ConversationLocale locale) {
        return processor.render(evidence(facts), locale);
    }

    private static ToolResult evidence(PublicCatalogEvidence facts) {
        var catalog = mock(PublicCatalogEvidencePort.class);
        when(catalog.read(any())).thenReturn(facts);
        String tool = facts instanceof SizeChart ? "read_public_size_chart" : "read_public_product";
        var result = new PublicCatalogFactToolProcessor(catalog).register(PRODUCT_ID, Language.KO)
            .execute(new AiToolCall("synthetic-call", tool, "{\"productId\":\"" + PRODUCT_ID + "\"}"));
        assertThat(result.error()).isFalse();
        return result;
    }
}
