package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SignupEmailVerificationResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.SignupEmailVerificationPresenter;
import com.commercefoundry.domainlayer.member.application.port.in.SignupEmailVerificationUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.SignupEmailVerificationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SignupEmailVerificationProcessor.Delivery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class SignupEmailVerificationFacade implements SignupEmailVerificationUseCase {

    private final SignupEmailVerificationProcessor processor;
    private final SignupEmailVerificationPresenter presenter;
    private final TaskExecutor deliveryExecutor;

    public SignupEmailVerificationFacade(SignupEmailVerificationProcessor processor, SignupEmailVerificationPresenter presenter,
        @Qualifier("signupEmailVerificationExecutor") TaskExecutor deliveryExecutor) {
        this.processor = processor;
        this.presenter = presenter;
        this.deliveryExecutor = deliveryExecutor;
    }

    @Override
    public void requestCode(String email, String clientSubject) {
        Delivery delivery = processor.reserve(email, clientSubject);
        try {
            deliveryExecutor.execute(() -> deliver(delivery));
        } catch (TaskRejectedException rejected) {
            log.warn("signup verification mail queue full");
        }
    }

    @Override
    public SignupEmailVerificationResponse verify(String email, String code, String clientSubject) {
        return presenter.toResponse(processor.verify(email, code, clientSubject));
    }

    private void deliver(Delivery delivery) {
        try {
            processor.deliver(delivery);
        } catch (RuntimeException failure) {
            log.warn("signup verification delivery failed: {}", failure.getClass().getSimpleName());
        }
    }
}
