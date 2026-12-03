package com.commercefoundry.domainlayer.customercareguide.application.port.in;

import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.response.CustomerCareGuideAdminResponse;
import com.commercefoundry.domainlayer.customercareguide.application.command.CustomerCareGuideCommands;

public interface CustomerCareGuideAdminUseCase {

    CustomerCareGuideAdminResponse detail(String locale);

    CustomerCareGuideAdminResponse saveDraft(long actorMemberId, CustomerCareGuideCommands.SaveDraft command);

    CustomerCareGuideAdminResponse publish(long actorMemberId, CustomerCareGuideCommands.Publish command);
}
