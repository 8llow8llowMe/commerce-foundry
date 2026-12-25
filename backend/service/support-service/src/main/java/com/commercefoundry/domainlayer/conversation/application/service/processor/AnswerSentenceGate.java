package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 저장 전에 먼저 내보낼 답변을 문장 단위로 검사한다(#222). 텍스트 조각을 받아 <b>문장이 끝났을 때만</b> 검사하고 통과한 문장만 순서대로 돌려준다.
 * 하나라도 걸리면 그 문장과 이후를 모두 막는다. 답변 하나에 하나를 만들어 쓰며 스프링과 무관하다.
 *
 * <ul>
 *   <li>근거 — NFKC · 공백 · 대소문자를 정리한 문장이 정리한 근거 본문에 그대로 있어야 한다. 낱말 · 숫자 · 주소 중간에서 맞은 것은 인정하지 않는다.</li>
 *   <li>금지 — {@link SensitiveContentDetector} · {@link MessageContentPolicy} 가 잡는 값, {@link AnswerPromisePhrases} 의 약속 표현.
 *       값과 이름표가 문장 경계로 나뉘어도 놓치지 않게 통과한 앞 문장과 이어 붙인 글도 함께 본다.</li>
 *   <li>시작 — 근거 본문 전체에 금지된 것이 있으면 처음부터 막힌 채로 시작한다. 뒤쪽의 금지 표현과 어긋나는 앞 문장이 먼저 나가지 않는다.</li>
 *   <li>비용 — 문장 길이와 문장 수에 상한이 있다. 한 조각의 문장 수가 상한을 넘으면 하나도 검사하지 않고 막는다.</li>
 * </ul>
 * 문장 경계는 줄바꿈, 뒤에 공백이 오는 {@code . ! ?}, {@code 。} 다. 소수점은 끊지 않고, 약어에서 일찍 끊겨도 조각마다 같은 검사를 거친다.
 * 돌려준 문장을 이어 붙이면 입력의 앞부분과 같다(문장 사이 공백 · 줄바꿈은 다음 문장 앞에 붙는다).
 */
final class AnswerSentenceGate {

    /** 문장 하나의 상한(글자). 끝을 찾지 못한 입력을 이보다 많이 쌓지 않는다. */
    static final int MAX_SENTENCE_LENGTH = 500;
    /** 답변 하나에서 검사하는 문장 수의 상한. 문장마다 앞 글까지 다시 보므로 짧은 줄이 아주 많은 본문의 비용을 막는다. */
    static final int MAX_CHECKED_SENTENCES = 60;

    private static final String TERMINATORS = ".!?。｡！？．";
    private static final String WIDE_TERMINATORS = "。｡！？．";
    private static final String CLOSERS = "\"'”’)]」』）］";
    /** 낱말 · 숫자 사이에 있으면 한 덩어리로 보는 글자 — 소수점, 이메일 · URL, 범위. */
    private static final String CONNECTORS = ".,:/@_-+~&%'=?#";
    private static final String SIGNS = "-+±~<>≤≥";

    enum Rejection {
        NOT_GROUNDED, SENSITIVE, PROMISE, TOO_LONG, TOO_MANY
    }

    private final String evidence;
    private final MessageContentPolicy contentPolicy;
    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder passed = new StringBuilder();
    private int checked;
    private Rejection rejection;

    AnswerSentenceGate(String evidence, MessageContentPolicy contentPolicy) {
        this.evidence = normalize(evidence);
        this.contentPolicy = contentPolicy;
        this.rejection = forbidden(evidence);
    }

    /** 이 조각으로 끝난 문장 중 통과한 것. 없으면 빈 목록이다. */
    List<String> accept(String chunk) {
        List<String> sentences = new ArrayList<>();
        if (rejection != null) {
            return sentences;
        }
        pending.append(chunk);
        List<String> complete = new ArrayList<>();
        for (int end = sentenceEnd(); end > 0; end = sentenceEnd()) {
            complete.add(pending.substring(0, end));
            pending.delete(0, end);
            if (checked + complete.size() > MAX_CHECKED_SENTENCES) {
                reject(Rejection.TOO_MANY);
                return sentences;
            }
        }
        for (String sentence : complete) {
            release(sentence, sentences);
        }
        if (rejection == null && pending.length() > MAX_SENTENCE_LENGTH) {
            reject(Rejection.TOO_LONG);
        }
        return sentences;
    }

    /** 입력이 끝났다 — 끝맺지 않은 꼬리를 한 문장으로 검사한다. */
    List<String> finish() {
        List<String> sentences = new ArrayList<>();
        if (rejection == null && !pending.toString().isBlank()) {
            String tail = pending.toString();
            pending.setLength(0);
            if (checked == MAX_CHECKED_SENTENCES) {
                reject(Rejection.TOO_MANY);
            } else {
                release(tail, sentences);
            }
        }
        return sentences;
    }

    /** 막힌 이유. 아직 막히지 않았으면 {@code null} 이다. */
    Rejection rejection() {
        return rejection;
    }

    private void release(String sentence, List<String> sentences) {
        if (rejection != null) {
            return;
        }
        checked++;
        Rejection failed = check(sentence);
        if (failed != null) {
            reject(failed);
            return;
        }
        passed.append(sentence);
        sentences.add(sentence);
    }

    private void reject(Rejection reason) {
        rejection = reason;
        pending.setLength(0);
    }

    private Rejection check(String sentence) {
        if (sentence.length() > MAX_SENTENCE_LENGTH) {
            return Rejection.TOO_LONG;
        }
        if (!grounded(sentence)) {
            return Rejection.NOT_GROUNDED;
        }
        Rejection alone = forbidden(sentence);
        return alone != null || passed.isEmpty() ? alone : forbidden(passed + sentence);
    }

    private Rejection forbidden(String text) {
        if (sensitive(text)) {
            return Rejection.SENSITIVE;
        }
        return AnswerPromisePhrases.contains(text) ? Rejection.PROMISE : null;
    }

    /** 첫 문장의 배타적 끝. 아직 정해지지 않았으면 -1 이다 — 끝 부호가 마지막 글자면 다음 글자를 보고 정한다. */
    private int sentenceEnd() {
        int start = 0;
        while (start < pending.length() && space(pending.charAt(start))) {
            start++;
        }
        for (int i = start; i < pending.length(); i++) {
            char c = pending.charAt(i);
            if (c == '\n' || c == '\r') {
                return i;
            }
            if (TERMINATORS.indexOf(c) < 0) {
                continue;
            }
            boolean wide = WIDE_TERMINATORS.indexOf(c) >= 0;
            boolean strong = c != '.';
            int end = i + 1;
            while (end < pending.length() && (TERMINATORS.indexOf(pending.charAt(end)) >= 0 || CLOSERS.indexOf(pending.charAt(end)) >= 0)) {
                wide |= WIDE_TERMINATORS.indexOf(pending.charAt(end)) >= 0;
                strong |= "!?".indexOf(pending.charAt(end)) >= 0;
                end++;
            }
            if (end == pending.length()) {
                return -1;
            }
            char next = pending.charAt(end);
            // 붙여 쓴 '?' · '!' 는 뒤가 ASCII 면 URL 일 수 있어 끊지 않는다
            if (space(next) || wide || strong && next > 0x7f) {
                return end;
            }
            i = end - 1;
        }
        return -1;
    }

    private boolean grounded(String sentence) {
        String target = normalize(sentence);
        if (target.isEmpty()) {
            return false;
        }
        for (int at = evidence.indexOf(target); at >= 0; at = evidence.indexOf(target, at + 1)) {
            if (!splitsToken(evidence, at) && !splitsToken(evidence, at + target.length())) {
                return true;
            }
        }
        return false;
    }

    /** {@code at} 이 낱말 · 숫자 · 이메일 · URL 의 중간인가. 부호가 붙은 숫자에서 부호를 떼는 자리도 중간으로 본다. */
    private static boolean splitsToken(String text, int at) {
        if (at == 0 || at == text.length()) {
            return false;
        }
        char before = text.charAt(at - 1);
        char after = text.charAt(at);
        boolean wordBefore = word(before);
        boolean wordAfter = word(after);
        return wordBefore && wordAfter
            || wordAfter && CONNECTORS.indexOf(before) >= 0 && at >= 2 && word(text.charAt(at - 2)) && (before != '?' || after <= 0x7f)
            || wordBefore && CONNECTORS.indexOf(after) >= 0 && at + 1 < text.length() && word(text.charAt(at + 1))
            || Character.isDigit(after) && SIGNS.indexOf(before) >= 0;
    }

    private static boolean word(char c) {
        return Character.isLetterOrDigit(c) || Character.isSurrogate(c) || Character.getType(c) == Character.NON_SPACING_MARK
            || Character.getType(c) == Character.COMBINING_SPACING_MARK;
    }

    /** 폭 없는 글자를 지운 글도 함께 본다 — 이름표나 번호 사이에 끼워 피하지 못하게 한다. */
    private boolean sensitive(String text) {
        String visible = AnswerPromisePhrases.withoutInvisible(text);
        return detects(text) || !visible.equals(text) && detects(visible);
    }

    private boolean detects(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        try {
            return SensitiveContentDetector.contains(NormalizedInquiryText.of(normalized).text())
                || !contentPolicy.canonicalize(text).equals(normalized.strip());
        } catch (ConversationException invalidContent) {
            return true; // 저장할 수 없는 글이면 먼저 보내지도 않는다
        }
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }
}
