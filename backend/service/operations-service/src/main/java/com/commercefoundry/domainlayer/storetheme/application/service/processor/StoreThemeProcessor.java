package com.commercefoundry.domainlayer.storetheme.application.service.processor;

import com.commercefoundry.domainlayer.storetheme.application.command.StoreThemeCommands;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeErrorCode;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeException;
import com.commercefoundry.domainlayer.storetheme.application.info.StoreThemeInfos;
import com.commercefoundry.domainlayer.storetheme.application.port.out.StoreThemeRepositoryPort;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreThemeTokens;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StoreThemeProcessor {
    private static final int MAX_PAGE_SIZE = 100;
    private final StoreThemeRepositoryPort repository;
    private final Clock clock;

    public StoreThemeInfos.Detail detail() {
        return detail(repository.detail());
    }

    public StoreThemeInfos.Detail save(StoreThemeCommands.Draft command) {
        if (command.expectedVersion() != null && command.expectedVersion() < 0) {
            throw new StoreThemeException(StoreThemeErrorCode.VERSION_OR_PAGE);
        }
        try {
            var tokens = StoreThemeTokens.resolve(command.colorPreset(), command.colors(), command.fontPresets());
            return detail(repository.saveDraft(command.expectedVersion(), tokens));
        } catch (StoreThemeTokens.RuleViolation exception) {
            throw new StoreThemeException(StoreThemeErrorCode.valueOf(exception.reason().name()), exception);
        }
    }

    public StoreThemeInfos.Detail publish(Long expectedVersion, long actorMemberId) {
        return detail(repository.publish(requiredVersion(expectedVersion), actorMemberId, clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    public StoreThemeInfos.Detail restore(Long expectedVersion, long revision) {
        if (revision < 1) {
            throw new StoreThemeException(StoreThemeErrorCode.VERSION_OR_PAGE);
        }
        return detail(repository.restore(requiredVersion(expectedVersion), revision));
    }

    public StoreThemeInfos.Published published() {
        return repository.published()
            .map(publication -> new StoreThemeInfos.Published(publication.revision(), publication.tokens()))
            .orElseGet(() -> new StoreThemeInfos.Published(null, Map.of()));
    }

    public Page<StoreThemeInfos.Publication> history(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE || (long) page * size > Integer.MAX_VALUE) {
            throw new StoreThemeException(StoreThemeErrorCode.VERSION_OR_PAGE);
        }
        return repository.history(PageRequest.of(page, size)).map(publication -> new StoreThemeInfos.Publication(
            publication.revision(), publication.tokens(), publication.publishedBy(), publication.publishedAt()));
    }

    private static StoreThemeInfos.Detail detail(StoreTheme theme) {
        return new StoreThemeInfos.Detail(theme.version(), theme.draft(), theme.publishedRevision(), StoreThemeTokens.palettes(), StoreThemeTokens.fonts());
    }

    private static long requiredVersion(Long version) {
        if (version == null || version < 0) {
            throw new StoreThemeException(StoreThemeErrorCode.VERSION_OR_PAGE);
        }
        return version;
    }
}
