package com.commercefoundry.domainlayer.migration.application.port.in;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;

public interface Cafe24DetailImageApplyAdminUseCase {

    Cafe24DetailImageApplyRegisteredResponse register(Cafe24DetailImageApplyRegisterCommand command);
}
