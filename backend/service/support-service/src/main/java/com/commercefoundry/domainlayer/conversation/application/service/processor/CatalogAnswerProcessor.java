package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.client.AiContent.ToolResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Cell;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Column;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionGroup;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.OptionValue;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 확인한 공개 상품 · 사이즈표 근거를 "이름표: 값" 고정 틀로 옮긴다(#222). 모델 문장을 쓰지 않고 근거에 없는 가격 · 배송 · 할인 · 환불을 말하지 않는다.
 * 상품 이름 같은 값도 운영자가 쓴 글이므로 {@link AnswerSentenceGate} 와 같은 금지 검사를 거친다. 걸리거나 2000자를 넘으면 자르지 않고 답을 만들지 않는다.
 */
@Component
@RequiredArgsConstructor
public class CatalogAnswerProcessor {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MessageContentPolicy contentPolicy;

    /** @return 저장할 본문과 근거 표시. 틀로 옮길 수 없거나 금지 표현이 있으면 빈 값 */
    public Optional<Answer> render(ToolResult evidence, ConversationLocale locale) {
        if (evidence.error()) {
            return Optional.empty();
        }
        String content = evidence.content();
        String sourceId = JSON.readTree(content).path("sourceId").stringValue();
        Labels labels = Labels.of(locale);
        List<String> lines = sourceId.startsWith(PublicCatalogFactToolProcessor.PRODUCT_SOURCE_PREFIX)
            ? product(JSON.readValue(content, Product.class), labels) : sizeChart(JSON.readValue(content, SizeChart.class), labels);
        String text = String.join("\n", lines);
        if (lines.isEmpty() || new AnswerSentenceGate(text, contentPolicy).rejection() != null) {
            return Optional.empty();
        }
        return Optional.of(new Answer(text, sourceId, sha256(content)));
    }

    private static List<String> product(Product product, Labels labels) {
        List<String> lines = new ArrayList<>();
        lines.add(labels.name() + ": " + oneLine(product.name()));
        lines.add(labels.status() + ": " + labels.of(product.status()));
        for (OptionGroup group : product.optionGroups()) {
            if (!group.values().isEmpty()) {
                lines.add(oneLine(group.name()) + ": " + group.values().stream().map(value -> oneLine(value.name())).collect(Collectors.joining(", ")));
            }
        }
        if (product.status() != SaleStatus.ON_SALE) {
            return lines; // 상품 전체를 살 수 없으면 조합별 상태가 뜻을 더하지 않는다
        }
        if (product.skus().stream().anyMatch(sku -> sku.status() != SaleStatus.ON_SALE && sku.optionValueIds().isEmpty())) {
            return List.of(); // 옵션으로 가리킬 수 없는 품절은 고객에게 설명할 수 없다
        }
        Map<String, String> names = product.optionGroups().stream().flatMap(group -> group.values().stream())
            .collect(Collectors.toMap(OptionValue::id, value -> oneLine(value.name()), (first, same) -> first));
        for (SaleStatus status : List.of(SaleStatus.SOLD_OUT, SaleStatus.STOP_SELLING)) {
            String combinations = product.skus().stream().filter(sku -> sku.status() == status)
                .map(sku -> sku.optionValueIds().stream().map(names::get).collect(Collectors.joining(" / "))).collect(Collectors.joining(", "));
            if (!combinations.isEmpty()) {
                lines.add(labels.of(status) + ": " + combinations);
            }
        }
        return lines;
    }

    private static List<String> sizeChart(SizeChart chart, Labels labels) {
        List<String> lines = new ArrayList<>();
        lines.add(labels.chartUnit() + ": " + labels.of(chart.unit()));
        for (var row : chart.rows()) {
            Map<String, BigDecimal> values = row.cells().stream().collect(Collectors.toMap(Cell::columnId, Cell::value));
            lines.add(labels.size() + " " + oneLine(row.sizeLabel()) + " - " + chart.columns().stream().filter(column -> values.containsKey(column.id()))
                .map(column -> measurement(column, values.get(column.id()))).collect(Collectors.joining(", ")));
        }
        return lines;
    }

    private static String measurement(Column column, BigDecimal value) {
        return oneLine(column.name()) + ": " + value.stripTrailingZeros().toPlainString();
    }

    /** 값 안의 줄바꿈으로 다른 이름표 줄을 흉내 내지 못하게 한 줄로 만든다. */
    private static String oneLine(String value) {
        return value.replaceAll("(?U)[\\s\\p{Cntrl}]+", " ").strip();
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * @param sourceId 공개 출처 — {@code public-product:<id>} 또는 {@code public-size-chart:<id>}
     * @param evidenceHash 답변을 만든 근거 JSON(키 정렬)의 SHA-256 소문자 hex
     */
    public record Answer(String text, String sourceId, String evidenceHash) {

        /** 본문을 로그 · 예외에 싣지 않는다. */
        @Override
        public String toString() {
            return "Answer[length=" + text.length() + "]";
        }
    }

    /** 판매 상태 이름은 고객 상품 화면(product-service)과 같다. */
    private record Labels(String name, String status, String onSale, String soldOut, String stopSelling, String chartUnit, String inch, String size) {
        private static final Labels KO = new Labels("상품 이름", "판매 상태", "판매중", "품절", "판매 종료", "사이즈표 단위", "인치", "사이즈");
        private static final Labels EN = new Labels("Product name", "Availability", "Available", "Sold out", "No longer sold", "Size chart unit", "inch", "Size");

        private static Labels of(ConversationLocale locale) {
            return switch (locale) {
                case KO -> KO;
                case EN -> EN;
            };
        }

        private String of(SaleStatus value) {
            return switch (value) {
                case ON_SALE -> onSale;
                case SOLD_OUT -> soldOut;
                case STOP_SELLING -> stopSelling;
            };
        }

        private String of(Unit value) {
            return switch (value) {
                case CM -> "cm";
                case INCH -> inch;
            };
        }
    }
}
