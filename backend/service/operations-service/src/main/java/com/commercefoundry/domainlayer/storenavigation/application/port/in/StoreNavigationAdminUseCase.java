package com.commercefoundry.domainlayer.storenavigation.application.port.in;

import com.commercefoundry.domainlayer.storenavigation.adapter.in.admin.dto.response.StoreNavigationAdminResponses;
import com.commercefoundry.domainlayer.storenavigation.application.command.StoreNavigationCommands;
import com.commercefoundry.persistence.dto.PageResponse;

public interface StoreNavigationAdminUseCase {
    StoreNavigationAdminResponses.Detail detail();
    PageResponse<StoreNavigationAdminResponses.Revision> revisions(int page, int size);
    StoreNavigationAdminResponses.Detail save(long actorMemberId, StoreNavigationCommands.SaveDraft command);
    StoreNavigationAdminResponses.Detail publish(long actorMemberId, StoreNavigationCommands.Publish command);
}
