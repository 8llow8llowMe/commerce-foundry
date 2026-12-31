package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.client.AiContent.ToolResult;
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
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 확인한 공개 상품 · 사이즈표 근거를 "이름표: 값" 고정 틀로 옮긴다(#222). 모델 문장을 쓰지 않고 근거에 없는 가격 · 배송 · 할인 · 환불을 말하지 않는다.
 * 상품 이름 같은 값도 운영자가 쓴 글이므로 이름표를 붙이기 전에 값마다 {@link CatalogValuePhrases} 와 {@link AnswerSentenceGate} 의 금지 검사를 거치고,
 * 완성한 글도 다시 본다. 걸리거나 2000자를 넘으면 고치거나 자르지 않고 답을 만들지 않는다.
 */
@Component
@RequiredArgsConstructor
public class CatalogAnswerProcessor {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /**
     * 옵션 조합 수의 상한. 근거 JSON 은 8 KiB 이하라 SKU 는 200개에 못 미치므로, 이보다 많은 조합은 대부분 SKU 가 없고 그 목록만으로 2000자를 넘는다.
     * 어차피 답이 되지 않을 조합을 만들지 않는다.
     */
    private static final int MAX_COMBINATIONS = 1000;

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
        if (lines.isEmpty() || rejected(text)) {
            return Optional.empty();
        }
        return Optional.of(new Answer(text, sourceId, sha256(content)));
    }

    private boolean rejected(String text) {
        return new AnswerSentenceGate(text, contentPolicy).rejection() != null;
    }

    /** 이름표와 섞이면 검사를 비켜 가는 값이 있어(국문 이름표 뒤의 영문 '100% …') 원천 값만 따로 본다. */
    private boolean unsafe(Stream<String> values) {
        return values.anyMatch(value -> CatalogValuePhrases.contains(value) || rejected(value));
    }

    /** @return 답변 줄. 답을 만들 수 없으면 빈 목록 */
    private List<String> product(Product product, Labels labels) {
        List<OptionGroup> groups = product.optionGroups().stream().filter(group -> !group.values().isEmpty()).toList();
        if (unsafe(Stream.concat(Stream.of(product.name()),
            groups.stream().flatMap(group -> Stream.concat(Stream.of(group.name()), group.values().stream().map(OptionValue::name)))))) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add(labels.name() + ": " + oneLine(product.name()));
        lines.add(labels.status() + ": " + labels.of(product.status()));
        for (OptionGroup group : groups) {
            lines.add(oneLine(group.name()) + ": " + group.values().stream().map(value -> oneLine(value.name())).collect(Collectors.joining(", ")));
        }
        if (product.status() != SaleStatus.ON_SALE) {
            return lines; // 상품 전체를 살 수 없으면 조합별 상태가 뜻을 더하지 않는다
        }
        if (groups.isEmpty()) {
            // 옵션으로 가리킬 수 없는 품절은 고객에게 설명할 수 없다
            return product.skus().stream().allMatch(sku -> sku.status() == SaleStatus.ON_SALE && sku.optionValueIds().isEmpty()) ? lines : List.of();
        }
        return addUnavailable(lines, groups, product.skus(), labels) ? lines : List.of();
    }

    /**
     * 살 수 없는 조합을 품절 · 판매 종료 · SKU 없음으로 나눠 덧붙인다. 옵션 값만 나열하면 없는 조합도 살 수 있는 것으로 읽힌다.
     *
     * @return 조합이 너무 많거나, 그룹마다 값 하나씩인 조합으로 가리킬 수 없는 SKU 가 있으면 false
     */
    private static boolean addUnavailable(List<String> lines, List<OptionGroup> groups, List<Sku> skus, Labels labels) {
        List<List<OptionValue>> combinations = combinations(groups);
        Map<Set<String>, SaleStatus> statuses = skus.stream()
            .collect(Collectors.toMap(sku -> Set.copyOf(sku.optionValueIds()), Sku::status, (first, duplicate) -> first));
        List<String> soldOut = new ArrayList<>();
        List<String> stopped = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int matched = 0;
        for (List<OptionValue> combination : combinations) {
            SaleStatus status = statuses.get(combination.stream().map(OptionValue::id).collect(Collectors.toSet()));
            matched += status == null ? 0 : 1;
            String name = combination.stream().map(value -> oneLine(value.name())).collect(Collectors.joining(" / "));
            if (status == null) {
                missing.add(name);
            } else if (status != SaleStatus.ON_SALE) {
                (status == SaleStatus.SOLD_OUT ? soldOut : stopped).add(name);
            }
        }
        addLine(lines, labels.soldOut(), soldOut);
        addLine(lines, labels.stopSelling(), stopped);
        addLine(lines, labels.notAvailable(), missing);
        return !combinations.isEmpty() && matched == skus.size();
    }

    private static void addLine(List<String> lines, String label, List<String> values) {
        if (!values.isEmpty()) {
            lines.add(label + ": " + String.join(", ", values));
        }
    }

    /** 그룹마다 값 하나씩 고른 모든 조합. {@link #MAX_COMBINATIONS} 를 넘으면 만들지 않고 빈 목록. */
    private static List<List<OptionValue>> combinations(List<OptionGroup> groups) {
        List<List<OptionValue>> combinations = List.of(List.of());
        for (OptionGroup group : groups) {
            if ((long) combinations.size() * group.values().size() > MAX_COMBINATIONS) {
                return List.of();
            }
            combinations = combinations.stream()
                .flatMap(chosen -> group.values().stream().map(value -> Stream.concat(chosen.stream(), Stream.of(value)).toList())).toList();
        }
        return combinations;
    }

    private List<String> sizeChart(SizeChart chart, Labels labels) {
        if (unsafe(Stream.concat(chart.columns().stream().map(Column::name), chart.rows().stream().map(Row::sizeLabel)))) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add(labels.chartUnit() + ": " + labels.of(chart.unit()));
        for (Row row : chart.rows()) {
            Map<String, BigDecimal> values = row.cells().stream().collect(Collectors.toMap(Cell::columnId, Cell::value));
            lines.add(labels.size() + " " + oneLine(row.sizeLabel()) + " - " + chart.columns().stream().filter(column -> values.containsKey(column.id()))
                .map(column -> measurement(column, values.get(column.id()))).collect(Collectors.joining(", ")));
        }
        lines.add(labels.measuringGuide());
        return lines;
    }

    private static String measurement(Column column, BigDecimal value) {
        return oneLine(column.name()) + ": " + value.stripTrailingZeros().toPlainString();
    }

    /** 이어진 공백을 한 칸으로 줄인다. 다른 이름표 줄을 흉내 낼 수 있는 줄바꿈은 앞의 검사가 이미 거절한다. */
    private static String oneLine(String value) {
        return value.replaceAll("(?U)\\s+", " ").strip();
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
    private record Labels(String name, String status, String onSale, String soldOut, String stopSelling, String notAvailable,
                          String chartUnit, String inch, String size, String measuringGuide) {
        private static final Labels KO = new Labels("상품 이름", "판매 상태", "판매중", "품절", "판매 종료", "선택할 수 없음",
            "사이즈표 단위", "인치", "사이즈", "측정 기준은 상품 화면의 사이즈표를 확인해 주세요.");
        private static final Labels EN = new Labels("Product name", "Availability", "Available", "Sold out", "No longer sold", "Not available",
            "Size chart unit", "inch", "Size", "Please check the size chart on the product page for how each measurement is taken.");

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
