package com.commercefoundry;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.common.support.HexagonalArchitectureRules;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.support.ControllerAuthorizationArchTestSupport;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 컨트롤러 인가 선언 · 전역 Feign 설정 · 헥사고날 계층 의존 정적 규칙 — 이 서비스의 main 클래스만 본다.
 * 규칙과 위반 시 고치는 법은 {@link ControllerAuthorizationArchTestSupport}(인가 R0~R7) · {@link HexagonalArchitectureRules}(계층 H1~H9).
 * {@code applicationClass()} 는 인터페이스 메서드도 구현하므로 public 이다.
 */
class AuthServiceArchitectureTest extends ControllerAuthorizationArchTestSupport implements HexagonalArchitectureRules {

    @Override
    public Class<?> applicationClass() {
        return AuthServiceApplication.class;
    }

    /**
     * 칸 수를 줄인 {@link Member#restore} 는 시험 픽스처용이다. main 이 부르면 나중에 더한 칸이 기본값으로 조용히 채워진다 — 소셜 전용 계정(#1894)이 비밀번호를 쓰는 계정이 된다.
     * 칸 수는 레코드에서 읽어 칸을 더해도 따라온다. 메서드 참조도 본다. 오버로드끼리 넘기는 호출만 뺀다.
     */
    @Test
    @DisplayName("main 은 저장된 회원을 모든 칸으로만 되살린다")
    void mainRestoresMembersWithEveryColumn() {
        int columns = Member.class.getRecordComponents().length;
        assertThat(Member.class.getMethods()).as("이름이 바뀌면 이 규칙이 아무것도 잡지 못한다")
            .anyMatch(method -> method.getName().equals("restore") && method.getParameterCount() == columns);
        noClasses().should().accessTargetWhere(DescribedPredicate.describe("칸 수를 줄인 Member.restore", (JavaAccess<?> access) ->
                restoresMember(access.getTarget().getOwner(), access.getTarget().getName())
                    && ((CodeUnitAccessTarget) access.getTarget()).getRawParameterTypes().size() < columns
                    && !restoresMember(access.getOriginOwner(), access.getOrigin().getName())))
            .because("모든 칸을 받는 Member.restore 를 부른다")
            .check(hexagonalTargetClasses());
    }

    private static boolean restoresMember(JavaClass owner, String method) {
        return owner.isEquivalentTo(Member.class) && method.equals("restore");
    }
}
