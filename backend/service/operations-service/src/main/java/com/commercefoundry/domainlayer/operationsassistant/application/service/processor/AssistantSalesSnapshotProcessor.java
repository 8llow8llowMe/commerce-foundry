package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.CURRENCY_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.DAILY_DATA_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.LEGACY_DEFINITION;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.MALFORMED_SNAPSHOT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.PARTIAL;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.UNSUPPORTED_DEFINITION;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.unavailable;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class AssistantSalesSnapshotProcessor {

    private final ObjectMapper mapper;

    public AssistantSalesQuestionEvidence read(SalesReport report, long jobId, SalesReportPeriod period, ZoneId zone, CurrencyCode currency) {
        if (!Long.valueOf(jobId).equals(report.jobId())) {
            return unavailable(SOURCE_MISMATCH, currency, Source.job(jobId));
        }
        var source = new Source(jobId, report.id(), report.generatedAt(), report.definitionVersion());
        if (!period.equals(report.period())) {
            return unavailable(SOURCE_MISMATCH, currency, source);
        }
        if (SalesReport.LEGACY_DEFINITION_VERSION.equals(report.definitionVersion())) {
            return unavailable(LEGACY_DEFINITION, currency, source);
        }
        // v2의 저장 계약을 읽는다. 생성기 최신 버전이 바뀌면 이 검토기가 새 버전을 묵시적으로 해석하지 않는다.
        if (!"v2".equals(report.definitionVersion())) {
            return unavailable(UNSUPPORTED_DEFINITION, currency, source);
        }
        try {
            JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(report.resultJson());
            if (root == null || !root.isObject()) {
                return unavailable(MALFORMED_SNAPSHOT, currency, source);
            }
            String periodType = requiredText(root.path("periodType"));
            String startDate = requiredText(root.path("startDate"));
            String endDate = requiredText(root.path("endDate"));
            String storedZone = requiredText(root.path("zone"));
            if (!period.type().name().equals(periodType) || !period.startDate().toString().equals(startDate)
                || !period.endDate().toString().equals(endDate) || !zone.getId().equals(storedZone)) {
                return unavailable(SOURCE_MISMATCH, currency, source);
            }
            JsonNode selected = findCurrency(root.path("currencies"), currency);
            return selected == null ? unavailable(CURRENCY_MISSING, currency, source) : readCurrency(selected, period, currency, source);
        } catch (JacksonException | DateTimeParseException | InvalidSnapshot ignored) {
            return unavailable(MALFORMED_SNAPSHOT, currency, source);
        }
    }

    private static JsonNode findCurrency(JsonNode sections, CurrencyCode currency) {
        if (!sections.isArray()) {
            throw new InvalidSnapshot();
        }
        JsonNode selected = null;
        for (JsonNode section : sections) {
            if (currency.name().equals(requiredText(section.path("currency")))) {
                if (selected != null) {
                    throw new InvalidSnapshot();
                }
                selected = section;
            }
        }
        return selected;
    }

    private static AssistantSalesQuestionEvidence readCurrency(JsonNode selected, SalesReportPeriod period, CurrencyCode currency, Source source) {
        JsonNode daily = selected.path("dailyNetSales");
        long storedTotal = requiredAmount(selected.path("totals").path("netAmount"));
        if (!daily.isArray()) {
            throw new InvalidSnapshot();
        }
        var amounts = new TreeMap<LocalDate, Long>();
        for (JsonNode day : daily) {
            String storedDate = requiredText(day.path("date"));
            LocalDate date = LocalDate.parse(storedDate);
            if (!date.toString().equals(storedDate) || date.isBefore(period.startDate()) || date.isAfter(period.endDate())
                || amounts.putIfAbsent(date, requiredAmount(day.path("netAmount"))) != null) {
                throw new InvalidSnapshot();
            }
        }
        BigInteger sum = amounts.values().stream().map(BigInteger::valueOf).reduce(BigInteger.ZERO, BigInteger::add);
        if (!sum.equals(BigInteger.valueOf(storedTotal))) {
            throw new InvalidSnapshot();
        }
        if (amounts.isEmpty()) {
            return unavailable(DAILY_DATA_MISSING, currency, source);
        }
        var points = amounts.entrySet().stream().map(entry -> new Day(entry.getKey(), entry.getValue())).toList();
        if (points.size() != period.dates().size()) {
            return new AssistantSalesQuestionEvidence(PARTIAL, currency, source, points, null);
        }
        return new AssistantSalesQuestionEvidence(AVAILABLE, currency, source, points, storedTotal);
    }

    private static String requiredText(JsonNode value) {
        if (!value.isString() || value.stringValue().isBlank()) {
            throw new InvalidSnapshot();
        }
        return value.stringValue();
    }

    private static long requiredAmount(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new InvalidSnapshot();
        }
        return value.longValue();
    }

    private static final class InvalidSnapshot extends RuntimeException {
    }
}
