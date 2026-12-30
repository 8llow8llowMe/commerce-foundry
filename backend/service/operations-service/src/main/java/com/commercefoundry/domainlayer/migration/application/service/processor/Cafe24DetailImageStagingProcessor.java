package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Exchange;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.Resolver;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import java.util.Collection;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 취득 검증 · 고정 전송 · 비공개 위치의 조건부 저장을 이관 설정으로 묶는다. 공개 저장소 포트는 받지 않는다. 꺼져 있으면 아무것도 만들지 않는다. */
@Component
public class Cafe24DetailImageStagingProcessor {

    private final Set<String> allowedHosts;
    private final Resolver resolver;
    private final Exchange exchange;
    private final Cafe24StagedImageStoragePort storage;

    @Autowired
    public Cafe24DetailImageStagingProcessor(Cafe24DetailImageProperties properties, ObjectProvider<Cafe24StagedImageStoragePort> storage) {
        this(properties, storage.getIfAvailable(),
            properties.enabled() ? new Cafe24ImageHostResolver(properties.dnsTimeout()) : null,
            properties.enabled() ? new Cafe24PinnedHttpsExchange(properties.connectTimeout(), properties.readTimeout(), properties.callTimeout()) : null);
    }

    /** 합성 시험은 해석기와 전송만 바꿔 넣는다. */
    Cafe24DetailImageStagingProcessor(Cafe24DetailImageProperties properties, Cafe24StagedImageStoragePort storage, Resolver resolver, Exchange exchange) {
        this.allowedHosts = Set.copyOf(properties.allowedHosts());
        this.resolver = resolver;
        this.exchange = exchange;
        if (!properties.enabled()) {
            this.storage = null;
            return;
        }
        if (storage == null) {
            throw new IllegalStateException(Cafe24DetailImageProperties.PREFIX + ".enabled 는 true 또는 false 로 적어야 합니다.");
        }
        this.storage = storage;
        // 허용 호스트의 형식 오류를 첫 실행이 아니라 기동에서 드러낸다.
        fetcher(Set.of());
    }

    boolean enabled() {
        return storage != null;
    }

    /**
     * @param transferJobId 이번 취득 작업. 비공개 객체는 이 작업의 접두어에만 놓인다
     * @param approvedSources 이번 실행에서 product-service 가 준 원본. 이 목록 밖의 주소는 내려받지 않는다
     */
    Cafe24ManagedImageTransferProcessor open(long transferJobId, Collection<String> approvedSources) {
        return new Cafe24ManagedImageTransferProcessor(fetcher(approvedSources), Cafe24ManagedImageStageProcessor.staging(storage, transferJobId));
    }

    private Cafe24ManagedImageFetchValidator fetcher(Collection<String> approvedSources) {
        return new Cafe24ManagedImageFetchValidator(allowedHosts, Set.copyOf(approvedSources), resolver, exchange);
    }
}
