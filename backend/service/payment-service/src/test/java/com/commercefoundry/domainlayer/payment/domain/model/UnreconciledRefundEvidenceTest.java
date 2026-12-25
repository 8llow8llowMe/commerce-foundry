package com.commercefoundry.domainlayer.payment.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UnreconciledRefundEvidenceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 11, 2);
    private static final Statement STATEMENT = new Statement(71, "합성 환불 사유", DATE, "TEST-0001");

    @Test
    @DisplayName("같은 이체인지는 환불일 · 확인번호로만 본다 — 행위자 · 사유가 달라도 같다")
    void sameTransferIgnoresActorAndReason() {
        assertThat(STATEMENT.sameTransfer(new Statement(72, "다른 사유", DATE, "TEST-0001"))).isTrue();
        assertThat(STATEMENT.sameTransfer(new Statement(71, "합성 환불 사유", DATE.plusDays(1), "TEST-0001"))).isFalse();
        assertThat(STATEMENT.sameTransfer(new Statement(71, "합성 환불 사유", DATE, "test-0001"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "줄\n바꿈", "영폭\u200B문자"})
    void reasonRulesMatchManualSealMemo(String reason) {
        assertThat(UnreconciledRefundEvidence.isReason(reason)).isFalse();
        assertThatThrownBy(() -> new Statement(71, reason, DATE, "TEST-0001"))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid unreconciled refund evidence").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-", "---", "TEST 0001", "TEST_0001", "시험-0001", "123456789012345678901234567890123456789012345678901"})
    void transferReferenceAllowsOnlyLettersDigitsAndHyphens(String reference) {
        assertThat(UnreconciledRefundEvidence.isTransferReference(reference)).isFalse();
        assertThatThrownBy(() -> new Statement(71, "합성 환불 사유", DATE, reference))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid unreconciled refund evidence").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "a", "-0", "0-", "---Z---", "TEST-0001"})
    void transferReferenceNeedsOnlyOneLetterOrDigit(String reference) {
        assertThat(UnreconciledRefundEvidence.isTransferReference(reference)).isTrue();
        assertThat(new Statement(71, "합성 환불 사유", DATE, reference).transferReference()).isEqualTo(reference);
    }

    @Test
    @DisplayName("저장 길이와 검증 패턴의 상한이 같고, toString 에는 근거 원문이 없다")
    void limitsAndMasking() {
        assertThat(UnreconciledRefundEvidence.isTransferReference("A".repeat(UnreconciledRefundEvidence.TRANSFER_REFERENCE_MAX_LENGTH))).isTrue();
        assertThat(UnreconciledRefundEvidence.isTransferReference("A".repeat(UnreconciledRefundEvidence.TRANSFER_REFERENCE_MAX_LENGTH + 1))).isFalse();
        assertThat(UnreconciledRefundEvidence.isTransferReference("-".repeat(UnreconciledRefundEvidence.TRANSFER_REFERENCE_MAX_LENGTH))).isFalse();
        assertThat(UnreconciledRefundEvidence.isReason("가".repeat(UnreconciledRefundEvidence.REASON_MAX_LENGTH))).isTrue();
        assertThat(UnreconciledRefundEvidence.isReason("가".repeat(UnreconciledRefundEvidence.REASON_MAX_LENGTH + 1))).isFalse();
        var evidence = new UnreconciledRefundEvidence(42, 7, STATEMENT, Instant.parse("2026-11-03T00:00:00Z"));
        assertThat(evidence + " " + evidence.statement()).contains("claimId=42").doesNotContain("합성 환불 사유", "TEST-0001", "2026-11-02", "71");
    }
}
