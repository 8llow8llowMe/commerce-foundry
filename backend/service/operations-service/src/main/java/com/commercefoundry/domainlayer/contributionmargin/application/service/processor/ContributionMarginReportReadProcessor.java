package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.REPORT_NOT_FOUND;

import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.contributionmargin.application.info.ContributionMarginReportDetailInfo;
import com.commercefoundry.domainlayer.contributionmargin.application.info.ContributionMarginReportDetailInfo.CurrencyInfo;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot.CurrencyRow;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Comparator;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.EnumFeature;

@Component
public class ContributionMarginReportReadProcessor {

    private final ObjectReader reader;
    private final ObjectReader snapshotReader;

    public ContributionMarginReportReadProcessor(ObjectMapper mapper) {
        reader = mapper.rebuild().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build().reader()
            .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        snapshotReader = reader.forType(ContributionMarginReportSnapshot.class)
            .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .with(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    public ContributionMarginReportDetailInfo read(long id, Instant generatedAt, String payloadJson, String resultJson) {
        if (resultJson == null || resultJson.length() > ContributionMarginReportSnapshot.MAX_JSON_BYTES
            || resultJson.getBytes(StandardCharsets.UTF_8).length > ContributionMarginReportSnapshot.MAX_JSON_BYTES) {
            throw new ContributionMarginReportException(REPORT_NOT_FOUND);
        }
        try {
            Query requested = readRequest(payloadJson);
            ContributionMarginReportSnapshot snapshot = snapshotReader.readValue(resultJson);
            if (snapshot == null || snapshot.reportId() != id || !snapshot.query().equals(requested) || generatedAt.isBefore(requested.to())) {
                throw new ContributionMarginReportException(REPORT_NOT_FOUND);
            }
            var currencies = snapshot.currencies().stream().sorted(Comparator.comparing(CurrencyRow::currency))
                .map(row -> new CurrencyInfo(row.currency(), row.totals(), ContributionMarginReportSnapshot.salesRanking(row.products()),
                    ContributionMarginReportSnapshot.marginRanking(row.products()))).toList();
            return new ContributionMarginReportDetailInfo(id, snapshot.version(), generatedAt, requested.from(), requested.to(), requested.currency(), currencies);
        } catch (JacksonException | IllegalArgumentException | ArithmeticException | DateTimeException invalid) {
            throw new ContributionMarginReportException(REPORT_NOT_FOUND);
        }
    }

    Query readRequest(String payloadJson) {
        JsonNode payload = reader.readTree(payloadJson);
        if (payload == null || !payload.isObject() || !payload.path("version").isInt()
            || payload.path("version").intValue() != ContributionMarginReportJob.PAYLOAD_VERSION) {
            throw new ContributionMarginReportException(REPORT_NOT_FOUND);
        }
        JsonNode currency = payload.get("currency");
        if (!payload.path("from").isString() || !payload.path("to").isString() || (currency != null && !currency.isString())) {
            throw new ContributionMarginReportException(REPORT_NOT_FOUND);
        }
        return new Query(Instant.parse(payload.get("from").stringValue()), Instant.parse(payload.get("to").stringValue()),
            currency == null ? null : CurrencyCode.valueOf(currency.stringValue()));
    }
}
