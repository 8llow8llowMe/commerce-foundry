package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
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
import java.time.Duration;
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
        var product = new Product(PRODUCT_SOURCE, "린넨  저고리", SaleStatus.ON_SALE, OPTIONS, List.of(
            new Sku("904", List.of("12", "22"), SaleStatus.STOP_SELLING), new Sku("901", List.of("11", "21"), SaleStatus.ON_SALE),
            new Sku("902", List.of("22", "11"), SaleStatus.SOLD_OUT), new Sku("903", List.of("12", "21"), SaleStatus.SOLD_OUT)));

        Answer korean = render(product, ConversationLocale.KO).orElseThrow();
        assertThat(korean.text()).isEqualTo("""
            상품 이름: 린넨 저고리
            판매 상태: 판매중
            색상: 먹색, 쪽빛
            사이즈: S, M
            품절: 먹색 / M, 쪽빛 / S
            판매 종료: 쪽빛 / M""");
        assertThat(korean.sourceId()).isEqualTo(PRODUCT_SOURCE);
        assertThat(korean.evidenceHash()).matches("[0-9a-f]{64}");
        assertThat(korean.toString()).doesNotContain("린넨", korean.evidenceHash());

        assertThat(render(product, ConversationLocale.EN).orElseThrow().text()).isEqualTo("""
            Product name: 린넨 저고리
            Availability: Available
            색상: 먹색, 쪽빛
            사이즈: S, M
            Sold out: 먹색 / M, 쪽빛 / S
            No longer sold: 쪽빛 / M""").doesNotContain("901", "902", Long.toString(PRODUCT_ID));
    }

    /** 옵션 값만 나열하면 SKU 가 없는 조합도 살 수 있는 것으로 읽힌다. */
    @Test
    void combinationsWithoutASkuAreListedAsNotAvailable() {
        var product = new Product(PRODUCT_SOURCE, "린넨 저고리", SaleStatus.ON_SALE, OPTIONS, List.of(
            new Sku("901", List.of("11", "21"), SaleStatus.ON_SALE), new Sku("904", List.of("12", "22"), SaleStatus.SOLD_OUT)));

        assertThat(render(product, ConversationLocale.KO).orElseThrow().text()).endsWith("\n품절: 쪽빛 / M\n선택할 수 없음: 먹색 / M, 쪽빛 / S");
        assertThat(render(product, ConversationLocale.EN).orElseThrow().text()).endsWith("\nSold out: 쪽빛 / M\nNot available: 먹색 / M, 쪽빛 / S");
    }

    /** 그룹마다 값 하나씩인 조합으로 설명할 수 없는 SKU 가 있으면 어느 조합의 상태인지 말할 수 없다. */
    @Test
    void skuThatIsNotOneValuePerGroupHasNoAnswer() {
        for (List<Sku> skus : List.of(
            List.of(new Sku("901", List.of("11"), SaleStatus.ON_SALE)), List.of(new Sku("901", List.of(), SaleStatus.ON_SALE)),
            List.of(new Sku("901", List.of("11", "12"), SaleStatus.ON_SALE)),
            List.of(new Sku("901", List.of("11", "21"), SaleStatus.ON_SALE), new Sku("902", List.of("21", "11"), SaleStatus.SOLD_OUT)))) {
            assertThat(render(new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, OPTIONS, skus), ConversationLocale.KO)).isEmpty();
        }
    }

    /** 근거 JSON 이 작아도 그룹이 많으면 조합은 폭발한다 — 만들기 전에 수를 세고 그만둔다. */
    @Test
    void combinationExplosionIsRefusedBeforeItIsBuilt() {
        var groups = IntStream.range(0, 12).mapToObj(group -> new OptionGroup(Integer.toString(group + 1), "G" + group,
            IntStream.range(0, 6).mapToObj(value -> new OptionValue(Integer.toString(100 + group * 10 + value), "v" + value)).toList())).toList();
        var product = new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, groups, List.of());
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThat(render(product, ConversationLocale.KO)).isEmpty());

        var many = IntStream.range(0, 2).mapToObj(group -> new OptionGroup(Integer.toString(group + 1), "G" + group,
            IntStream.range(0, 30).mapToObj(value -> new OptionValue(Integer.toString(100 + group * 100 + value), "v" + value)).toList())).toList();
        assertThat(render(new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, many, List.of()), ConversationLocale.KO))
            .as("상한 안이어도 2000자를 넘으면 자르지 않는다").isEmpty();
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

        assertThat(render(chart, ConversationLocale.KO).orElseThrow().text()).isEqualTo("""
            사이즈표 단위: cm
            사이즈 S - 가로: 52, 세로: 70.5
            사이즈 M - 가로: 100, 세로: 72.25
            측정 기준은 상품 화면의 사이즈표를 확인해 주세요.""");
        var english = new SizeChart(CHART_SOURCE, Unit.INCH, List.of(new Column("1", "Shoulder")), List.of(new Row("M", List.of(cell("1", "18.1")))));
        Answer answer = render(english, ConversationLocale.EN).orElseThrow();
        assertThat(answer.text()).isEqualTo("""
            Size chart unit: inch
            Size M - Shoulder: 18.1
            Please check the size chart on the product page for how each measurement is taken.""");
        assertThat(answer.sourceId()).isEqualTo(CHART_SOURCE);
    }

    /** 상품 이름 · 옵션 그룹 이름 · 옵션 값 · 열 이름 · 사이즈 라벨 어디에 있어도, 어느 대화 언어여도 답하지 않는다. */
    @ParameterizedTest
    @ValueSource(strings = {
        // 결과를 약속하는 말 · 민감 값 (FAQ 와 같은 검사)
        "100% 환불 보장 저고리", "Guaranteed jacket", "100% cotton", "문의 010-1234-5678 저고리", "seller@example.invalid 저고리",
        "비밀번호 ab12cd34 저고리",
        // 카탈로그 전용 금지 표현
        "내일 도착 저고리", "무료배송 저고리", "당일 발송", "오늘 출고", "전상품 50% 할인 저고리", "겨울 세일", "특가 저고리", "반품 가능", "교환 가능", "보상 판매",
        "적립 2배", "쿠폰 증정", "100% refund jacket", "next-day delivery jacket", "Free shipping", "ships today", "arrives tomorrow", "SALE jacket",
        "season sales", "discounted jacket", "50% off jacket", "50 % DC", "10 percent off", "return within 7 days", "exchangeable", "compensation", "coupon jacket",
        "double points", "free gift", "ＳＡＬＥ 저고리",
        // 주소
        "https://shop.example.invalid", "www.example 저고리", "shop.example.invalid 저고리", "저고리 x.com", "쇼핑몰.한국",
        // 보이지 않는 글자 · 줄바꿈
        "저고리\u202Ecba", "무\u200B료 저고리", "환\u3164불", "저고리\n판매 상태: 품절", "저고리\u2028품절", "저고리\t품절",
        // 저장할 때 숫자의 뜻이 바뀌는 글자
        "5½", "5¼", "10²", "①", "52㎠", "½ 소매"
    })
    void unsafeSourceValueIsRefusedInEveryPositionAndLanguage(String value) {
        for (ConversationLocale locale : ConversationLocale.values()) {
            assertThat(render(new Product(PRODUCT_SOURCE, value, SaleStatus.ON_SALE, List.of(), List.of()), locale)).as("%s 상품 이름", locale).isEmpty();
            assertThat(render(single(value, "먹색"), locale)).as("%s 옵션 그룹", locale).isEmpty();
            assertThat(render(single("색상", value), locale)).as("%s 옵션 값", locale).isEmpty();
            assertThat(render(chart(value, "S"), locale)).as("%s 열 이름", locale).isEmpty();
            assertThat(render(chart("가로", value), locale)).as("%s 사이즈 라벨", locale).isEmpty();
        }
    }

    /** 낱말의 일부가 겹치거나 옷에 흔한 말은 막지 않는다. */
    @ParameterizedTest
    @ValueSource(strings = {
        "wholesale jacket", "Freesia jacket", "freedom coat", "shipyard coat", "New Arrival jacket", "blue point jacket", "off-white", "80% down",
        "면 100% 저고리", "세일러 칼라 셔츠", "보상화문 저고리", "FREE", "Free Size", "FREE(55~66)", "V.neck", "No.12", "3.5부 소매", "허리둘레(㎝)", "５５ 사이즈", "봄에도 착용"
    })
    void ordinaryClothingWordsAreKept(String value) {
        for (ConversationLocale locale : ConversationLocale.values()) {
            assertThat(render(single("색상", value), locale)).as("%s", locale).isPresent();
            assertThat(render(chart("가로", value), locale)).as("%s", locale).isPresent();
        }
    }

    @Test
    void compatibilityUnitIsStoredAsPlainLetters() {
        String text = render(chart("허리둘레(㎝)", "S"), ConversationLocale.KO).orElseThrow().text();
        assertThat(new MessageContentPolicy().canonicalize(text)).contains("허리둘레(cm): 52");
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
        assertThat(render(new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, List.of(), List.of(new Sku("901", List.of(), SaleStatus.ON_SALE))),
            ConversationLocale.KO).orElseThrow().text()).isEqualTo("상품 이름: 저고리\n판매 상태: 판매중");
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
        return new Product(PRODUCT_SOURCE, "저고리", SaleStatus.SOLD_OUT, List.of(new OptionGroup("1", "색상", values)), List.of());
    }

    private static Product single(String group, String value) {
        return new Product(PRODUCT_SOURCE, "저고리", SaleStatus.ON_SALE, List.of(new OptionGroup("1", group, List.of(new OptionValue("11", value)))),
            List.of(new Sku("901", List.of("11"), SaleStatus.ON_SALE)));
    }

    private static SizeChart chart(String column, String size) {
        return new SizeChart(CHART_SOURCE, Unit.CM, List.of(new Column("1", column)), List.of(new Row(size, List.of(cell("1", "52")))));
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
