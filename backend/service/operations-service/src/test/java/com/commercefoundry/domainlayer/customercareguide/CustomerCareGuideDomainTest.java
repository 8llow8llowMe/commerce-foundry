package com.commercefoundry.domainlayer.customercareguide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CustomerCareGuideDomainTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void editingKeepsPublishedSnapshotAndSameTextStillCreatesAnotherDraft() {
        var first = existingGuide(" \u00a0예시 안내\n다음 줄\u202f ");
        var published = first.publish(0L, true, 7L, NOW);
        assertThat(published.publication().texts().deliveryPeriodText()).isEqualTo("예시 안내\n다음 줄");

        var edited = published.save(0L, new CustomerCareGuide.Texts("합성 새 초안", " \t "));
        assertThat(edited.publication()).isEqualTo(published.publication());
        assertThat(edited.draft().exchangeReturnText()).isNull();
        assertThat(edited.save(0L, edited.draft()).draftRevision()).isEqualTo(3);
    }

    @Test
    void staleVersionIsRejectedBeforeDuplicatePublishAndCurrentRetryDoesNotRewriteAuditFacts() {
        var published = existingGuide("예시 초안").publish(0L, true, 7L, NOW);
        assertThat(published.publish(0L, true, 9L, NOW.plusSeconds(1))).isSameAs(published);
        assertThatThrownBy(() -> published.publish(1L, true, 9L, NOW))
            .isInstanceOfSatisfying(CustomerCareGuide.RuleViolation.class,
                error -> assertThat(error.reason()).isEqualTo(CustomerCareGuide.Reason.CONFLICT));
    }

    @Test
    void publishingRequiresReviewAndAtLeastOneNonBlankText() {
        assertThatThrownBy(() -> existingGuide("내용 있음").publish(0L, false, 7L, NOW))
            .isInstanceOfSatisfying(CustomerCareGuide.RuleViolation.class,
                error -> assertThat(error.reason()).isEqualTo(CustomerCareGuide.Reason.REVIEW_REQUIRED));
        assertThatThrownBy(() -> existingGuide(" \r\n\t\u00a0\u202f ").publish(0L, true, 7L, NOW))
            .isInstanceOfSatisfying(CustomerCareGuide.RuleViolation.class,
                error -> assertThat(error.reason()).isEqualTo(CustomerCareGuide.Reason.EMPTY_DRAFT));
    }

    private static CustomerCareGuide existingGuide(String text) {
        return new CustomerCareGuide(1L, "ko", 0L, 1L, new CustomerCareGuide.Texts(text, null), null);
    }
}
