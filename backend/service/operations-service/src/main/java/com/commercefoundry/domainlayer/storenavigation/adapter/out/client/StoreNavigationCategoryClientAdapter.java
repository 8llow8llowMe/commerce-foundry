package com.commercefoundry.domainlayer.storenavigation.adapter.out.client;

import com.commercefoundry.domainlayer.storenavigation.adapter.out.client.feign.StoreNavigationCategoryClient;
import com.commercefoundry.domainlayer.storenavigation.adapter.out.client.support.StoreNavigationCategoryInternalResponseSupport;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationErrorCode;
import com.commercefoundry.domainlayer.storenavigation.application.exception.StoreNavigationException;
import com.commercefoundry.domainlayer.storenavigation.application.port.out.StoreNavigationCategoryQueryPort;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StoreNavigationCategoryClientAdapter implements StoreNavigationCategoryQueryPort {
    private final StoreNavigationCategoryClient client;
    private final StoreNavigationCategoryInternalResponseSupport responseSupport;

    @Override
    public boolean allExist(List<Long> categoryIds) {
        var response = responseSupport.call(() -> client.existingCategoryIds(categoryIds));
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            throw new StoreNavigationException(StoreNavigationErrorCode.CATEGORY_LOOKUP_UNAVAILABLE);
        }

        Set<String> requested = categoryIds.stream().map(String::valueOf).collect(Collectors.toSet());
        Set<String> found = new HashSet<>(response.dataBody());
        if (found.size() != response.dataBody().size() || !requested.containsAll(found)) {
            throw new StoreNavigationException(StoreNavigationErrorCode.CATEGORY_LOOKUP_UNAVAILABLE);
        }
        return found.equals(requested);
    }
}
