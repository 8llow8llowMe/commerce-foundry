package com.commercefoundry.domainlayer.salesreport.adapter.out.ai;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.ai.prompt.PromptValues;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryCandidate;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class SalesReportAiSummaryAdapter implements SalesReportAiSummaryPort {

    private static final String FEATURE = "sales-report-summary";

    private final AiClient client;
    private final PromptTemplates templates;
    private final ObjectMapper mapper;

    @Override
    public List<String> select(List<SalesReportSummaryCandidate> candidates, long jobId) {
        List<String> candidateIds = candidates.stream().map(SalesReportSummaryCandidate::id).toList();
        var request = templates.get(FEATURE).render(PromptValues.create().put("factsJson", mapper.writeValueAsString(candidates)))
            .withCallerRef("job:" + jobId);
        try {
            return client.complete(request, Selection.class,
                selected -> SalesReportSummaryFact.validSelection(selected.factIds(), candidateIds) ? List.of() : List.of("invalid fact selection"))
                .value().factIds();
        } catch (AiException ignored) {
            return List.of();
        }
    }

    public record Selection(List<String> factIds) {
    }
}
