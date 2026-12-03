package com.commercefoundry.domainlayer.migration.application.port.in;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24PreflightRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;

public interface Cafe24PreflightAdminUseCase {

    Cafe24PreflightRegisteredResponse register(Cafe24PreflightRegisterCommand command);
}
