package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import java.math.BigDecimal;
import java.util.List;

/** 공개 HTTP 응답에서 선택한 사실. 성공한 원천에만 출처 ID가 있다. */
public sealed interface PublicCatalogEvidence {

    record Product(String sourceId, String name, SaleStatus status, List<OptionGroup> optionGroups, List<Sku> skus) implements PublicCatalogEvidence {
        public Product {
            optionGroups = List.copyOf(optionGroups);
            skus = List.copyOf(skus);
        }
    }

    record OptionGroup(String id, String name, List<OptionValue> values) {
        public OptionGroup {
            values = List.copyOf(values);
        }
    }

    record OptionValue(String id, String name) {}

    record Sku(String id, List<String> optionValueIds, SaleStatus status) {
        public Sku {
            optionValueIds = List.copyOf(optionValueIds);
        }
    }

    enum SaleStatus {
        ON_SALE, SOLD_OUT, STOP_SELLING
    }

    record SizeChart(String sourceId, Unit unit, List<Column> columns, List<Row> rows) implements PublicCatalogEvidence {
        public SizeChart {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }

    enum Unit {
        CM, INCH
    }

    record Column(String id, String name) {}

    record Row(String sizeLabel, List<Cell> cells) {
        public Row {
            cells = List.copyOf(cells);
        }
    }

    record Cell(String columnId, BigDecimal value) {}

    enum Missing implements PublicCatalogEvidence {
        NOT_PUBLIC_OR_MISSING, NO_SIZE_CHART, TIMEOUT, UNAVAILABLE
    }
}
