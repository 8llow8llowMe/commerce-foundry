package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 고객이 보낸 민감 정보(주민등록번호 · SSN · 카드번호 · 계좌번호 · 비밀번호/인증번호/OTP/CVC 원문)가 있는지만 판정한다(#471). 원문 · 일치 구간은 반환 · 저장 · 로그하지 않는다.
 *
 * <p>입력은 {@link InquiryClassifier} 가 정규화한 텍스트(NFKC · 소문자 · 가로 공백 한 칸)다. 오탐이 상담원 큐를 채우므로 형식만으로 잡지 않고 검증을 겹친다.
 * <ul>
 *   <li>주민등록번호: 앞 6자리가 실제 날짜(YYMMDD)이고 7번째가 1~8. 하이픈 구분은 그대로, 공백 구분 · 붙여 쓴 13자리는 '주민' 문맥이 있어야 한다</li>
 *   <li>SSN: 같은 하이픈 구분자의 3-2-4, 지역 000 · 666 · 9xx · 그룹 00 · 일련 0000 제외. 붙여 쓴 9자리는 'ssn' 문맥이 있어야 한다</li>
 *   <li>카드: 13~19자리 Luhn 통과 + (4자리 묶음 · 4-6-5 표기 또는 '카드' 문맥). 묶음 표기는 주문번호 · 송장 낱말이 숫자에 바로 붙을 때만 뺀다.
 *       연도만 나열한 묶음('2023 2024 2025 2026')은 '카드' 문맥이 있어야 한다</li>
 *   <li>계좌: '계좌' · '예금주' · 'bank account' · 'account number' · 'acct' · 'iban' 문맥 + 숫자 10~16자리(하이픈 또는 가로 공백 허용).
 *       전화번호 · NANP(3-3-4) 모양 제외. 공백으로 나눈 형태는 전화 · 금액 · 치수 · 수량 표기가 더 가까운 경우도 제외</li>
 *   <li>비밀번호 · 인증번호 · OTP · CVC · PIN: 낱말 바로 뒤(조사 · ':' · 'is' 허용)의 숫자 포함 값. '6자리' · '3분' · '30sec' · '3cm' 같은 단위 표현,
 *       '10:30' 같은 시각과 전화번호는 제외</li>
 * </ul>
 * 묶음 카드 · 주민번호 뒤에 '원' · '개' 가 붙으면 금액 · 수량으로 본다. 그 밖에는 숫자 앞 가까운 곳에 주문 · 송장 · 배송 문맥이 자기 문맥보다 가까이 있으면
 * 주문번호 · 송장번호로 보고 잡지 않는다.
 */
final class SensitiveContentDetector {
    private static final String DASH = "[-\\u2010-\\u2015\\u2212]";
    private static final String SEP = "(?:" + DASH + "| )";
    private static final String START = "(?<!\\d" + DASH + "?)";
    private static final String END = "(?!" + DASH + "?\\d)";
    private static final int CONTEXT_BEFORE = 20;
    private static final int CONTEXT_AFTER = 12;

    private static final Pattern RRN = Pattern.compile(START + "(\\d{6})(" + SEP + "?)([1-8]\\d{6})" + END);
    // 공백 구분 3-2-4 는 치수 · 연도 나열과 겹쳐 하이픈만 본다
    private static final Pattern SSN = Pattern.compile(START + "(\\d{3})(" + DASH + ")(\\d{2})\\2(\\d{4})" + END);
    private static final Pattern SSN_CONTIGUOUS = Pattern.compile("(?<!\\d)\\d{9}(?!\\d)");
    private static final Pattern CARD_GROUPED = Pattern.compile(
        START + "(?:\\d{4}(?:" + SEP + "\\d{4}){2,3}(?:" + SEP + "\\d{1,3})?|\\d{4}" + SEP + "\\d{6}" + SEP + "\\d{4,5})" + END);
    private static final Pattern CARD_CONTIGUOUS = Pattern.compile("(?<!\\d)\\d{13,19}(?!\\d)");
    private static final Pattern YEAR_LIST = Pattern.compile("(?:(?:19|20)\\d{2}" + SEP + ")+(?:19|20)\\d{2}");
    private static final Pattern ACCOUNT = Pattern.compile(START + "(?:\\d{2,6}(?:" + DASH + "\\d{1,8}){1,3}|\\d{10,16})" + END);
    // 공백 형태만 추가하며, 더 길거나 하이픈이 섞인 숫자열을 잘라 계좌로 보지 않는다.
    private static final String ACCOUNT_NUMERIC_JOIN = "(?: ?" + DASH + " ?| )";
    private static final Pattern SPACED_ACCOUNT = Pattern.compile(
        "(?<!\\d" + ACCOUNT_NUMERIC_JOIN + "?)\\d{2,6}(?: \\d{1,8}){1,3}(?!" + ACCOUNT_NUMERIC_JOIN + "?\\d)");
    // 미국 전화번호 모양(3-3-4). 계좌 후보에서 뺀다
    private static final Pattern NANP_PHONE = Pattern.compile("\\d{3}" + SEP + "\\d{3}" + SEP + "\\d{4}");
    private static final Pattern CREDENTIAL = Pattern.compile(
        "(?:비밀\\s?번호|비번|패스\\s?워드|암호|인증\\s?(?:번호|코드)|보안\\s?(?:코드|번호)|핀\\s?번호"
            + "|\\b(?:otp|cvc2?|cvv2?|pin|password|passcode|passwd|verification code|security code|auth(?:entication)? code"
            + "|one[- ]time (?:password|passcode|code|pin))\\b)"
            + "(?: ?(?:번호|코드|number|code))?(?: ?앞 ?(?:두|2) ?자리| ?앞자리)?"
            + " ?(?:[은는이가을를]|으로|로|이요|요|is|was|:|=)? ?[:=]? ?[\"'“‘]?"
            + "([0-9a-z!#$%&*+./:;<=>?@^_~-]{2,64})");
    // 값 바로 뒤의 단위(region 으로 값 끝부터 본다)
    private static final Pattern UNIT_AFTER = Pattern.compile(
        " ?(?:분|초|자리|번|회|시간|일|개|원|글자|자|달러|min|sec|second|digit|time|hour|day|char|attempt|tries|try)");
    // 값 자체가 단위 붙은 수('30sec' · '3cm')이거나 시각('10:30')이면 인증값이 아니다
    private static final Pattern MEASURE_VALUE = Pattern.compile("\\d+(?:\\.\\d+)?(?:min|mins|sec|secs|s|ms|h|hr|hrs|cm|mm|m|kg|g)");
    private static final Pattern CLOCK_VALUE = Pattern.compile("\\d{1,2}:\\d{2}(?::\\d{2})?");
    // 묶음 카드 · 주민번호 바로 뒤의 금액 · 수량 단위
    private static final Pattern COUNT_AFTER = Pattern.compile(" ?(?:원|개)");

    private static final Pattern PHONE = Pattern.compile(
        "01[016789]\\d{7,8}|0[2-6]\\d{7,9}|070\\d{7,8}|050\\d{8,9}|080\\d{7,8}|82\\d{9,10}|1[5-9]\\d{6}");

    private static final Pattern RRN_CONTEXT = Pattern.compile("주민|외국인 ?등록|\\brrn\\b|resident registration");
    private static final Pattern SSN_CONTEXT = Pattern.compile("\\bssn\\b|social security");
    private static final Pattern CARD_CONTEXT = Pattern.compile(
        "카드(?: ?(?:번호|넘버|[은는:])| )|\\bcard(?: ?(?:number|num|no\\b|#|:|is)| )|\\bvisa\\b|master ?card|\\bamex\\b|american express");
    // 영문 'account' 단독은 로그인 계정 · 연락처 문맥과 겹쳐 계좌로 보지 않는다
    private static final Pattern ACCOUNT_CONTEXT = Pattern.compile(
        "계좌|예금주|\\bbank account\\b|\\baccount ?(?:number|num|no\\b|#)|\\bacct\\b|\\biban\\b");
    private static final Pattern SPACED_ACCOUNT_OTHER_LABEL = Pattern.compile(
        "연락처|전화|휴대폰|핸드폰|금액|치수|사이즈|높이|길이|너비|수량|개수"
            + "|(?<![가-힣])(?:가로|세로)[는가를도]?(?![가-힣])"
            + "|\\b(?:phone|telephone|mobile|contact number|amount|price|total|dimensions?|measurements?|size|width|height|length|quantity|qty)\\b"
            + "|(?:[+$₩€£¥]|\\b(?:usd|krw|eur|gbp|jpy)) ?\\z");
    private static final Pattern SPACED_ACCOUNT_UNIT_AFTER = Pattern.compile(
        " ?(?:(?:[만천] ?원|원|달러|개|센티미터|밀리미터)(?:입니다|이에요|예요|이요|인가요|입니까|인지|으로|[은는이가을를로도에])?(?![\\p{L}\\p{N}])"
            + "|(?:usd|krw|won|dollars?|pieces?|pcs|mm|cm|m|inches?|ft)\\b)");
    private static final Pattern ORDER_CONTEXT = Pattern.compile(
        "주문|송장|운송장|등기|추적|택배|배송|상품 ?번호|품번|모델 ?번호|사업자|우편 ?번호"
            + "|\\b(?:order|tracking|invoice|waybill|shipment|parcel|reference|ref|sku|item|zip|postal)\\b");
    // 묶음 카드는 주문번호 · 송장 낱말이 숫자에 바로 붙을 때만 주문번호로 본다('주문할 때 쓴 카드 4111 …' 은 카드다)
    private static final Pattern ORDER_LABEL = Pattern.compile(
        "(?:주문|송장|등기|\\border|\\btracking|\\binvoice|\\bwaybill)(?: ?(?:번호|no\\.?|number|num|#|id))?(?: ?(?:[은는이가:]|is))? ?[:#=]? ?$");

    private SensitiveContentDetector() {
    }

    static boolean contains(String text) {
        return residentNumber(text) || socialSecurityNumber(text) || cardNumber(text) || accountNumber(text) || credential(text);
    }

    private static boolean residentNumber(String text) {
        Matcher matcher = RRN.matcher(text);
        while (matcher.find()) {
            String before = before(text, matcher.start());
            // 공백 구분('241218 1500000원')과 붙여 쓴 13자리는 날짜 · 금액 나열과 겹쳐 '주민' 문맥이 있어야 한다
            boolean hyphenated = !matcher.group(2).isEmpty() && !" ".equals(matcher.group(2));
            if (validBirthDate(matcher.group(1)) && (hyphenated || nearest(before, RRN_CONTEXT)) && !orderReference(before, RRN_CONTEXT)
                && !counted(text, matcher.end())) {
                return true;
            }
        }
        return false;
    }

    private static boolean socialSecurityNumber(String text) {
        Matcher grouped = SSN.matcher(text);
        while (grouped.find()) {
            if (validSsn(grouped.group(1) + grouped.group(3) + grouped.group(4)) && !orderReference(before(text, grouped.start()), SSN_CONTEXT)) {
                return true;
            }
        }
        Matcher contiguous = SSN_CONTIGUOUS.matcher(text);
        while (contiguous.find()) {
            String before = before(text, contiguous.start());
            if (validSsn(contiguous.group()) && nearest(before, SSN_CONTEXT) && !orderReference(before, SSN_CONTEXT)) {
                return true;
            }
        }
        return false;
    }

    private static boolean cardNumber(String text) {
        Matcher grouped = CARD_GROUPED.matcher(text);
        while (grouped.find()) {
            String before = before(text, grouped.start());
            if (cardDigits(digits(grouped.group())) && !ORDER_LABEL.matcher(before).find() && !counted(text, grouped.end())
                && (!YEAR_LIST.matcher(grouped.group()).matches() || nearest(before, CARD_CONTEXT))) {
                return true;
            }
        }
        Matcher contiguous = CARD_CONTIGUOUS.matcher(text);
        while (contiguous.find()) {
            String before = before(text, contiguous.start());
            if (cardDigits(contiguous.group()) && nearest(before, CARD_CONTEXT) && !orderReference(before, CARD_CONTEXT)) {
                return true;
            }
        }
        return false;
    }

    private static boolean accountNumber(String text) {
        return accountNumber(text, ACCOUNT, false) || accountNumber(text, SPACED_ACCOUNT, true);
    }

    private static boolean accountNumber(String text, Pattern pattern, boolean spaced) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String digits = digits(matcher.group());
            if (digits.length() < 10 || digits.length() > 16 || phone(digits) || NANP_PHONE.matcher(matcher.group()).matches()) {
                continue;
            }
            String before = before(text, matcher.start());
            if (spaced && (lastEnd(SPACED_ACCOUNT_OTHER_LABEL, before) > lastEnd(ACCOUNT_CONTEXT, before)
                || SPACED_ACCOUNT_UNIT_AFTER.matcher(text).region(matcher.end(), text.length()).lookingAt())) {
                continue;
            }
            boolean context = nearest(before, ACCOUNT_CONTEXT) || ACCOUNT_CONTEXT.matcher(after(text, matcher.end())).find();
            if (context && !orderReference(before, ACCOUNT_CONTEXT)) {
                return true;
            }
        }
        return false;
    }

    private static boolean credential(String text) {
        Matcher matcher = CREDENTIAL.matcher(text);
        Matcher unit = UNIT_AFTER.matcher(text);
        while (matcher.find()) {
            String value = matcher.group(1);
            String digits = digits(value);
            if (digits.isEmpty() || phone(digits) || MEASURE_VALUE.matcher(value).matches() || CLOCK_VALUE.matcher(value).matches()) {
                continue;
            }
            // 나머지 본문을 복사하지 않고 값 끝부터만 본다
            if (!unit.region(matcher.end(), text.length()).lookingAt()) {
                return true;
            }
        }
        return false;
    }

    /** 숫자 바로 뒤의 '원' · '개' — 금액 · 수량이다. */
    private static boolean counted(String text, int end) {
        return COUNT_AFTER.matcher(text).region(end, text.length()).lookingAt();
    }

    /** 숫자 바로 앞 문맥. 다른 숫자 뒤의 글자는 그 숫자의 문맥이므로 자른다. */
    private static String before(String text, int start) {
        String window = text.substring(Math.max(0, start - CONTEXT_BEFORE), start);
        for (int i = window.length() - 1; i >= 0; i--) {
            if (Character.isDigit(window.charAt(i))) {
                return window.substring(i + 1);
            }
        }
        return window;
    }

    private static String after(String text, int end) {
        String window = text.substring(end, Math.min(text.length(), end + CONTEXT_AFTER));
        for (int i = 0; i < window.length(); i++) {
            if (Character.isDigit(window.charAt(i))) {
                return window.substring(0, i);
            }
        }
        return window;
    }

    private static boolean nearest(String before, Pattern context) {
        return lastEnd(context, before) >= 0;
    }

    /** 주문 · 송장 · 배송 문맥이 자기 문맥보다 숫자에 가까우면 주문번호 · 송장번호로 본다. */
    private static boolean orderReference(String before, Pattern own) {
        int order = lastEnd(ORDER_CONTEXT, before);
        return order >= 0 && order > lastEnd(own, before);
    }

    private static int lastEnd(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int end = -1;
        while (matcher.find()) {
            end = matcher.end();
        }
        return end;
    }

    private static String digits(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean validBirthDate(String yymmdd) {
        int month = Integer.parseInt(yymmdd.substring(2, 4));
        int day = Integer.parseInt(yymmdd.substring(4, 6));
        int[] lastDay = {31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31};
        return month >= 1 && month <= 12 && day >= 1 && day <= lastDay[month - 1];
    }

    private static boolean validSsn(String digits) {
        int area = Integer.parseInt(digits.substring(0, 3));
        return area != 0 && area != 666 && area < 900 && !digits.startsWith("00", 3) && !digits.endsWith("0000");
    }

    private static boolean cardDigits(String digits) {
        return digits.length() >= 13 && digits.length() <= 19 && digits.charAt(0) != '0' && luhn(digits);
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        boolean twice = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (twice) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            twice = !twice;
        }
        return sum % 10 == 0;
    }

    /** 국내 휴대폰 · 지역번호 · 인터넷전화(070) · 안심번호(050X) · 수신자부담(080) · 대표번호 · +82 표기. 계좌 · 인증번호 판정에서 뺀다. */
    private static boolean phone(String digits) {
        return PHONE.matcher(digits).matches();
    }
}
