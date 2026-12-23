package com.commercefoundry.domainlayer.migration.application.port.in;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;

public interface Cafe24DetailImageTransferAdminUseCase {

    Cafe24DetailImageTransferRegisteredResponse register(Cafe24DetailImageTransferRegisterCommand command);
}
