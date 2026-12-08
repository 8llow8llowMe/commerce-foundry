package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24TargetCategoryQueryPort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.Evidence;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.PlanRecheck;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.RecheckedPlan;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Plan;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.SourceRevision;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 합성 이관 계획의 대상 카테고리 존재 사실을 조회한다. 선택 자격 판단은 별도다. */
@Component
@RequiredArgsConstructor
public class Cafe24TargetCategoryProcessor {

    private final Cafe24TargetCategoryQueryPort categories;

    public List<CategoryFact> inspect(Evidence fresh, TargetReferences planned, TargetReferences current) {
        requireMatch(fresh, planned, current);
        return lookup(current);
    }

    public List<CategoryFact> inspect(PlanRecheck request, RecheckedPlan rechecked) {
        var prior = request.previousPlan();
        var fresh = rechecked.plan();
        var planned = TargetReferences.from(prior);
        var current = TargetReferences.from(fresh);
        requireMatch(rechecked.evidence(), planned, current);
        if (!fresh.equals(prior)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        return lookup(current);
    }

    private static void requireMatch(Evidence fresh, TargetReferences planned, TargetReferences current) {
        if (fresh == null || planned == null || current == null || !fresh.matchesSource(planned.source)
            || !fresh.matchesSource(current.source) || planned.categoryVersion != current.categoryVersion
            || !planned.byProduct.equals(current.byProduct)) {
            throw new MigrationException(MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        }
    }

    private List<CategoryFact> lookup(TargetReferences current) {
        var ids = current.byProduct.values().stream().distinct().sorted().toList();
        var existing = categories.findExistingCategoryIds(ids);
        return ids.stream().map(id -> new CategoryFact(id,
            existing.contains(id) ? CategoryStatus.EXISTS_VISIBILITY_UNVERIFIED : CategoryStatus.MISSING)).toList();
    }

    public enum CategoryStatus {
        /** 존재한다. 해당 조회가 제공하는 사실로는 공개 여부를 확인할 수 없다. */
        EXISTS_VISIBILITY_UNVERIFIED,
        /** 조회 시점에 존재하는 ID 목록에 없다. 삭제 이력은 제공되지 않는다. */
        MISSING
    }

    public record CategoryFact(long categoryId, CategoryStatus status) {
    }

    /** 승인 계획과 독립적으로 읽은 현재 계획에서 각각 만든다. */
    public static final class TargetReferences {

        private final SourceRevision source;
        private final long categoryVersion;
        private final Map<String, Long> byProduct;

        private TargetReferences(SourceRevision source, long categoryVersion, Map<String, Long> byProduct) {
            this.source = source;
            this.categoryVersion = categoryVersion;
            this.byProduct = Map.copyOf(byProduct);
        }

        static TargetReferences from(Plan plan) {
            if (plan == null || plan.source() == null || plan.categoryVersion() < 1 || plan.products().isEmpty()) {
                throw new MigrationException(MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
            }

            Map<String, Long> byProduct = new HashMap<>();
            for (var product : plan.products()) {
                String sourceKey = product.options() == null ? null : product.options().sourceKey();
                if (sourceKey == null || sourceKey.isBlank() || product.categoryId() < 1
                    || byProduct.putIfAbsent(sourceKey, product.categoryId()) != null) {
                    throw new MigrationException(MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
                }
            }
            return new TargetReferences(plan.source(), plan.categoryVersion(), byProduct);
        }

        @Override
        public String toString() {
            return "TargetReferences[redacted]";
        }
    }
}
