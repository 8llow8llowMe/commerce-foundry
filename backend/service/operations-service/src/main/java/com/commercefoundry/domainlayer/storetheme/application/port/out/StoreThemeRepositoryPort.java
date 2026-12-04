package com.commercefoundry.domainlayer.storetheme.application.port.out;

import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreTheme.Publication;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface StoreThemeRepositoryPort {
    StoreTheme detail();
    Optional<Publication> published();
    Page<Publication> history(Pageable pageable);
    StoreTheme saveDraft(Long expectedVersion, Map<String, String> tokens);
    StoreTheme publish(long expectedVersion, long actorMemberId, Instant now);
    StoreTheme restore(long expectedVersion, long revision);
}
