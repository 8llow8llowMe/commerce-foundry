package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.command.MemberProfileUpdateCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.MemberProfileInfo;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsent;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 내 정보 조회 · 수정. 회원은 JWT 의 memberId 로만 찾는다 — 요청 본문의 아이디를 받지 않는다 ({@code api-design-guide.md} §5).
 * 마케팅 동의는 회원 행이 아니라 동의 이력의 가장 최근 행이 정본이고, 바꾸는 규칙은 동의 화면과 같다({@link MarketingConsentProcessor} —
 * 마케팅을 철회하면 야간 수신도 철회 행을 남긴다, #230 C2).
 */
@Component
@RequiredArgsConstructor
public class MemberProfileProcessor {

    private final MemberRepositoryPort memberRepositoryPort;
    private final MarketingConsentProcessor marketingConsentProcessor;

    /** @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER} — 토큰은 유효하지만 회원이 없거나 탈퇴했다(#884) */
    public MemberProfileInfo getProfile(long memberId) {
        Member member = getMember(memberId);
        return toInfo(member, marketingConsentProcessor.current(memberId).marketing());
    }

    /**
     * 바뀐 칸만 반영한다. 아무것도 바뀌지 않으면 쓰지 않고, 마케팅 동의가 현재 값과 같으면 이력을 남기지 않는다.
     *
     * <p>무엇이 바뀌든 회원 버전은 한 번 오른다 — 이름 · 전화가 바뀌면 저장(버전 비교)이, 마케팅만 바뀌면 {@code incrementVersion} 이 올린다.
     * 같은 버전을 읽은 두 요청이 마케팅 이력을 둘 다 남기는 lost update 를 회원 버전 하나로 막는다. 진 쪽은 AUTH_004 이고 이력도 롤백된다.
     *
     * @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER}, {@link MemberErrorCode#MEMBER_UPDATE_CONFLICT} — 다른 요청이 먼저 고쳤다
     */
    public MemberProfileInfo updateProfile(long memberId, MemberProfileUpdateCommand command) {
        Member member = getMember(memberId);
        Member changed = member.changeProfile(command.name(), command.phone());
        boolean profileChanged = !changed.equals(member);

        MarketingConsent before = marketingConsentProcessor.current(memberId);
        MarketingConsent after = command.marketingAgreed() == null ? before : before.change(command.marketingAgreed(), null);
        List<MemberAgreement> history = marketingConsentProcessor.historyOf(memberId, before, after);
        boolean marketingChanged = !history.isEmpty();

        if (profileChanged) {
            changed = memberRepositoryPort.save(changed);
        } else if (marketingChanged) {
            memberRepositoryPort.incrementVersion(member);
        }

        if (marketingChanged) {
            marketingConsentProcessor.append(history, MarketingConsentSource.PROFILE);
        }
        return toInfo(changed, after.marketing());
    }

    /**
     * 탈퇴 회원(#884)은 없는 회원과 같은 404 다 — 탈퇴 뒤 아직 살아 있는 access 토큰(게이트웨이 컷오프 전)으로 내 정보를 읽거나 고치지 못하게.
     * 탈퇴했다는 사실도 따로 밝히지 않는다.
     */
    private Member getMember(long memberId) {
        return memberRepositoryPort.findById(memberId)
            .filter(member -> !member.isWithdrawn())
            .orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
    }

    private static MemberProfileInfo toInfo(Member member, boolean marketingAgreed) {
        return new MemberProfileInfo(member.id(), member.email(), member.name(), member.phone(), marketingAgreed);
    }
}
