package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface ConversationAiUsagePort {

    /** 보존 원장 조회가 불가능하면 비어 있고, 관측 그룹이 없는 날짜는 빈 목록으로 반환한다. */
    Optional<Map<LocalDate, List<Group>>> read(Map<LocalDate, Instant> cutoffs);
}
