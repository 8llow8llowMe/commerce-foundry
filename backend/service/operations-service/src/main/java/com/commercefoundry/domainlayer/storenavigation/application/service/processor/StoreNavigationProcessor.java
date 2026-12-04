package com.commercefoundry.domainlayer.storenavigation.application.service.processor;

import com.commercefoundry.domainlayer.storenavigation.application.command.StoreNavigationCommands;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationErrorCode;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationException;
import com.commercefoundry.domainlayer.storenavigation.application.info.StoreNavigationInfos;
import com.commercefoundry.domainlayer.storenavigation.application.port.out.StoreNavigationCategoryQueryPort;
import com.commercefoundry.domainlayer.storenavigation.application.port.out.StoreNavigationRepositoryPort;
import com.commercefoundry.domainlayer.storenavigation.application.port.out.query.StoreNavigationQueryResults;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationContent;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationRevision;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationRuleException;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationUrlPolicy;
import com.commercefoundry.domainlayer.storenavigation.domain.model.StoreNavigationValidator;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StoreNavigationProcessor {
    private final StoreNavigationRepositoryPort port;
    private final StoreNavigationCategoryQueryPort categories;
    private final StoreNavigationUrlPolicy urls;
    private final Clock clock;
    private final SnowflakeIdGenerator idGenerator;

    public StoreNavigationInfos.Detail detail() {
        return info(port.detail().orElseThrow(() -> new StoreNavigationException(StoreNavigationErrorCode.NOT_FOUND)));
    }

    public PageResponse<StoreNavigationRevision> revisions(int page, int size) {
        if (page < 0 || size < 1 || size > 20 || (long) page * size > Integer.MAX_VALUE) {
            throw new StoreNavigationException(StoreNavigationErrorCode.INVALID_REQUEST);
        }
        return PageResponse.of(port.revisions(PageRequest.of(page, size, Sort.by("revisionNumber").descending())));
    }

    /** 공개 트리는 게시본에서만 만든다. 초안은 내리지 않으며 언어 fallback 은 없다. 미등록·미게시는 404 다. */
    public StoreNavigationInfos.Published published(String locale) {
        if (!"ko".equals(locale) && !"en".equals(locale)) {
            throw new StoreNavigationException(StoreNavigationErrorCode.INVALID_REQUEST);
        }
        var revision = port.published().orElseThrow(() -> new StoreNavigationException(StoreNavigationErrorCode.NOT_FOUND));
        return new StoreNavigationInfos.Published(revision.content().publicTree(locale));
    }

    public StoreNavigationInfos.Detail save(long actorMemberId, StoreNavigationCommands.SaveDraft command) {
        return write(() -> {
            version(command.expectedVersion(), false);
            StoreNavigationValidator.validate(command.content(), urls);
            return port.saveDraft(command.expectedVersion(), command.content().ordered(), idGenerator.generateId(),
                actorMemberId, clock.instant().truncatedTo(ChronoUnit.MICROS));
        });
    }

    /** 읽은 리비전의 원격 검증을 먼저 끝내고, 쓰기 포트가 같은 root 버전에서만 포인터와 기록을 함께 갱신한다. */
    public StoreNavigationInfos.Detail publish(long actorMemberId, StoreNavigationCommands.Publish command) {
        return write(() -> {
            version(command.expectedVersion(), true);
            if (command.revisionNumber() == null || command.revisionNumber() < 1) {
                throw new StoreNavigationException(StoreNavigationErrorCode.REVISION);
            }
            var current = port.detail().orElseThrow(() -> new StoreNavigationException(StoreNavigationErrorCode.NOT_FOUND));
            var navigation = current.navigation();
            var next = navigation.publish(command.expectedVersion(), command.revisionNumber());
            if (next == navigation) {
                return current;
            }

            var revision = current.revision();
            StoreNavigationValidator.validate(revision.content(), urls);
            requireExistingCategories(revision.content());
            var publication = revision.publish(actorMemberId, clock.instant().truncatedTo(ChronoUnit.MICROS));
            return port.publish(next, publication);
        });
    }

    private void requireExistingCategories(StoreNavigationContent content) {
        var ids = content.items().stream().map(StoreNavigationContent.Item::categoryId).filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty() && !categories.allExist(ids)) {
            throw new StoreNavigationException(StoreNavigationErrorCode.CATEGORY);
        }
    }

    private StoreNavigationInfos.Detail write(Supplier<StoreNavigationQueryResults.Detail> operation) {
        try {
            return info(operation.get());
        } catch (StoreNavigationRuleException exception) {
            throw new StoreNavigationException(StoreNavigationErrorCode.valueOf(exception.reason().name()));
        }
    }

    private void version(Long version, boolean required) {
        if ((required && version == null) || (version != null && version < 0)) {
            throw new StoreNavigationException(StoreNavigationErrorCode.VERSION);
        }
    }

    private StoreNavigationInfos.Detail info(StoreNavigationQueryResults.Detail result) {
        return new StoreNavigationInfos.Detail(result.navigation(), result.revision());
    }
}
