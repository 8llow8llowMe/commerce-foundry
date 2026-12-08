package com.commercefoundry.domainlayer.migration.adapter.out.client;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24TargetCategoryClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24TargetCategoryInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24TargetCategoryQueryPort;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class Cafe24TargetCategoryClientAdapter implements Cafe24TargetCategoryQueryPort {

    /** #599가 받는 중복을 포함한 요청 ID 개수 상한. */
    private static final int MAX_IDS = 100;

    private final Cafe24TargetCategoryClient client;
    private final Cafe24TargetCategoryInternalResponseSupport responseSupport;

    @Override
    public Set<Long> findExistingCategoryIds(List<Long> categoryIds) {
        var distinct = categoryIds.stream().distinct().sorted().toList();
        Set<Long> found = new HashSet<>();
        for (int start = 0; start < distinct.size(); start += MAX_IDS) {
            var batch = distinct.subList(start, Math.min(start + MAX_IDS, distinct.size()));
            found.addAll(responseSupport.fetch(client, batch));
        }
        return Set.copyOf(found);
    }
}
