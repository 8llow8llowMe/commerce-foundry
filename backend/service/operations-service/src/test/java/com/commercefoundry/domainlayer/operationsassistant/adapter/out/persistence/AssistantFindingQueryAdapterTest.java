package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository.SeverityCount;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingScanRepository;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 심각도 행을 건수로 옮기는 규칙. 실제 질의는 {@link AssistantFindingPersistenceContract} 가 본다. */
class AssistantFindingQueryAdapterTest {

    private static final AssistantFindingType TYPE = AssistantFindingType.OVERDUE_FULFILLMENT;

    private final AssistantFindingRepository findings = mock(AssistantFindingRepository.class);
    private final AssistantFindingQueryAdapter adapter = new AssistantFindingQueryAdapter(findings, mock(AssistantFindingScanRepository.class));

    private record Row(Severity severity, long count) implements SeverityCount {

        @Override
        public Severity getSeverity() {
            return severity;
        }

        @Override
        public long getFindingCount() {
            return count;
        }
    }

    @Test
    @DisplayName("조회한 건수를 모두 담지 못하면 적은 건수를 돌려주지 않고 실패한다")
    void refusesCountsThatDoNotAddUp() {
        when(findings.countBySeverity(AssistantFinding.Status.OPEN, TYPE.name())).thenReturn(List.of(new Row(Severity.WARNING, 2)));
        assertThat(adapter.countOpen(TYPE)).isEqualTo(new AssistantFindingOpenCounts(0, 2, 0));

        // 아직 없는 네 번째 심각도 대신, 어느 칸에도 담기지 않는 행을 쓴다
        when(findings.countBySeverity(AssistantFinding.Status.OPEN, TYPE.name())).thenReturn(List.of(new Row(Severity.WARNING, 2), new Row(null, 1)));
        assertThatThrownBy(() -> adapter.countOpen(TYPE)).isInstanceOf(IllegalStateException.class);
    }
}
