package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InquiryClassifierTest {
    @ParameterizedTest
    @CsvSource({
        "주문한 상품 배송은 언제 오나요, DELIVERY, NORMAL",
        "What size should I order, SIZE, NORMAL",
        "결제 상태를 확인하고 싶어요, ORDER, NORMAL",
        "사이즈표 보여주세요, SIZE, NORMAL",
        "반품 신청 방법이 궁금해요, EXCHANGE_RETURN, NORMAL",
        "교환은 어떻게 하나요?, EXCHANGE_RETURN, NORMAL",
        "사이즈가 맞지 않으면 교환할 수 있나요?, EXCHANGE_RETURN, NORMAL",
        "How do I request a refund, EXCHANGE_RETURN, NORMAL",
        "How do I get a refund?, EXCHANGE_RETURN, NORMAL",
        "How can\t  I request a refund?, EXCHANGE_RETURN, NORMAL",
        "반품 신청 방법 말고 환불 승인 요청, EXCHANGE_RETURN, ELEVATED",
        "교환 절차는 어떻게 되나요? 예외로 처리해 주세요, EXCHANGE_RETURN, ELEVATED",
        "반품 절차는 알고 있습니다. 이 상품을 반품하고 싶어요, EXCHANGE_RETURN, ELEVATED",
        "반품 절차를 알려주시고 환불도 부탁드려요, EXCHANGE_RETURN, ELEVATED",
        "How do I return an item? Please exchange this one., EXCHANGE_RETURN, ELEVATED",
        "'How do I return an item? Exchange this one, please.', EXCHANGE_RETURN, ELEVATED",
        "오배송일 경우 교환 신청 방법은 무엇인가요?, EXCHANGE_RETURN, NORMAL",
        "오배송일 경우 교환 신청 방법은 무엇인가요? 상품이 오배송됐어요, EXCHANGE_RETURN, URGENT",
        "교환은 어떻게 하나요? 오배송이 왔어요, EXCHANGE_RETURN, URGENT",
        "Exchange this item please, EXCHANGE_RETURN, ELEVATED",
        "Please cancel my order, ORDER, ELEVATED",
        "Can my order be canceled?, ORDER, ELEVATED",
        "Please update my shipping address, ORDER, ELEVATED",
        "맞춤 제작 조건을 변경해 주세요, ORDER, ELEVATED",
        "Please change the color of my custom-made item, ORDER, ELEVATED",
        "결제가 두 번 됐어요, ORDER, URGENT",
        "파손 방지 소재는 무엇인가요?, DELIVERY, NORMAL",
        "What packing material prevents items from being damaged?, DELIVERY, NORMAL",
        "How can I prevent the fabric from getting damaged?, DELIVERY, NORMAL",
        "How can I prevent the fabric from getting damaged? The item arrived damaged., DELIVERY, URGENT",
        "How can I prevent the item that arrived damaged from getting damaged again?, DELIVERY, URGENT",
        "상품이 파손됐어요, DELIVERY, URGENT",
        "파손 방지 포장인데 상품이 파손됐어요, DELIVERY, URGENT",
        "Wrong item received, DELIVERY, URGENT",
        "Wrong product received, DELIVERY, URGENT",
        "Wrong  product received, DELIVERY, URGENT",
        "Wrong\tproduct received, DELIVERY, URGENT",
        "상담원 연결 부탁해요, OTHER, ELEVATED",
        "I'm unhappy with the service, OTHER, ELEVATED",
        "Hello, OTHER, NORMAL"
    })
    void classifiesSyntheticInquiries(String content, InquiryClassifier.Type type, InquiryClassifier.Urgency urgency) {
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.type()).isEqualTo(type);
        assertThat(classification.urgency()).isEqualTo(urgency);
        assertThat(classification.requiresHuman()).isEqualTo(urgency != InquiryClassifier.Urgency.NORMAL);
    }

    @Test
    void keepsOrderChangePhrasesOnSeparateLines() {
        var classification = InquiryClassifier.classify("Can you update me\nMy order has not shipped.");
        assertThat(classification.type()).isEqualTo(InquiryClassifier.Type.ORDER);
        assertThat(classification.urgency()).isEqualTo(InquiryClassifier.Urgency.NORMAL);
    }
}
