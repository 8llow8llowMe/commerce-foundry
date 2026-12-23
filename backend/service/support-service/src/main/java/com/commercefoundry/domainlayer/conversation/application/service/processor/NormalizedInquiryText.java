package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.util.Arrays;

/**
 * 문의 판정용 텍스트(소문자 · 가로 공백 한 칸)와 원래 위치. 판정한 구간을 대소문자와 공백이 살아 있는 본문에서 그대로 가리려고 위치를 함께 둔다(#1783).
 * 글자 하나를 글자 하나로만 바꾼다. 입력은 NFKC 로 정규화한 텍스트다.
 */
final class NormalizedInquiryText {
    private final String text;
    /** {@code text} 의 i 번째 글자가 시작하는 원래 위치. 마지막 칸은 원래 길이다. */
    private final int[] offsets;

    private NormalizedInquiryText(String text, int[] offsets) {
        this.text = text;
        this.offsets = offsets;
    }

    static NormalizedInquiryText of(String nfkc) {
        StringBuilder out = new StringBuilder(nfkc.length());
        int[] offsets = new int[nfkc.length() + 1];
        for (int i = 0; i < nfkc.length(); i++) {
            char c = nfkc.charAt(i);
            boolean space = horizontalSpace(c);
            if (space && i > 0 && horizontalSpace(nfkc.charAt(i - 1))) {
                continue;
            }
            offsets[out.length()] = i;
            out.append(space ? ' ' : Character.toLowerCase(c));
        }
        offsets[out.length()] = nfkc.length();
        return new NormalizedInquiryText(out.toString(), Arrays.copyOf(offsets, out.length() + 1));
    }

    String text() {
        return text;
    }

    int originalStart(int start) {
        return offsets[start];
    }

    /** 배타적 끝. 구간의 마지막 글자가 공백이 아니므로 그 글자 바로 뒤다. */
    int originalEnd(int end) {
        return offsets[end - 1] + 1;
    }

    /** 정규식 {@code \\h} 와 같은 글자. */
    private static boolean horizontalSpace(char c) {
        return c == ' ' || c == '\t' || c == '\u00a0' || c == '\u1680' || c == '\u180e' || c >= '\u2000' && c <= '\u200a' || c == '\u202f'
            || c == '\u205f' || c == '\u3000';
    }
}
