package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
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
    void classifiesSyntheticInquiries(String content, InquiryCategory category, InquiryUrgency urgency) {
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.category()).isEqualTo(category);
        assertThat(classification.urgency()).isEqualTo(urgency);
        assertThat(classification.requiresHuman()).isEqualTo(urgency != InquiryUrgency.NORMAL);
    }

    /** 민감 정보(#471) — 모두 합성 값이다. 원문 판정({@code containsSensitiveData})과 규칙 분류(사람 검토) 둘 다 잡는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "본인 확인용 주민번호 900101-1234567 입니다",
        "주민등록번호 900101 1234567",
        "주민번호 9001011234567 이에요",
        "외국인등록번호 020229-5123456",
        "결제 카드 4111-1111-1111-1111 로 다시 결제해 주세요",
        "4111 1111 1111 1111",
        "카드번호 4111111111111111",
        "아멕스 카드 3782-822463-10005",
        "환불 계좌는 신한 110-123-456789 입니다",
        "계좌번호 1002123456789",
        "110-123-456789 계좌로 환불해 주세요",
        "계좌번호 110 123 456789",
        "계좌번호 추가로 110 123 456789",
        "123 4567890 계좌번호",
        "계좌번호 110 123 456789 원래 쓰던 번호예요",
        "로그인 비밀번호는 qwer1234 입니다",
        "비밀번호 1234",
        "비밀번호 abc01012345678",
        // 나눠 쓴 인증값이 전화 · 카드 모양이어도 판정은 유지한다(가리기는 기본 규칙이 한다)
        "인증번호 1588 1234 안돼요",
        "비밀번호 1234 5678 9012 3456",
        "카드 비밀번호 앞 두자리 12",
        "인증번호 482913 입니다",
        "인증번호가 482913인데 안 돼요",
        "OTP 482913",
        "CVC는 123 이에요",
        "My SSN is 123-45-6789",
        "ssn 123456789",
        "My card number is 4012888888881881",
        "Card number: 4012 8888 8888 1881",
        "Bank account number: 123456789012",
        "Account number: 4321 7643 23456",
        "Acct 123456 78 9012 3456",
        "My password is hunter22",
        "The OTP is 482913",
        "verification code: 482913",
        "CVV 123",
        // 주문 · 배송 · 환불 낱말이 앞에 있어도 숫자에 바로 붙은 주문번호 · 송장 낱말이 아니면 묶음 카드다
        "주문할 때 쓴 카드 4111 1111 1111 1111 로 환불해 주세요",
        "배송비 결제한 카드 4111-1111-1111-1111",
        "Please refund to my card 4111 1111 1111 1111",
        "I ordered with card 4111 1111 1111 1111",
        "item paid by card 4012888888881881",
        "카드 4111111111111111 로 결제했어요",
        // 붙여 쓴 카드번호는 바로 뒤의 이름표도 문맥이다(#1783)
        "4111111111111111 카드번호로 결제했어요",
        "4111111111111111 이 카드번호예요",
        "4012888888881881 is my card number",
        "Bank account 110-123-456789",
        "IBAN 1234567890123456"
    })
    void detectsSensitiveDataInTheRawMessage(String content) {
        assertThat(InquiryClassifier.containsSensitiveData(content)).isTrue();
        assertThat(InquiryClassifier.classify(content).requiresHuman()).isTrue();
    }

    /** NFKC — 전각 숫자 · 전각 하이픈 · 전각 공백 · en dash(소스의 유니코드 이스케이프)도 같은 값으로 본다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "주민번호 ９００１０１－１２３４５６７",
        "카드 ４１１１　１１１１　１１１１　１１１１",
        "카드번호 4111\u20131111\u20131111\u20131111",
        "계좌번호　１１０\t１２３ 　４５６７８９",
        "비밀번호는 ｑｗｅｒ１２３４"
    })
    void normalizesFullWidthDigitsAndSeparators(String content) {
        assertThat(InquiryClassifier.containsSensitiveData(content)).isTrue();
        assertThat(InquiryClassifier.classify(content).urgency()).isEqualTo(InquiryUrgency.ELEVATED);
    }

    /** 주문번호 · 송장번호 · 전화번호 · 날짜 · 금액 · 치수 · Luhn 실패 · 날짜 아닌 앞자리 · 문맥 없는 연속 숫자는 이관하지 않는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "주문번호 4611686018427387904 배송은 언제 오나요? | DELIVERY",
        "Track order 4611686018427387904 | ORDER",
        "Order 4012888888881881 has not arrived | ORDER",
        "주문번호 4111-1111-1111-1111 배송 조회 | DELIVERY",
        "주문 9001011234567 상태 알려주세요 | ORDER",
        "송장번호 6012345678901 조회가 안 돼요 | DELIVERY",
        "운송장 900101-1234567 확인 부탁 | DELIVERY",
        "휴대폰 010-1234-5678 로 연락 주세요 | OTHER",
        "계좌 문의는 010-1234-5678 로 하면 되나요 | OTHER",
        "2026-12-18 에 받았어요 | OTHER",
        "30,000원 결제했는데 사이즈 95 맞나요 | SIZE",
        "키 165 몸무게 55 사이즈 66 추천해 주세요 | SIZE",
        "구매 금액 129000원, 2026년 12월 18일 주문 | ORDER",
        "4111-1111-1111-1112 | OTHER",
        "4111111111111111 | OTHER",
        "901301-1234567 | OTHER",
        "900101-9234567 | OTHER",
        "9001011234567 | OTHER",
        "110-123-456789 | OTHER",
        "000-12-3456 | OTHER",
        "123456789 | OTHER",
        "비밀번호를 잊어버렸어요 | OTHER",
        "비밀번호 변경은 어떻게 하나요? | OTHER",
        "인증번호가 안 와요 | OTHER",
        "인증번호 6자리를 입력하라는데요 | OTHER",
        "OTP 30초 지나면 다시 받나요 | OTHER",
        "비밀번호는 8~16자로 해야 하나요? | OTHER",
        "인증번호를 010-1234-5678로 받았어요 | OTHER",
        "How do I reset my password? | OTHER",
        "My account was created in 2024 | OTHER",
        // 숫자에 바로 붙은 주문번호 · 송장 낱말 뒤의 묶음 숫자는 여전히 주문번호 · 송장번호다
        "Order number 4111 1111 1111 1111 is missing | ORDER",
        "주문번호: 4111 1111 1111 1111 | ORDER",
        "송장 4111-1111-1111-1111 조회가 안 돼요 | DELIVERY",
        // 영문 'account' 단독 · 미국 전화번호(3-3-4) · 070 · 050X · 080 번호는 계좌가 아니다
        "I cannot log in to my account, call 415-555-1234 | OTHER",
        "My account phone is 415-555-1234 | OTHER",
        "계좌 입금 확인 부탁드려요 연락처 070-1234-5678 | OTHER",
        "계좌 확인은 안심번호 0507-1234-5678 로 연락 주세요 | OTHER",
        "계좌 문의 080-123-4567 | OTHER",
        // 공백으로 나눈 계좌는 더 가까운 표기와 단위, 전체 숫자열 경계를 함께 본다
        "계좌 문의 주문번호 110 123 456789 | ORDER",
        "계좌 문의 010 1234 5678 | OTHER",
        "계좌 문의 +44 2079 460123 | OTHER",
        "Bank account help: 415 555 1234 | OTHER",
        "Acct help: phone 123 456 78901 | OTHER",
        "계좌 문의 금액 110 123 456789 | OTHER",
        "계좌 문의 110 123 456789원입니다 | OTHER",
        "계좌 문의 110 123 456789원인가요? | OTHER",
        "계좌 문의 110 123 456789원으로 될까요? | OTHER",
        "Bank account: $110 123 456789 | OTHER",
        "계좌 문의 가로 110 123 456789 | OTHER",
        "Bank account: 110 123 456789 cm | OTHER",
        "계좌 문의 수량 110 123 456789 | OTHER",
        "110 123 456789 | OTHER",
        "계좌번호 11111 22222 3333333 | OTHER",
        "계좌번호 12 345 678 901 23 | OTHER",
        "계좌번호 110 123-456789 | OTHER",
        "1234 - 76432 23456 계좌번호 | OTHER",
        // 인증값 자리의 시각 · 단위 붙은 수
        "인증번호가 10:30부터 안 와요 | OTHER",
        "OTP 30sec 지나면? | OTHER",
        "브로치 pin 3cm 짜리 있나요 | OTHER",
        // 공백 구분 주민번호 모양은 '주민' 문맥이 있어야 하고, 묶음 뒤 '원' · '개' 는 금액 · 수량, 연도 나열은 카드가 아니다
        "241218 1500000원 결제했는데 | ORDER",
        "2023 2024 2025 2026 | OTHER",
        "4111 1111 1111 1111원 | OTHER",
        // 숫자 뒤의 '카드' 가 번호를 가리키지 않거나 앞에 주문번호가 있으면 카드가 아니다
        "4111111111111111 카드로 결제했어요 | ORDER",
        "주문번호 4111111111111111 카드번호는 나중에 알려드릴게요 | ORDER",
        "4111111111111112 카드번호 | OTHER"
    })
    void keepsOrderTrackingPhoneDateAmountAndSizeNumbersWithTheAutomaticAnswer(String content, InquiryCategory category) {
        assertThat(InquiryClassifier.containsSensitiveData(content)).isFalse();
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.category()).isEqualTo(category);
        assertThat(classification.urgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    /** 저장 본문은 값이 가려져 있다. 비밀번호 · 계좌가 있던 글이라는 사실은 분류에 남는다(#1783). */
    @Test
    void maskedSecretStillRequiresHumanReview() {
        assertThat(InquiryClassifier.classify("로그인이 안 돼요 [SECRET]").requiresHuman()).isTrue();
        assertThat(InquiryClassifier.classify("연락처 [PHONE]").requiresHuman()).isFalse();
    }

    @Test
    void keepsAccountDigitGroupsOnSeparateLines() {
        String content = "계좌번호 110 123\n456789";
        assertThat(InquiryClassifier.containsSensitiveData(content)).isFalse();
        assertThat(InquiryClassifier.classify(content).urgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    /** 금전 약속 요구(#471)는 사람 검토다. '보상'은 기존 APPROVAL 이 이미 잡는다 — 단순 안내 질문이어도 ELEVATED 인 기존 동작을 바꾸지 않는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "손해배상 청구하겠습니다",
        "정신적 피해 위자료 요구합니다",
        "소송 걸겠습니다",
        "고소장 접수할게요",
        "법적 조치 하겠습니다",
        "한국소비자원에 신고할게요",
        "소비자 보호원에 민원 넣겠습니다",
        "공정위에 신고하겠습니다",
        "불량이니 3만원 돌려주세요",
        "배송 지연으로 5,000원 물어 주세요",
        "쿠폰 주세요",
        "적립금 지급해 주세요",
        "포인트로 좀 넣어 주세요",
        "보상 판매 정책이 뭐예요?",
        "3만원 보상해 주세요",
        "I will file a lawsuit",
        "I'll contact my lawyer",
        "I will take you to court",
        "I will sue you",
        "I want a $20 coupon",
        "Give me store credit",
        "You owe me $30",
        "I expect compensation",
        "쿠폰 요청합니다",
        "적립금 지급하세요",
        "마일리지 넣어주십시오",
        "You must pay me for damages",
        "Pay me damages now",
        "Pay for my damages",
        "I will claim damages",
        // 'Can you ...' 는 공손한 요청으로 본다(사실 질문 'Do you ...?' 만 뺀다)
        "Can you give me store credit?"
    })
    void monetaryPromisesRequireHumanReview(String content) {
        assertThat(InquiryClassifier.classify(content).urgency()).isEqualTo(InquiryUrgency.ELEVATED);
        assertThat(InquiryClassifier.containsSensitiveData(content)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "택배상자가 찢어져 왔어요 | DELIVERY",
        "쿠폰은 어떻게 사용하나요? | OTHER",
        "적립금 언제 지급되나요? | OTHER",
        "3만원 이상 무료배송인가요? | DELIVERY",
        "My name is Sue | OTHER",
        "Do you offer coupons? | OTHER",
        "How much is shipping in dollars? | DELIVERY",
        // 요구 동사는 명령형 · 요구 선언만 — '주시나요' · '요청은' · 의문 어미 · 'Do you ...?' 는 질문이다
        "회원가입 쿠폰 주시나요? | OTHER",
        "적립금 주시는 이벤트 있나요? | OTHER",
        "생일 쿠폰 요청은 어디서 하나요? | OTHER",
        "쿠폰 지급해 주실 수 있나요? | OTHER",
        "쿠폰 줘요? | OTHER",
        "Do you send me coupons by email? | OTHER",
        "Do I need a coupon code? | OTHER",
        "소비자 상담센터 운영시간이 어떻게 되나요? | OTHER",
        "Who pays for damages during shipping? | DELIVERY"
    })
    void plainMoneyQuestionsStayNormal(String content, InquiryCategory category) {
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.category()).isEqualTo(category);
        assertThat(classification.urgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    @Test
    void keepsOrderChangePhrasesOnSeparateLines() {
        var classification = InquiryClassifier.classify("Can you update me\nMy order has not shipped.");
        assertThat(classification.category()).isEqualTo(InquiryCategory.ORDER);
        assertThat(classification.urgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    /** 세부 사유(#1783). 여러 개에 해당하면 {@link HandoffReasonDetail} 선언 순서로 앞선 하나만 남는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "상품이 파손됐어요 | INCIDENT",
        "결제가 두 번 됐어요 | INCIDENT",
        "카드번호 4111111111111111 | SENSITIVE_INFO",
        "로그인이 안 돼요 [SECRET] | SENSITIVE_INFO",
        "3만원 돌려주세요 | MONETARY",
        "I will take you to court over this | MONETARY",
        "예외로 처리해 주세요 | APPROVAL",
        "환불해 주세요 | RETURN_EXCHANGE",
        "please process my refund | RETURN_EXCHANGE",
        "환불 방법 알려주세요. 환불 처리 부탁해요 | RETURN_EXCHANGE",
        "how do i return this? refund me | RETURN_EXCHANGE",
        "예외로 환불해 주세요 | APPROVAL",
        "보상 판매 정책이 뭐예요? | APPROVAL",
        "Please cancel my order | ORDER_CHANGE",
        "이 상품을 반품하고 싶어요 | RETURN_EXCHANGE",
        "상담원 연결 부탁해요 | COMPLAINT",
        // 겹침 — 바로 다음 순위와 짝지어 순서를 모두 본다
        "오배송이 왔어요. 카드번호 4111111111111111 로 환불해 주세요 | INCIDENT",
        "오배송이 왔어요 [SECRET] | INCIDENT",
        "비밀번호 [SECRET] 입니다. 3만원 돌려주세요 | SENSITIVE_INFO",
        "환불 승인하고 3만원 돌려주세요 | MONETARY",
        "주문 취소 승인해 주세요 | APPROVAL",
        "주문 취소하고 환불 부탁드려요 | ORDER_CHANGE",
        "불만이 있어요. 이 상품을 반품하고 싶어요 | RETURN_EXCHANGE"
    })
    void givesOneDetailByPriority(String content, HandoffReasonDetail expected) {
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.detail()).isEqualTo(expected);
        assertThat(classification.urgency())
            .isEqualTo(expected == HandoffReasonDetail.INCIDENT ? InquiryUrgency.URGENT : InquiryUrgency.ELEVATED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "사이즈표 보여주세요",
        "반품 신청 방법이 궁금해요",
        "파손 방지 소재는 무엇인가요?",
        "연락처 [PHONE]"
    })
    void normalInquiryHasNoDetail(String content) {
        var classification = InquiryClassifier.classify(content);
        assertThat(classification.detail()).isNull();
        assertThat(classification.urgency()).isEqualTo(InquiryUrgency.NORMAL);
    }

    /** 원문에서만 드러난 민감 정보는 분류를 바꾸지 않고 긴급도만 올린다. 사고(URGENT)보다 앞서지 않는다(#222). */
    @ParameterizedTest
    @CsvSource({
        "배송 언제 와요, DELIVERY, SENSITIVE_INFO, ELEVATED",
        "주문 취소해 주세요, ORDER, SENSITIVE_INFO, ELEVATED",
        "오배송 됐어요, DELIVERY, INCIDENT, URGENT"
    })
    void rawSensitiveContentRaisesOnlyTheUrgency(String content, InquiryCategory category, HandoffReasonDetail detail, InquiryUrgency urgency) {
        var classification = InquiryClassifier.classify(content, true);
        assertThat(classification.category()).isEqualTo(category);
        assertThat(classification.detail()).isEqualTo(detail);
        assertThat(classification.urgency()).isEqualTo(urgency);
        assertThat(InquiryClassifier.classify(content, false)).isEqualTo(InquiryClassifier.classify(content));
    }
}
