package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class InquiryClassifier {
    private static final Pattern HORIZONTAL_WHITESPACE = Pattern.compile("\\h+");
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
        "승인|예외|보상|환불\\s*(?:해\\s*줘|해\\s*주|처리)|\\b(?:approv\\w*|exception|compensat\\w*|process my refund|refund me)\\b");
    private static final Pattern ORDER_CHANGE = Pattern.compile(
        "(?:주문|결제)\\s*(?:[을를]\\s*)?(?:취소|변경)"
            + "|(?:배송지|주소|맞춤\\s*제작[^.!?\\n]{0,20}?)\\s*(?:[을를]\\s*)?(?:변경|수정)"
            + "|\\b(?:cancel|change|modify|update)\\b[^.!?\\n]{0,40}\\b(?:order|payment|address|custom[- ]made)\\b"
            + "|\\b(?:order|payment|address)\\s+(?:be\\s+)?(?:cancell?ed|changed|modified|updated)\\b");
    private static final Pattern DELIVERY = Pattern.compile(
        "배송|택배|송장|파손|\\b(?:delivery|shipping|tracking|parcel|wrong (?:item|product)|damaged)\\b");
    private static final Pattern ORDER = Pattern.compile("주문|결제|\\b(?:order|payment)\\b");
    private static final Pattern SIZE = Pattern.compile("사이즈|치수|\\b(?:size|sizing|measurements)\\b");

    private InquiryClassifier() {
    }

    static Classification classify(String content) {
        String normalized = Normalizer.normalize(content, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String text = HORIZONTAL_WHITESPACE.matcher(normalized).replaceAll(" ");
        boolean orderChange = ORDER_CHANGE.matcher(text).find();
        Type type = typeOf(text, orderChange);
        if (INCIDENT.matcher(DAMAGE_PREVENTION.matcher(text).replaceAll("$1 ")).find()) {
            return new Classification(type, Urgency.URGENT);
        }
        boolean review = COMPLAINT.matcher(text).find() || orderChange || APPROVAL.matcher(text).find()
            || type == Type.EXCHANGE_RETURN && (RETURN_REQUEST.matcher(text).find() || !RETURN_GUIDANCE.matcher(text).find());
        return new Classification(type, review ? Urgency.ELEVATED : Urgency.NORMAL);
    }

    private static Type typeOf(String text, boolean orderChange) {
        if (RETURN.matcher(text).find()) {
            return Type.EXCHANGE_RETURN;
        }
        if (orderChange) {
            return Type.ORDER;
        }
        if (DELIVERY.matcher(text).find()) {
            return Type.DELIVERY;
        }
        if (SIZE.matcher(text).find()) {
            return Type.SIZE;
        }
        return ORDER.matcher(text).find() ? Type.ORDER : Type.OTHER;
    }

    enum Type {
        ORDER, DELIVERY, EXCHANGE_RETURN, SIZE, OTHER
    }

    enum Urgency {
        NORMAL, ELEVATED, URGENT
    }

    record Classification(Type type, Urgency urgency) {
        boolean requiresHuman() {
            return urgency != Urgency.NORMAL;
        }
    }
}
