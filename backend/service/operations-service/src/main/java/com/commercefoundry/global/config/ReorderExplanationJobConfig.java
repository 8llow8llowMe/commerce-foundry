package com.commercefoundry.global.config;

import static com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai.ReorderExplanationAiAdapter.FEATURE;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.properties.AiProperties;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ReorderExplanationSnapshotClientAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai.ReorderExplanationAiAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationExecutionStoreProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobProcessor;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"operations.reorder-explanation.enabled", "ai.enabled"}, havingValue = "true")
public class ReorderExplanationJobConfig {

    @Bean
    ReorderExplanationJobProcessor reorderExplanationJob(ReorderExplanationExecutionFacade state, ReorderExplanationSnapshotPort snapshots,
                                                         ReorderExplanationProviderPort provider, Clock clock) {
        return new ReorderExplanationJobProcessor(state, snapshots, provider, clock);
    }

    @Bean
    ReorderExplanationExecutionFacade reorderExplanationExecution(JobContextReadProcessor jobs, ReorderExplanationExecutionStoreProcessor store,
                                                                Clock clock, PlatformTransactionManager transactions) {
        return new ReorderExplanationExecutionFacade(jobs, store, clock, transactions);
    }

    @Bean
    ReorderExplanationExecutionStoreProcessor reorderExplanationExecutionStore(ReorderExplanationInputPort inputs, ReorderExplanationExecutionPort executions) {
        return new ReorderExplanationExecutionStoreProcessor(inputs, executions);
    }

    @Bean
    ReorderExplanationSnapshotClientAdapter reorderExplanationSnapshots(ReorderExplanationSnapshotClient client) {
        return new ReorderExplanationSnapshotClientAdapter(client);
    }

    @Bean
    ReorderExplanationProviderPort reorderExplanationProvider(AiClient client, AiProperties ai) {
        AiProperties.Feature feature = ai.features().get(FEATURE);
        // AI 라우터는 기능별 OpenAI 명시 설정에서만 단일 전송을 지원한다.
        if (!"openai".equals(ai.providerFor(FEATURE)) || feature == null || feature.provider() == null) {
            throw new IllegalStateException("재주문 설명의 단일 전송에 ai.features." + FEATURE + ".provider=openai 설정이 필요합니다.");
        }
        return new ReorderExplanationAiAdapter(client);
    }
}
