package com.commercefoundry.domainlayer.storetheme.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.response.StoreThemeAdminResponses;
import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.presenter.StoreThemeAdminPresenter;
import com.commercefoundry.domainlayer.storetheme.application.command.StoreThemeCommands;
import com.commercefoundry.domainlayer.storetheme.application.info.StoreThemeInfos;
import com.commercefoundry.domainlayer.storetheme.application.port.in.StoreThemeAdminUseCase;
import com.commercefoundry.domainlayer.storetheme.application.service.processor.StoreThemeProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class StoreThemeAdminFacade implements StoreThemeAdminUseCase {
    private final StoreThemeProcessor processor;
    private final StoreThemeAdminPresenter presenter;
    private final OperationsAdminAuditProcessor audit;

    @Override
    public StoreThemeAdminResponses.Detail detail() {
        return presenter.detail(processor.detail());
    }

    @Override
    public StoreThemeAdminResponses.Detail save(long actorMemberId, StoreThemeCommands.Draft command) {
        return write(() -> processor.save(command), succeeded -> audit.themeDraftSaved(actorMemberId, succeeded));
    }

    @Override
    public StoreThemeAdminResponses.Detail publish(long actorMemberId, Long expectedVersion) {
        return write(() -> processor.publish(expectedVersion, actorMemberId), succeeded -> audit.themePublished(actorMemberId, succeeded));
    }

    @Override
    public StoreThemeAdminResponses.Detail restore(long actorMemberId, Long expectedVersion, long revision) {
        return write(() -> processor.restore(expectedVersion, revision), succeeded -> audit.themeDraftRestored(actorMemberId, succeeded));
    }

    @Override
    public PageResponse<StoreThemeAdminResponses.Publication> history(int page, int size) {
        return presenter.history(processor.history(page, size));
    }

    private StoreThemeAdminResponses.Detail write(Supplier<StoreThemeInfos.Detail> operation, Consumer<Boolean> recordAudit) {
        boolean succeeded = false;
        try {
            var response = presenter.detail(operation.get());
            succeeded = true;
            return response;
        } finally {
            recordAudit.accept(succeeded);
        }
    }
}
