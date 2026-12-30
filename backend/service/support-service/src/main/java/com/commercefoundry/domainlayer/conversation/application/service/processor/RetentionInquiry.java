package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 저장된 고객 메시지가 짧은 보존 기간을 써도 되는 단순 문의인지 판정한다(#470).
 *
 * <p>지우면 되돌릴 수 없으므로 <b>허용 목록</b>이다. 문장마다 모든 낱말이 배송 일정 · 배송비 · 치수 질문 중 한 가지의 정해진 낱말이고 묻는 말이 있어야 참이다.
 * 모르는 낱말이 하나라도 남으면 거짓이고 3년 보존한다. 금지 표현을 나열하는 방식은 "M 시켰는데 L 사이즈가 들어있어요" 처럼 목록에 없는 분쟁 문의를 놓친다.
 * 그래서 낱말을 더할 때는 "그 낱말로 교환 · 환불 · 파손 · 오배송 · 결제를 말할 수 있는가" 를 먼저 본다 — "주세요"("L 로 주세요") · "왔" · "있" · "my" 는 그래서 없다.
 */
final class RetentionInquiry {
    /** 배송 문의에 흔한 자리표시만 낱말로 읽는다. 카드 · 계좌 · 비밀번호 · 주민번호와 앞으로 생길 이름은 모르는 낱말로 남아 3년이다. */
    private static final Pattern ROUTINE_PLACEHOLDER = Pattern.compile("\\[(?:phone|address|email)]");
    /** 폭 없는 공백 같은 서식 문자. 낱말 사이가 아니라 낱말 안에 끼므로 없앤다. */
    private static final Pattern FORMAT_CHARACTER = Pattern.compile("\\p{Cf}");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?~]+(?=\\s|$)|\\R");
    /** 글자 · 숫자가 아닌 것과 웃음 자모(ㅋㅎ, NFKC 뒤 모양). 읽지 못하는 글자는 여기서 버리지 않고 모르는 낱말로 남긴다. */
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+|[\\u110f\\u1112]+");
    /** 띄어 쓴 한 낱말. 떨어뜨려 두면 "주세요" · "되나요" 를 따로 허용해야 한다. */
    private static final Pattern SPLIT_PHRASE = Pattern.compile("(?<=알려|보여|추천해|어떻게) (?=주|줘|되|돼)");

    /** 되짚지 않는 {@code ++} 다 — "네" 를 수천 번 이어 쓴 글이 스택을 넘치게 해 정리가 날마다 그 묶음에서 멈추지 않게 한다. */
    private static final Pattern GREETING = words(
        "(?:안녕하세요|안녕하십니까|안녕|반갑습니다|감사합니다|감사드립니다|감사해요|고맙습니다|고마워요|알겠습니다|알겠어요|확인했습니다|확인했어요"
            + "|수고하세요|수고하십시오|수고하셨습니다|네|넵|넹|예)++"
            + "|thank you(?: (?:so|very) much)?|thanks|hello|hi|hey|okay|ok|yes|good (?:morning|afternoon|evening)");

    private static final String SIZE_LETTER = "(?<![a-z])x{0,3}[sml](?![a-z])";
    private static final Pattern NEVER = Pattern.compile("(?!)");
    /**
     * 치수를 둘 이상 견주는 문장. "사이즈 L 인데 실측은 M 인가요" 는 불량 · 오배송이다. 숫자 둘은 키 · 몸무게를 말할 때만 괜찮다.
     * 사이즈 글자는 앞뒤가 영문자가 아닐 때만 센다("cm" 의 m 은 아니다).
     */
    private static final Pattern TWO_MEASURES = Pattern.compile(
        SIZE_LETTER + ".*" + SIZE_LETTER + "|^(?!.*(?:키|몸무게|height|weight)).*(?:" + SIZE_LETTER + "|[0-9]++).*(?:" + SIZE_LETTER + "|(?<![0-9])[0-9])");

    private static final String PARTICLE = "(?:은|는|이|가|을|를|의|도|에|에서|까지)";
    private static final String KO_REQUEST = "알려주세요|알려주실수있나요|알려주시겠어요|알려줘요?|보여주세요|보여줘요?|궁금해요|궁금합니다|궁금한데요";
    private static final String KO_COPULA = "인가요|일까요|이에요|예요|이죠|입니까|인지";
    private static final String KO_PLACE = "해외|국내|제주도?|도서산간|지역|나라|미국|일본|캐나다|유럽|placeholder";

    /**
     * 배송 일정 · 조회 · 가능 지역. 고객이 물건을 되돌려 보내는 질문("택배 어디로 발송하나요" · "언제까지 발송하나요")과 물건을 찾는 질문("택배 어디예요")은
     * 뺀다 — 그래서 "발송" · "로" · "방법" · "어떻게" · "어디" 가 없고, "하나요" 는 조회 · 시작 · 출고에만 붙는다.
     */
    private static final Question KO_DELIVERY = new Question(korean(
        "배송|택배사?|운?송장|번호|조회|추적|기간|일정|예정일?|출고일?|발송일|도착일?|시작|문자|안내|주문한|주문하면|상품|보통|대략|혹시|" + KO_PLACE
            + "|언제쯤?|얼마나|며칠|몇일|어디서|어떤",
        "걸려요|걸리나요|걸릴까요|걸립니까|걸리는지|오나요|올까요|와요|옵니까|오는지|하나요|해요|하는지|되나요|될까요|돼요|됩니까|되는지|가능한가요|가능할까요|가능합니까|"
            + KO_COPULA + "|" + KO_REQUEST),
        Pattern.compile("(?:언제쯤?|며칠|몇일) ?까지|^(?!.*(?:조회|추적|시작|출고)).*(?:하나요|해요|하는지)"));
    /** 배송비 금액. 일정과 섞지 않는다 — "배송비 언제 오나요" 는 돌려받을 돈을, "택배비" 는 반품 비용을 묻는 말일 수 있다. */
    private static final Question KO_FEE = new Question(korean(
        "배송비|배송|택배|비용|요금|무료|기준|금액|보통|대략|혹시|" + KO_PLACE + "|얼마나?|어떻게|어떤",
        "되나요|될까요|돼요|됩니까|되는지|" + KO_COPULA + "|" + KO_REQUEST), NEVER);
    /** 치수. "되나요" · "가능한가요" · "로" 는 "어떻게되나요" 말고는 없다 — "사이즈 L 로 되나요" 는 교환 요청일 수 있다. */
    private static final Question KO_SIZE = new Question(korean(
        "사이즈표?|치수표?|실측|어깨|가슴|허리|엉덩이|소매|총장|총길이|기장|둘레|너비|길이|단면|키|몸무게|몇|얼마나?|어떤|어느|보통|혹시|입어야|골라야"
            + "|[0-9]{1,3}(?:cm|kg|센치|키로|호)?|cm|kg|x{0,3}[sml]",
        "어떻게되나요|어떻게될까요|어떻게돼요|어떻게됩니까|어떻게되는지|하나요|할까요|좋을까요|좋나요|인데요?|" + KO_COPULA + "|추천해주세요|추천해줘요?|" + KO_REQUEST), TWO_MEASURES);
    private static final Pattern KO_ASKING = Pattern.compile("언제|얼마|며칠|몇|어디|어떻게|어떤|어느|[나까가]요|니까|알려|보여|추천|궁금");

    private static final String EN_COMMON = "how|when|where|what|which|is|are|does|do|will|can|should|you|your|the|a|an|to|in|for|of|and|please|usually|normally";
    /** "i" · "parcel" · "track" 이 없다 — "How do I ship the parcel to you?" 는 반품이다. "What is the shipping fee for?" 는 청구 이유를 따지는 말일 수 있다. */
    private static final Question EN_DELIVERY = new Question(words(EN_COMMON
        + "|shipping|delivery|deliver|ship|tracking|number|time|times|long|much|many|days|take|takes|start|cost|costs|fee|fees|free|offer"
        + "|standard|express|international|domestic|worldwide|overseas|canada|usa|us|uk|japan|korea|australia|europe|placeholder"), Pattern.compile(" for$"));
    private static final Question EN_SIZE = new Question(words(EN_COMMON
        + "|i|size|sizes|sizing|measurements?|chart|guide|order|wear|choose|fits?|chest|waist|hips?|shoulders?|sleeves?|length|height|weight|long|wide"
        + "|[0-9]{1,3}(?:cm|kg)?|cm|kg|inch|inches|x{0,3}[sml]"), TWO_MEASURES);
    /** 영어는 물음 첫머리로 시작하는 문장만 본다. */
    private static final Pattern EN_ASKING = Pattern.compile("^(?:how (?:long|much|many|do i|can i)|when (?:will|does|do)|where (?:can|do) i|what|which|do you|is the)\\b");

    private static final List<Question> KO_QUESTIONS = List.of(KO_DELIVERY, KO_FEE, KO_SIZE);
    private static final List<Question> EN_QUESTIONS = List.of(EN_DELIVERY, EN_SIZE);

    private RetentionInquiry() {
    }

    /** 저장 본문은 이미 개인정보를 가린 글이다. 원문에서만 보이던 민감 정보는 대화의 긴급도 칸이 대신 말한다. */
    static boolean isRoutine(String storedContent) {
        String readable = FORMAT_CHARACTER.matcher(Normalizer.normalize(storedContent, Normalizer.Form.NFKC)).replaceAll("");
        String text = ROUTINE_PLACEHOLDER.matcher(NormalizedInquiryText.of(readable).text()).replaceAll(" placeholder ");
        List<String> sentences = SENTENCE_END.splitAsStream(text).map(RetentionInquiry::toWords).filter(words -> !words.isEmpty()).toList();
        List<String> questions = sentences.stream().map(words -> GREETING.matcher(words).replaceAll("").strip()).filter(words -> !words.isEmpty()).toList();
        if (questions.isEmpty()) {
            return !sentences.isEmpty();
        }
        return questions.stream().allMatch(RetentionInquiry::isKnownQuestion) && isRoutineCategory(readable);
    }

    private static String toWords(String sentence) {
        return SPLIT_PHRASE.matcher(NOT_WORD.matcher(sentence).replaceAll(" ").strip()).replaceAll("");
    }

    private static boolean isKnownQuestion(String words) {
        return KO_ASKING.matcher(words).find() && coveredByOne(KO_QUESTIONS, words) || EN_ASKING.matcher(words).find() && coveredByOne(EN_QUESTIONS, words);
    }

    /** 질문 종류 하나의 낱말만으로 문장이 이루어졌는지. 종류를 섞어 덮지 않는다. */
    private static boolean coveredByOne(List<Question> questions, String words) {
        return questions.stream().anyMatch(question -> question.covers(words));
    }

    private static boolean isRoutineCategory(String content) {
        var inquiry = InquiryClassifier.classify(content);
        return !inquiry.requiresHuman() && (inquiry.category() == InquiryCategory.DELIVERY || inquiry.category() == InquiryCategory.SIZE);
    }

    /** 붙여 쓴 낱말("배송언제오나요")까지 읽되 이어 붙이는 수를 묶어 되짚기가 늘어나지 않게 한다. */
    private static Pattern korean(String stems, String endings) {
        return Pattern.compile("(?:(?:" + stems + ")" + PARTICLE + "?){1,4}(?:" + endings + ")?|" + endings + "|" + PARTICLE);
    }

    private static Pattern words(String alternatives) {
        return Pattern.compile("(?<!\\S)(?:" + alternatives + ")(?!\\S)");
    }

    /**
     * 질문 한 종류.
     *
     * @param vocabulary 낱말 하나의 모양
     * @param ambiguous 허용 낱말만으로도 분쟁을 말할 수 있는 조합
     */
    private record Question(Pattern vocabulary, Pattern ambiguous) {
        boolean covers(String words) {
            return !ambiguous.matcher(words).find() && Arrays.stream(words.split(" ")).allMatch(word -> vocabulary.matcher(word).matches());
        }
    }
}
