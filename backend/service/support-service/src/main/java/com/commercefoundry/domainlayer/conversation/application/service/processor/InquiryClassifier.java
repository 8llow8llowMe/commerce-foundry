package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class InquiryClassifier {
    private static final Pattern INCIDENT = Pattern.compile(
        "오배송(?!\\s*(?:일\\s*(?:경우|때)|이라면|이면))|파손(?!\\s*(?:방지|예방))|분쟁|결제\\s*도용|이중\\s*결제|무단\\s*결제"
            + "|결제[가는를]?\\s*(?:두|2)\\s*번\\s*(?:됐|된|돼|청구됐)"
            + "|\\b(?:wrong (?:item|product)|damaged|broken|dispute|unauthori[sz]ed charge|charged twice)\\b");
    private static final Pattern DAMAGE_PREVENTION = Pattern.compile(
        "(\\bprevent(?:s|ing)?\\s+[^.!?\\n]{1,40}?\\s+from\\s+(?:being|getting)\\s+)(?:damaged|broken)\\b");
    private static final Pattern COMPLAINT = Pattern.compile(
        "불만|항의|상담원|담당자\\s*연결|\\b(?:complaint|unhappy with the service|(?:human|live) agent|speak to (?:a person|an agent))\\b");
    private static final Pattern RETURN = Pattern.compile("교환|반품|환불|\\b(?:exchange|returns?|refund)\\b");
    private static final Pattern RETURN_GUIDANCE = Pattern.compile(
        "(?:교환|반품|환불)\\s*(?:[은는을를]\\s*)?(?:(?:(?:신청|접수)\\s*)?(?:방법|절차)|어떻게|(?:할|받을)\\s*수\\s*있)"
            + "|어떻게\\s*(?:교환|반품|환불)"
            + "|\\bhow (?:do i|can i|to) (?:request|apply for|return|exchange|get (?:a |my )?refund)\\b");
    private static final Pattern RETURN_REQUEST = Pattern.compile(
        "(?:교환|반품|환불)\\s*(?:[을를도]\\s*)?(?:하고\\s*싶|해\\s*(?:줘|주)|부탁)"
            + "|\\b(?:please|i (?:want|would like) to)\\s+(?:return|exchange|refund)\\b"
            + "|(?:^|[.!?])\\s*(?:return|exchange|refund)\\s+(?:this|that|it|my|the)\\b");
    private static final Pattern APPROVAL = Pattern.compile(
        "승인|예외|보상|\\b(?:approv\\w*|exception|compensat\\w*)\\b");
    private static final Pattern REFUND_DEMAND = Pattern.compile("환불\\s*(?:해\\s*줘|해\\s*주|처리)|\\b(?:process my refund|refund me)\\b");
    // 금전 약속 요구(#471) — 배상 · 위자료 · 법적 조치 · 소비자원 신고 · 금액을 특정한 지급 요구 · 쿠폰/적립금 지급 요구.
    // '보상' · compensat* 는 APPROVAL 이 이미 잡는다(보상 판매 같은 단순 문의도 그대로 ELEVATED). 여기에는 APPROVAL 에 없는 표현만 둔다.
    private static final String KO_AMOUNT = "(?:\\d[\\d,]*+(?:\\.\\d+)? ?(?:만|천)? ?원|[일이삼사오육칠팔구십백천]++ ?만 ?원|(?<![가-힣])만 ?원)";
    // 쿠폰 · 적립금 요구는 명령형 · 요구 선언만 본다. '주시나요' · '요청은 어디서' 같은 질문과 의문 어미('나요' · '까요' · '?')가 붙은 문장은 요구가 아니다
    private static final String KO_IMPERATIVE = "(?:주세요|줘|주십시오|주시기 ?바랍|달라)";
    private static final String KO_DEMAND = "(?:(?:(?:지급|발급|적립) ?해 ?|보내 ?|넣어 ?|챙겨 ?)?" + KO_IMPERATIVE
        + "|(?:지급|발급|적립) ?(?:바랍|부탁|하(?:세요|십시오))|(?:지급 ?|발급 ?)?(?:요구|요청) ?(?:합니다|드립니다|드려요|해요|할게요|하겠습니다)|내놔)"
        + "(?! ?(?:요 ?)?(?:나요|까요|\\?))";
    // 'Do you send me coupons by email?' 같은 사실 질문은 요구가 아니다
    private static final String EN_NOT_QUESTION = "(?<!\\b(?:do|does|did) (?:you|they|we|it) )";
    private static final String EN_AMOUNT = "(?:\\$ ?\\d[\\d,]*+(?:\\.\\d{1,2})?|\\d[\\d,]*+(?:\\.\\d{1,2})? ?(?:dollars?|usd|krw|won)\\b)";
    private static final Pattern MONETARY_CLAIM = Pattern.compile(
        "(?<!택)배상(?![자품])|위자료|소송|고소 ?(?:장|하겠|할 ?(?:거|게|겁|것|예정|생각))|법적 ?(?:조치|대응|절차)|변호사"
            + "|(?:한국 ?)?소비자원|소비자 ?보호원|공정 ?(?:거래 ?)?위(?:원회)? ?(?:에 ?)?(?:신고|민원)"
            + "|" + KO_AMOUNT + " ?(?:[을를] ?|정도 ?|만큼 ?)?(?:환급 ?해|돌려 ?(?:줘|주|받)|물어 ?(?:줘|주|내)|지급 ?해|변상|보전)"
            + "|(?:쿠폰|적립금|포인트|마일리지) ?(?:[을를]|으로|로)? ?(?:좀 ?)?" + KO_DEMAND
            + "|\\b(?:lawsuit|lawyer|attorney|legal action|small claims|chargeback|better business bureau|bbb|consumer (?:protection|agency|council|affairs))\\b"
            + "|\\b(?:sue|suing) (?:you|your|the|this|them)\\b|\\btake (?:you|this|it|them) to court\\b"
            // 'Who pays for damages during shipping?' 같은 책임 질문은 빼고, 지급 요구 문맥(you must pay me · pay me · I demand)만 본다
            + "|\\b(?:you (?:should|must|need to|have to|will|are going to) pay|pay (?:me|us)|i (?:want|demand|expect) you to pay"
            + "|i (?:want|demand|expect))(?: me| us)? (?:for )?(?:my |our |the )?(?:punitive |compensatory )?damages\\b"
            + "|\\bpay (?:for )?(?:my|our) damages\\b|\\b(?:claim|seek|sue)\\w* (?:for )?(?:punitive |compensatory )?damages\\b"
            + "|\\b(?:punitive|compensatory) damages\\b"
            + "|" + EN_NOT_QUESTION + "\\b(?:give|send|issue|owe|pay|reimburse|credit) (?:me|us) (?:back )?(?:a |an |some )?"
            + "(?:" + EN_AMOUNT + "|coupons?\\b|vouchers?\\b|store credit|points\\b)"
            + "|(?<!\\b(?:do|did|can|could|should|would|will) )\\bi (?:want|demand|expect|deserve|need) (?:a |an |some )?"
            + "(?:" + EN_AMOUNT + " ?)?(?:coupons?|vouchers?|store credit|points|reimbursement)\\b");
    private static final Pattern ORDER_CHANGE = Pattern.compile(
        "(?:주문|결제)\\s*(?:[을를]\\s*)?(?:취소|변경)"
            + "|(?:배송지|주소|맞춤\\s*제작[^.!?\\n]{0,20}?)\\s*(?:[을를]\\s*)?(?:변경|수정)"
            + "|\\b(?:cancel|change|modify|update)\\b[^.!?\\n]{0,40}\\b(?:order|payment|address|custom[- ]made)\\b"
            + "|\\b(?:order|payment|address)\\s+(?:be\\s+)?(?:cancell?ed|changed|modified|updated)\\b");
    private static final Pattern DELIVERY = Pattern.compile(
        "배송|택배|송장|파손|\\b(?:delivery|shipping|tracking|parcel|wrong (?:item|product)|damaged)\\b");
    private static final Pattern ORDER = Pattern.compile("주문|결제|\\b(?:order|payment)\\b");
    private static final Pattern SIZE = Pattern.compile("사이즈|치수|\\b(?:size|sizing|measurements)\\b");

    private static final String MASKED_SECRET = MessageContentPolicy.SECRET.toLowerCase(Locale.ROOT);

    private InquiryClassifier() {
    }

    /**
     * 저장 · 마스킹 전 원문에 민감 정보가 있는지(#471). 저장 본문은 PiiMasker 가 숫자를 자리표시로 바꿔 주문번호와 구분할 수 없으므로 원문에서 판정하고,
     * 결과는 분류(참 · 거짓)만 넘긴다 — 원문 · 일치 구간은 반환 · 저장 · 로그하지 않는다.
     */
    static boolean containsSensitiveData(String raw) {
        return SensitiveContentDetector.contains(normalize(raw));
    }

    /** 저장 본문 분류. 값을 가린 비밀번호 · 계좌({@link MessageContentPolicy#SECRET})도 가리기 전과 같이 사람 검토로 본다. */
    static Classification classify(String content) {
        String text = normalize(content);
        boolean orderChange = ORDER_CHANGE.matcher(text).find();
        InquiryCategory category = categoryOf(text, orderChange);
        return new Classification(category, detailOf(text, category, orderChange));
    }

    /**
     * 저장 본문 분류에 원문의 민감 정보 판정({@link #containsSensitiveData})을 더한 것. 이관 판정과 대화에 남기는 분류(#222)가 함께 쓴다.
     * 원문에서만 드러난 민감 정보도 저장 본문의 {@code [SECRET]} 과 같은 순위다 — 사고만 앞선다.
     */
    static Classification classify(String content, boolean sensitive) {
        Classification stored = classify(content);
        return sensitive && stored.detail() != HandoffReasonDetail.INCIDENT
            ? new Classification(stored.category(), HandoffReasonDetail.SENSITIVE_INFO) : stored;
    }

    /** 사람 검토가 필요한 까닭 하나. 여러 개에 해당하면 {@link HandoffReasonDetail} 선언 순서로 앞선 것이고, 자동 답변으로 충분하면 null 이다. */
    private static HandoffReasonDetail detailOf(String text, InquiryCategory category, boolean orderChange) {
        if (INCIDENT.matcher(DAMAGE_PREVENTION.matcher(text).replaceAll("$1 ")).find()) {
            return HandoffReasonDetail.INCIDENT;
        }
        if (SensitiveContentDetector.contains(text) || text.contains(MASKED_SECRET)) {
            return HandoffReasonDetail.SENSITIVE_INFO;
        }
        if (MONETARY_CLAIM.matcher(text).find()) {
            return HandoffReasonDetail.MONETARY;
        }
        if (APPROVAL.matcher(text).find()) {
            return HandoffReasonDetail.APPROVAL;
        }
        if (orderChange) {
            return HandoffReasonDetail.ORDER_CHANGE;
        }
        if (REFUND_DEMAND.matcher(text).find()
            || category == InquiryCategory.EXCHANGE_RETURN && (RETURN_REQUEST.matcher(text).find() || !RETURN_GUIDANCE.matcher(text).find())) {
            return HandoffReasonDetail.RETURN_EXCHANGE;
        }
        return COMPLAINT.matcher(text).find() ? HandoffReasonDetail.COMPLAINT : null;
    }

    private static String normalize(String content) {
        return NormalizedInquiryText.of(Normalizer.normalize(content, Normalizer.Form.NFKC)).text();
    }

    private static InquiryCategory categoryOf(String text, boolean orderChange) {
        if (RETURN.matcher(text).find()) {
            return InquiryCategory.EXCHANGE_RETURN;
        }
        if (orderChange) {
            return InquiryCategory.ORDER;
        }
        if (DELIVERY.matcher(text).find()) {
            return InquiryCategory.DELIVERY;
        }
        if (SIZE.matcher(text).find()) {
            return InquiryCategory.SIZE;
        }
        return ORDER.matcher(text).find() ? InquiryCategory.ORDER : InquiryCategory.OTHER;
    }

    /** {@code detail} 은 사람 검토가 필요한 까닭이고, 자동 답변으로 충분하면(NORMAL) null 이다. 긴급도는 여기서만 정한다. */
    record Classification(InquiryCategory category, HandoffReasonDetail detail) {
        InquiryUrgency urgency() {
            if (detail == null) {
                return InquiryUrgency.NORMAL;
            }
            return detail == HandoffReasonDetail.INCIDENT ? InquiryUrgency.URGENT : InquiryUrgency.ELEVATED;
        }

        boolean requiresHuman() {
            return detail != null;
        }
    }
}
