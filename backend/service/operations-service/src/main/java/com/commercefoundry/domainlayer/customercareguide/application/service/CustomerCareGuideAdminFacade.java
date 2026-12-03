package com.commercefoundry.domainlayer.customercareguide.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.response.CustomerCareGuideAdminResponse;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.presenter.CustomerCareGuideAdminPresenter;
import com.commercefoundry.domainlayer.customercareguide.application.command.CustomerCareGuideCommands;
import com.commercefoundry.domainlayer.customercareguide.application.port.in.CustomerCareGuideAdminUseCase;
import com.commercefoundry.domainlayer.customercareguide.application.service.processor.CustomerCareGuideProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomerCareGuideAdminFacade implements CustomerCareGuideAdminUseCase {

    private final CustomerCareGuideProcessor processor;
    private final CustomerCareGuideAdminPresenter presenter;
    private final OperationsAdminAuditProcessor audit;

    @Override
    public CustomerCareGuideAdminResponse detail(String locale) {
        return presenter.detail(processor.detail(locale));
    }

    @Override
    public CustomerCareGuideAdminResponse saveDraft(long actorMemberId, CustomerCareGuideCommands.SaveDraft command) {
        CustomerCareGuideAdminResponse response;
        try {
            response = presenter.detail(processor.saveDraft(command));
        } catch (RuntimeException exception) {
            audit.customerCareGuideDraftSaved(actorMemberId, command.locale(), false);
            throw exception;
        }
        audit.customerCareGuideDraftSaved(actorMemberId, command.locale(), true);
        return response;
    }

    @Override
    public CustomerCareGuideAdminResponse publish(long actorMemberId, CustomerCareGuideCommands.Publish command) {
        CustomerCareGuideAdminResponse response;
        try {
            response = presenter.detail(processor.publish(actorMemberId, command));
        } catch (RuntimeException exception) {
            audit.customerCareGuidePublished(actorMemberId, command.locale(), false);
            throw exception;
        }
        audit.customerCareGuidePublished(actorMemberId, command.locale(), true);
        return response;
    }
}
