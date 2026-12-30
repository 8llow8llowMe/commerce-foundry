package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.commercefoundry.domainlayer.conversation.domain.model.ErasedMessageContent;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 짧은 보존 기간을 써도 되는 글인지(#470). 모두 합성 문장이다. 틀리면 되돌릴 수 없으므로 거짓(3년)이 기본이다. */
class RetentionInquiryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "배송 얼마나 걸려요?", "배송 언제 오나요?", "배송언제오나요", "주문한 상품 배송은 언제 오나요", "송장 조회는 어디서 하나요?", "제주도 배송도 되나요?", "안녕하세요 배송 언제 와요? 감사합니다",
        "해외 배송 가능한가요?", "[ADDRESS] 까지 배송 며칠 걸려요?", "[PHONE] 배송 안내 되나요?", "배송비 얼마예요?", "배송비 무료 기준 알려 주세요",
        "사이즈 M 은 가슴둘레가 몇인가요?", "어깨 치수 알려주세요 ㅎㅎ", "사이즈표 보여주세요 😊", "소매 치수가 어떻게 되나요?", "키 170 몸무게 60kg 인데 어떤 사이즈 입어야 하나요?",
        "How long does shipping take?", "When will shipping start?", "What size should I order?", "Do you offer free delivery to Canada?", "How much is shipping?",
        "Which size fits a 95 cm chest?", "Hi, when will shipping start? Thank you!"
    })
    @DisplayName("정해진 낱말로만 묻는 배송 일정 · 배송비 · 치수 질문은 단순 문의다")
    void routineInquiries(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "안녕하세요", "안녕하세요!", "안녕", "네", "넵~", "예", "네네", "감사합니다 ^^", "고맙습니다 🙏", "알겠습니다.", "수고하세요", "안녕하세요. 네, 감사합니다 ㅎㅎ",
        "ok", "Okay!", "yes", "Hi", "Hello", "Thanks", "Thank you.", "Hello, thank you!"
    })
    @DisplayName("인사말 · 맞장구뿐인 글은 단순하다")
    void greetings(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // 교환
        "사이즈가 작은데 큰 걸로 다시 보내주실 수 있나요?", "사이즈 M 말고 L 로 보내주세요", "사이즈 L 로 주세요", "사이즈 L 로 되나요?", "사이즈 L 가능한가요?", "사이즈가 안 맞아요",
        "Can I get a bigger size?", "The size is too small", "Do you have this in size L instead?",
        // 환불 · 반품
        "택배로 물건 돌려보내고 싶어요", "택배 회수해 주세요", "배송비 돌려주세요", "배송비 언제 오나요?", "배송비 언제 돌려주나요?", "How do I send back my parcel?", "I want my money back for shipping",
        "Is the delivery fee nonrefundable?",
        "택배 어디로 발송하나요?", "상품 택배 발송은 어디로 하나요?", "택배 발송 방법 알려주세요", "택배는 언제까지 발송하나요?", "택배 언제 까지 되나요?", "[ADDRESS] 로 택배 발송하나요?", "택배 언제 하나요?",
        "택배비는 어떻게 되나요?", "How do I ship the parcel to you?", "Where do I ship the parcel?", "Where do I take the parcel?", "When will you take the parcel?",
        // 파손 · 불량
        "택배가 부서졌어요", "택배가 찌그러졌어요", "배송 상자가 젖었어요", "배송된 저고리 단추가 떨어졌어요", "배송 온 옷에 곰팡이가 있어요", "배송받고 보니 실밥이 터졌어요", "배송 옷이 뜯어져 있어요",
        "사이즈표는 총장 100인데 실측은 90인가요?", "사이즈 L인데 실측은 M 인가요?", "사이즈 L인데 M이에요 어떻게 되나요?", "M 사이즈인데 L 추천해 주세요", "키 170 사이즈 M 인데 L 추천해주세요",
        "My parcel was crushed", "The parcel is ruined", "The delivery had a rip in the sleeve",
        // 오배송 · 누락 · 분실
        "배송된 게 주문한 옷이 아니에요", "M 시켰는데 L 사이즈가 들어있어요", "주문한 사이즈랑 다르게 왔네요", "2개 시켰는데 1개만 배송됐어요", "배송 1개만 왔네요", "배송 상품 한 개가 부족해요",
        "배송완료라는데 물건이 없어요", "택배가 없어졌어요", "택배 어디 있어요?", "택배 어디예요?", "주문한 상품 택배 어디인가요?", "What is in the parcel?", "택배가 옆집으로 갔어요", "배송 왜 안 와요?", "배송이 너무 오래 걸려요",
        "I got size L instead of M", "My parcel is not what I ordered", "Got someone else's parcel", "My parcel never showed up", "The parcel was empty", "Where is my parcel?",
        // 결제
        "배송비가 이중으로 나갔어요", "배송비를 두 번 냈어요", "배송비 결재했는데 주문이 안 보여요", "배송비 결제는 어떻게 하나요?", "Was I overcharged for shipping?", "Shipping fee was deducted twice",
        "I didn't authorize this shipping transaction", "Is shipping prepaid?", "What is the shipping fee for?",
        // 단순 질문에 이어 붙인 말
        "배송 언제 오나요? 환불이요", "배송 언제 오나요 환\u200b불", "How long does shipping take? Also it arrived torn", "How long does shipping take to get my money back?"
    })
    @DisplayName("배송 · 사이즈 낱말이 들어 있어도 교환 · 환불 · 파손 · 오배송 · 결제를 말하는 글은 3년이다")
    void disputesMentioningDeliveryOrSize(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isFalse();
    }

    @Test
    @DisplayName("정해진 낱말만 길게 이어 붙인 최대 길이 글도 바로 판정한다")
    void longInput() {
        String joined = "배송은이가도".repeat(333);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(RetentionInquiry.isRoutine(joined)).isFalse());
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(RetentionInquiry.isRoutine("네".repeat(2_000))).isTrue());
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(RetentionInquiry.isRoutine("사이즈 " + "1 ".repeat(990) + "몇")).isFalse());
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(RetentionInquiry.isRoutine("배송 언제 ".repeat(330) + "없")).isFalse());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "결제했는데 배송 언제 와요", "오배송일 경우 어떻게 되나요", "안녕하세요 환불이요", "What packing material prevents items from being damaged during shipping?",
        "카드 [CARD] 배송 문의", "[CARD] 배송 문의", "[SECRET] 배송 문의", "[RRN] 배송 문의", "[ACCOUNT] 배송 문의", "[PII] 배송 문의", "[NEW_RULE] 배송 문의"
    })
    @DisplayName("분류가 배송이어도 결제 · 오배송 · 민감 정보 자리표시가 있으면 3년이다")
    void deliveryInquiriesThatMustBeKept(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "配送はいつですか shipping", "什么时候配送 size", "Когда доставка shipping", "Où est mon colis, delivery après paiement", "배송 ㅎㅂ", "ㅎㅂ 배송 언제 와요"
    })
    @DisplayName("한글 · 영문자로 읽을 수 없는 글자가 섞이면 배송 낱말이 있어도 3년이다")
    void unreadableLanguages(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "배송", "택배요", "배송 문의", "배송이요. 사이즈요.", "배송 언제 와요 ㅠㅠ", "size", "shipping please", "이거 재고 있나요?", "언제요?", "M 이요", "네 그걸로 해주세요", "Is this ramie?", "주문 상태 알려주세요",
        "???", "👍", "ㅠㅠ", "1234", "no", "안녕히"
    })
    @DisplayName("알아보지 못한 문장은 3년이다")
    void unrecognizedSentences(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isFalse();
    }

    @ParameterizedTest
    @MethodSource("erasedContents")
    @DisplayName("이미 지운 문구는 무엇을 물었는지 알 수 없어 단순 문의가 아니다")
    void erasedContent(String content) {
        assertThat(RetentionInquiry.isRoutine(content)).isFalse();
    }

    static Set<String> erasedContents() {
        return ErasedMessageContent.all();
    }
}
