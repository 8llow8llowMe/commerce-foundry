package com.commercefoundry.domainlayer.storenavigation.application.port.out;

import com.commercefoundry.domainlayer.storenavigation.application.port.out.query.StoreNavigationQueryResults;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigation;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationContent;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationRevision;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface StoreNavigationRepositoryPort {
    Optional<StoreNavigationQueryResults.Detail> detail();

    Page<StoreNavigationRevision> revisions(Pageable pageable);

    /** 현재 게시 리비전. 미등록·미게시는 비어 있다. */
    Optional<StoreNavigationRevision> published();

    /** root 버전 확인·증가와 새 리비전·항목 INSERT 를 한 독립 트랜잭션으로 반영한다. 항목 행은 (리비전, key) 가 PK 라 별도 ID 가 없다. */
    StoreNavigationQueryResults.Detail saveDraft(Long expectedVersion, StoreNavigationContent content, long revisionId, long actorMemberId, Instant now);

    /** 검증한 root 버전이 여전히 현재 버전일 때 게시 포인터와 최초 게시 기록을 한 독립 트랜잭션으로 반영한다. */
    StoreNavigationQueryResults.Detail publish(StoreNavigation next, StoreNavigationRevision publication);
}
