package com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence;

import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.entity.CustomerCareGuideEntity;
import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.repository.CustomerCareGuideRepository;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideErrorCode;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideException;
import com.commercefoundry.domainlayer.customercareguide.application.port.out.CustomerCareGuideRepositoryPort;
import com.commercefoundry.domainlayer.customercareguide.application.port.out.query.PublishedCustomerCareGuideResult;
import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CustomerCareGuideRepositoryAdapter implements CustomerCareGuideRepositoryPort {

    private final CustomerCareGuideRepository repository;

    @Override
    public Optional<CustomerCareGuide> find(String locale) {
        return repository.findByLocale(locale).map(CustomerCareGuideEntity::toDomain);
    }

    @Override
    public Optional<PublishedCustomerCareGuideResult> findPublished(String locale) {
        return repository.findPublishedByLocaleAndPublishedAtIsNotNull(locale).map(guide -> new PublishedCustomerCareGuideResult(
            guide.getLocale(), guide.getPublishedDeliveryPeriodText(), guide.getPublishedExchangeReturnText(), guide.getPublishedAt()));
    }

    @Override
    @Transactional
    public CustomerCareGuide saveDraft(String locale, Long expectedVersion, CustomerCareGuide.Texts texts, long newId) {
        boolean creating = false;
        try {
            var found = repository.findByLocale(locale);
            creating = found.isEmpty();
            if (creating) {
                var draft = CustomerCareGuide.start(newId, locale, expectedVersion, texts);
                return repository.saveAndFlush(CustomerCareGuideEntity.create(draft)).toDomain();
            }

            var entity = found.orElseThrow();
            entity.apply(entity.toDomain().save(expectedVersion, texts));
            return repository.saveAndFlush(entity).toDomain();
        } catch (CustomerCareGuide.RuleViolation exception) {
            throw rule(exception);
        } catch (OptimisticLockingFailureException exception) {
            throw new CustomerCareGuideException(CustomerCareGuideErrorCode.CONFLICT, exception);
        } catch (DataIntegrityViolationException exception) {
            if (creating && ConstraintViolations.violates(exception, "uk_customer_care_guide_locale")) {
                throw new CustomerCareGuideException(CustomerCareGuideErrorCode.CONFLICT, exception);
            }
            throw exception;
        }
    }

    @Override
    @Transactional
    public CustomerCareGuide publish(String locale, Long expectedVersion, boolean reviewConfirmed, long actorMemberId, Instant now) {
        try {
            var entity = repository.findByLocale(locale)
                .orElseThrow(() -> new CustomerCareGuideException(CustomerCareGuideErrorCode.NOT_FOUND));
            var current = entity.toDomain();
            var published = current.publish(expectedVersion, reviewConfirmed, actorMemberId, now);
            if (published == current) {
                return current;
            }

            entity.apply(published);
            return repository.saveAndFlush(entity).toDomain();
        } catch (CustomerCareGuide.RuleViolation exception) {
            throw rule(exception);
        } catch (OptimisticLockingFailureException exception) {
            throw new CustomerCareGuideException(CustomerCareGuideErrorCode.CONFLICT, exception);
        }
    }

    private static CustomerCareGuideException rule(CustomerCareGuide.RuleViolation exception) {
        var code = switch (exception.reason()) {
            case CONFLICT -> CustomerCareGuideErrorCode.CONFLICT;
            case REVIEW_REQUIRED -> CustomerCareGuideErrorCode.REVIEW_REQUIRED;
            case EMPTY_DRAFT -> CustomerCareGuideErrorCode.EMPTY_DRAFT;
        };
        return new CustomerCareGuideException(code);
    }
}
