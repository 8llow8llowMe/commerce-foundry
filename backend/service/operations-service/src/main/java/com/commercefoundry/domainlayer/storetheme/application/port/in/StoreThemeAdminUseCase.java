package com.commercefoundry.domainlayer.storetheme.application.port.in;

import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.response.StoreThemeAdminResponses;
import com.commercefoundry.domainlayer.storetheme.application.command.StoreThemeCommands;
import com.commercefoundry.persistence.dto.PageResponse;

public interface StoreThemeAdminUseCase {
    StoreThemeAdminResponses.Detail detail();
    StoreThemeAdminResponses.Detail save(long actorMemberId, StoreThemeCommands.Draft command);
    StoreThemeAdminResponses.Detail publish(long actorMemberId, Long expectedVersion);
    StoreThemeAdminResponses.Detail restore(long actorMemberId, Long expectedVersion, long revision);
    PageResponse<StoreThemeAdminResponses.Publication> history(int page, int size);
}
