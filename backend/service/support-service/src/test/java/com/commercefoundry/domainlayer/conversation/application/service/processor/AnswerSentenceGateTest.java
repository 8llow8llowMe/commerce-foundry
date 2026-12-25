package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection.NOT_GROUNDED;
import static com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection.PROMISE;
import static com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection.SENSITIVE;
import static com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection.TOO_LONG;
import static com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection.TOO_MANY;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.application.service.processor.AnswerSentenceGate.Rejection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 저장 전에 먼저 내보내는 문장의 검사(#222). 통과하지 않은 문장과 그 뒤는 나가지 않는다. */
class AnswerSentenceGateTest {

    private static final String KO = "면 100% 소재입니다. 두께는 1.5mm 정도예요! 세탁은\n30도 이하 물에서 하세요。건조기는 쓰지 마세요";
    private static final String EN = "Made of cotton, e.g. twill. Is it 3.5 mm thick? Yes!\nSee https://shop.example/care?id=1 for care.";

    @Test
    void splitsKoreanAndEnglishSentencesAndKeepsTheOriginalText() {
        assertThat(all(gate(KO), KO)).containsExactly("면 100% 소재입니다.", " 두께는 1.5mm 정도예요!", " 세탁은", "\n30도 이하 물에서 하세요。", "건조기는 쓰지 마세요");
        assertThat(all(gate(EN), EN)).containsExactly("Made of cotton, e.g.", " twill.", " Is it 3.5 mm thick?", " Yes!",
            "\nSee https://shop.example/care?id=1 for care.");
    }

    /** 어디서 잘려 오든 결과가 같다. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 7, 11})
    void chunkBoundariesDoNotChangeTheSentences(int size) {
        for (String text : List.of(KO, EN)) {
            List<String> chunks = new ArrayList<>();
            for (int at = 0; at < text.length(); at += size) {
                chunks.add(text.substring(at, Math.min(text.length(), at + size)));
            }
            List<String> sentences = all(gate(text), chunks.toArray(String[]::new));
            assertThat(sentences).isEqualTo(all(gate(text), text));
            assertThat(String.join("", sentences)).isEqualTo(text);
        }
    }

    @Test
    void releasesASentenceOnlyWhenItIsComplete() {
        AnswerSentenceGate gate = gate("두께는 1.5mm 입니다. 끝.");
        assertThat(gate.accept("두께는 1.")).isEmpty();
        assertThat(gate.accept("5mm 입니다.")).isEmpty();
        assertThat(gate.accept(" ")).containsExactly("두께는 1.5mm 입니다.");
        assertThat(gate.accept("끝.")).isEmpty();
        assertThat(gate.finish()).containsExactly(" 끝.");
        assertThat(gate.finish()).isEmpty();
        assertThat(gate.rejection()).isNull();
    }

    @Test
    void groundingIgnoresCaseWidthAndSpacingOnly() {
        assertThat(all(gate("Wash  in COLD\nwater. ＡＢ형 안내."), "wash in cold water. AB형 안내.")).hasSize(2);
    }

    /** 근거의 일부 낱말 · 숫자 · 주소만 맞은 문장은 통과하지 못한다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "교환이 가능하지 않습니다. | 교환이 가능",
        "두께는 3.5mm 입니다. | 두께는 3.",
        "두께는 3.5mm 입니다. | 5mm 입니다.",
        "영하 -5도까지 견딥니다. | 5도까지 견딥니다.",
        "Unwashable fabric. | washable fabric.",
        "안내는 https://shop.example/care 참고. | 안내는 https://shop",
        "면 소재입니다. | 울 소재입니다.",
        "면 소재입니다. | https://other.example 를 보세요.",
        "면 소재입니다. | other@shop.example",
        "면 소재입니다. | ...",
    })
    void textOutsideTheEvidenceIsRejected(String evidence, String answer) {
        AnswerSentenceGate gate = gate(evidence);
        assertThat(all(gate, answer)).isEmpty();
        assertThat(gate.rejection()).isEqualTo(NOT_GROUNDED);
    }

    @Test
    void aLaterWholeWordMatchStillCounts() {
        assertThat(all(gate("면소재 아님. 면 추천."), "면")).containsExactly("면");
    }

    @Test
    void rejectionBlocksThatSentenceAndEverythingAfterIt() {
        AnswerSentenceGate gate = gate("첫 문장. 둘째 문장. 셋째 문장.");
        assertThat(gate.accept("첫 문장. 지어낸 문장. 둘째 문장. ")).containsExactly("첫 문장.");
        assertThat(gate.rejection()).isEqualTo(NOT_GROUNDED);
        assertThat(gate.accept("셋째 문장. ")).isEmpty();
        assertThat(gate.finish()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "무조건 줄지 않습니다.", "100% 보장합니다.", "１００％ 환불.", "반드시 환불해 드립니다.", "품질을 보장해 드립니다.", "무\u200b조건 됩니다.",
        "전액 환불을 보장하겠습니다.", "환불을 보장할게요.", "품질을 보장 합니다.", "100% 전액 환불됩니다.", "절대 줄지 않습니다.",
        "환불 보장.", "보장됩니다.", "보장한다.", "반드시 전액 돌려드리고 보상합니다.", "절대로 안 줄어요.", "변형은 전혀 없습니다.", "환불을 약속드립니다.",
        "We guarantee the fit.", "Guaranteed not to shrink.", "It is 100% safe.", "Works 100 percent.", "No matter what, it fits.",
        "we guarantee", "guaranteed", "It will never shrink.", "It'll never fade.", "This fabric never shrinks.", "We promised a refund.",
        "You always get a refund.", "One hundred percent safe.", "You get a full refund."
    })
    void promisesAreRejectedEvenWhenTheEvidenceContainsThem(String sentence) {
        assertRejected(sentence, PROMISE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"면 100% 소재입니다.", "반드시 찬물에 세탁하세요.", "품질 보장 기간은 안내문을 보세요.", "보장 한도는 안내문을 보세요.",
        "절대 표백제를 쓰지 마세요.", "절대 삶으면 안 됩니다.", "절대 젖지 않도록 하세요.", "Never tumble dry.", "Shrinks by 1100% never.", "Made of 95% cotton."})
    void ordinaryGuidanceIsNotAPromise(String sentence) {
        assertThat(all(gate(sentence), sentence)).containsExactly(sentence);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "연락처는 010-1234-5678 입니다.", "메일은 help@shop.example 입니다.", "카드번호 4111 1111 1111 1111 입니다.", "비밀번호는 abcd1234 입니다.",
        "비밀\u200b번호는 abcd1234", "010-12\u200b34-5678"
    })
    void sensitiveValuesAreRejectedEvenWhenTheEvidenceContainsThem(String sentence) {
        assertRejected(sentence, SENSITIVE);
    }

    /** 이름표와 값이 문장 경계로 나뉘어도 값은 나가지 않는다. 근거에서는 떨어져 있던 둘을 답변이 붙여도 마찬가지다. */
    @Test
    void sensitiveValueSplitFromItsLabelIsRejected() {
        String evidence = "1234567890\n세탁과 보관 방법을 차례로 안내합니다\n입금 계좌";
        assertThat(all(gate(evidence), "1234567890")).as("이름표가 가까이 없으면 계좌로 보지 않는다").hasSize(1);

        AnswerSentenceGate gate = gate(evidence);
        assertThat(all(gate, "입금 계좌\n1234567890")).containsExactly("입금 계좌");
        assertThat(gate.rejection()).isEqualTo(SENSITIVE);
    }

    /** 근거 본문 어디든 금지된 것이 있으면 그와 무관한 문장도 먼저 보내지 않는다. */
    @Test
    void forbiddenEvidenceBlocksFromTheStart() {
        for (String forbidden : List.of("입금 계좌\n1234567890", "비밀\u200b번호는 abcd1234")) {
            AnswerSentenceGate gate = gate("면 소재입니다. " + forbidden);
            assertThat(gate.rejection()).isEqualTo(SENSITIVE);
            assertThat(gate.accept("면 소재입니다. ")).isEmpty();
        }
        assertThat(gate("면 소재입니다. 무조건 환불됩니다.").rejection()).isEqualTo(PROMISE);
    }

    /** 문장 수 상한을 넘는 입력은 하나도 검사하지 않고 막는다. 나눠 와도 상한은 답변 전체에 걸린다. */
    @Test
    void tooManySentencesAreRejectedWithoutReleasingAny() {
        String limit = "가\n".repeat(AnswerSentenceGate.MAX_CHECKED_SENTENCES);
        assertThat(all(gate(limit), limit)).hasSize(AnswerSentenceGate.MAX_CHECKED_SENTENCES);

        for (String text : List.of(limit + "가\n", limit + "가", "가\n".repeat(999))) {
            AnswerSentenceGate gate = gate(text);
            assertThat(gate.accept(text + "\n")).isEmpty();
            assertThat(gate.rejection()).isEqualTo(TOO_MANY);
        }

        AnswerSentenceGate split = gate(limit);
        assertThat(split.accept(limit)).hasSize(AnswerSentenceGate.MAX_CHECKED_SENTENCES);
        split.accept("가");
        assertThat(split.finish()).isEmpty();
        assertThat(split.rejection()).isEqualTo(TOO_MANY);
    }

    @Test
    void maskedPlaceholdersInTheStoredBodyPass() {
        assertThat(all(gate("전화 [PHONE] 로 문의하세요."), "전화 [PHONE] 로 문의하세요.")).hasSize(1);
    }

    @Test
    void unterminatedInputIsBoundedAndRejected() {
        String longText = "가".repeat(AnswerSentenceGate.MAX_SENTENCE_LENGTH + 1);
        AnswerSentenceGate streamed = gate(longText);
        for (int i = 0; i < longText.length(); i++) {
            assertThat(streamed.accept("가")).isEmpty();
        }
        assertThat(streamed.rejection()).isEqualTo(TOO_LONG);

        AnswerSentenceGate atOnce = gate(longText + ". 끝.");
        assertThat(all(atOnce, longText + ". 끝.")).isEmpty();
        assertThat(atOnce.rejection()).isEqualTo(TOO_LONG);

        String limit = "가".repeat(AnswerSentenceGate.MAX_SENTENCE_LENGTH);
        assertThat(all(gate(limit), limit)).containsExactly(limit);
    }

    @Test
    void blankInputReleasesNothing() {
        AnswerSentenceGate gate = gate("본문");
        assertThat(all(gate, " \n", "\n ")).isEmpty();
        assertThat(gate.rejection()).isNull();
    }

    private static void assertRejected(String sentence, Rejection reason) {
        AnswerSentenceGate gate = gate(sentence);
        assertThat(all(gate, sentence)).isEmpty();
        assertThat(gate.rejection()).isEqualTo(reason);
    }

    private static AnswerSentenceGate gate(String evidence) {
        return new AnswerSentenceGate(evidence, new MessageContentPolicy());
    }

    private static List<String> all(AnswerSentenceGate gate, String... chunks) {
        List<String> sentences = new ArrayList<>();
        for (String chunk : chunks) {
            sentences.addAll(gate.accept(chunk));
        }
        sentences.addAll(gate.finish());
        return sentences;
    }
}
