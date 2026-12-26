package com.commercefoundry.domainlayer.sizechart.application.service.processor;

import com.commercefoundry.domainlayer.sizechart.application.command.SizeChartTemplateUpsertCommand;
import com.commercefoundry.domainlayer.sizechart.application.exception.SizeChartErrorCode;
import com.commercefoundry.domainlayer.sizechart.application.exception.SizeChartException;
import com.commercefoundry.domainlayer.sizechart.application.info.SizeChartTemplateDetailInfo;
import com.commercefoundry.domainlayer.sizechart.application.info.SizeChartTemplateSummaryInfo;
import com.commercefoundry.domainlayer.sizechart.application.port.out.ProductSizeChartRepositoryPort;
import com.commercefoundry.domainlayer.sizechart.application.port.out.SizeChartTemplateRepositoryPort;
import com.commercefoundry.domainlayer.sizechart.domain.model.SizeChartTemplate;
import com.commercefoundry.domainlayer.sizechart.domain.model.SizeChartTemplateColumn;
import com.commercefoundry.domainlayer.sizechart.domain.model.SizeChartTemplateUsage;
import com.commercefoundry.domainlayer.sizechart.domain.model.SizeChartUnit;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사이즈표 템플릿 읽기 · 쓰기. 항목 수는 목록에 나온 템플릿 아이디 in 절 한 번으로 센다.
 *
 * <p>쓰기는 {@code MANDATORY} 다. Facade 가 {@code lock*} 으로 템플릿 행을 잠근 뒤 상품 컨텍스트로 사용 여부를 판정해 넘긴다.
 * 삭제한 상품의 표는 템플릿 삭제 · 구조 변경을 막지 않는다. 대신 그 표를 같은 트랜잭션에서 지워 끊긴 참조를 남기지 않는다 (#1909).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SizeChartTemplateProcessor {

    private static final Comparator<SizeChartTemplateColumn> COLUMN_ORDER = Comparator
        .comparingInt(SizeChartTemplateColumn::displayOrder)
        .thenComparingLong(SizeChartTemplateColumn::id);

    private final SizeChartTemplateRepositoryPort sizeChartTemplateRepositoryPort;
    private final ProductSizeChartRepositoryPort productSizeChartRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    public Page<SizeChartTemplateSummaryInfo> getTemplates(int page, int size) {
        Page<SizeChartTemplate> templates = sizeChartTemplateRepositoryPort.findPage(page, size);
        if (templates.isEmpty()) {
            return templates.map(template -> new SizeChartTemplateSummaryInfo(template.id(), template.name(), template.baseUnit(), 0));
        }
        List<Long> templateIds = templates.getContent().stream().map(SizeChartTemplate::id).toList();
        Map<Long, Integer> columnCounts = sizeChartTemplateRepositoryPort.countColumnsByTemplateIds(templateIds);
        return templates.map(template -> new SizeChartTemplateSummaryInfo(
            template.id(), template.name(), template.baseUnit(), columnCounts.getOrDefault(template.id(), 0)
        ));
    }

    public SizeChartTemplateDetailInfo getTemplate(long templateId) {
        SizeChartTemplate template = sizeChartTemplateRepositoryPort.findById(templateId)
            .orElseThrow(() -> new SizeChartException(SizeChartErrorCode.NOT_FOUND_TEMPLATE));
        return toDetail(template, sizeChartTemplateRepositoryPort.findColumns(templateId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public SizeChartTemplateDetailInfo create(SizeChartTemplateUpsertCommand command) {
        requireDistinctColumns(command.columns());
        long templateId = snowflakeIdGenerator.generateId();
        List<SizeChartTemplateColumn> columns = newColumns(templateId, command.columns());
        SizeChartTemplate template = new SizeChartTemplate(templateId, command.name(), command.baseUnit());
        sizeChartTemplateRepositoryPort.insert(template, columns);
        return toDetail(template, columns);
    }

    /** 수정할 템플릿 행을 잠근다. 입력의 중복 항목(400)은 잠그기 전에 거절한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SizeChartTemplate lockForUpdate(long templateId, SizeChartTemplateUpsertCommand command) {
        requireDistinctColumns(command.columns());
        return lock(templateId);
    }

    /** 템플릿 행을 잠근다. 이 뒤로 트랜잭션이 끝날 때까지 이 템플릿을 쓰는 표가 새로 생기지 않는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SizeChartTemplate lock(long templateId) {
        return sizeChartTemplateRepositoryPort.lockById(templateId)
            .orElseThrow(() -> new SizeChartException(SizeChartErrorCode.NOT_FOUND_TEMPLATE));
    }

    /** 이 템플릿으로 표를 만든 상품 아이디(삭제한 상품 포함). */
    public List<Long> findChartProductIds(long templateId) {
        return productSizeChartRepositoryPort.findProductIdsByTemplateId(templateId);
    }

    /**
     * 표가 있고 구조가 그대로면 항목 아이디를 유지한다. 구조가 바뀌면 쓰는 중일 때는 거절하고, 삭제한 상품의 표만 있을 때는 그 표를 지운다.
     * 항목 아이디가 중복인 입력(400)은 표를 지우기 전에 거절한다.
     *
     * @param locked {@link #lockForUpdate} 가 돌려준 템플릿
     * @param usage 잠근 뒤에 판정한 사용 여부
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public SizeChartTemplateDetailInfo update(SizeChartTemplate locked, SizeChartTemplateUpsertCommand command, SizeChartTemplateUsage usage) {
        long templateId = locked.id();
        SizeChartTemplate template = new SizeChartTemplate(templateId, command.name(), command.baseUnit());
        if (usage != SizeChartTemplateUsage.UNUSED) {
            requireDistinctColumnIds(command.columns());
            if (hasSameStructure(locked.baseUnit(), sizeChartTemplateRepositoryPort.findColumns(templateId), command)) {
                List<SizeChartTemplateColumn> updated = columnsKeepingIds(templateId, command.columns());
                sizeChartTemplateRepositoryPort.updateColumns(template, updated);
                return toDetail(template, updated);
            }
            if (usage == SizeChartTemplateUsage.IN_USE) {
                throw new SizeChartException(SizeChartErrorCode.TEMPLATE_STRUCTURE_LOCKED);
            }
            deleteRemainingCharts(templateId);
        }
        List<SizeChartTemplateColumn> columns = newColumns(templateId, command.columns());
        sizeChartTemplateRepositoryPort.replaceColumns(template, columns);
        return toDetail(template, columns);
    }

    /**
     * @param templateId {@link #lock} 으로 잠근 템플릿
     * @param usage 잠근 뒤에 판정한 사용 여부
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void delete(long templateId, SizeChartTemplateUsage usage) {
        if (usage == SizeChartTemplateUsage.IN_USE) {
            throw new SizeChartException(SizeChartErrorCode.TEMPLATE_IN_USE);
        }
        if (usage == SizeChartTemplateUsage.DELETED_PRODUCTS_ONLY) {
            deleteRemainingCharts(templateId);
        }
        sizeChartTemplateRepositoryPort.delete(templateId);
    }

    private void deleteRemainingCharts(long templateId) {
        int deleted = productSizeChartRepositoryPort.deleteByTemplateId(templateId);
        log.info("size charts of deleted products removed. templateId={}, charts={}", templateId, deleted);
    }

    /** 단위와 항목 아이디 집합이 그대로인가. 아이디가 없는 항목은 새 항목이라 구조가 바뀐 것이다. */
    private static boolean hasSameStructure(
        SizeChartUnit currentBaseUnit, List<SizeChartTemplateColumn> current, SizeChartTemplateUpsertCommand command
    ) {
        Set<Long> requested = new HashSet<>();
        command.columns().forEach(column -> requested.add(column.columnId()));
        Set<Long> existing = new HashSet<>();
        current.forEach(column -> existing.add(column.id()));
        return command.baseUnit() == currentBaseUnit && requested.equals(existing);
    }

    private static void requireDistinctColumnIds(List<SizeChartTemplateUpsertCommand.Column> columns) {
        Set<Long> ids = new HashSet<>();
        for (SizeChartTemplateUpsertCommand.Column column : columns) {
            if (column.columnId() != null && !ids.add(column.columnId())) {
                throw new SizeChartException(SizeChartErrorCode.COLUMN_ID_DUPLICATED);
            }
        }
    }

    private static List<SizeChartTemplateColumn> columnsKeepingIds(long templateId, List<SizeChartTemplateUpsertCommand.Column> columns) {
        return columns.stream()
            .map(column -> new SizeChartTemplateColumn(column.columnId(), templateId, column.name(), column.description(), column.displayOrder()))
            .toList();
    }

    private List<SizeChartTemplateColumn> newColumns(long templateId, List<SizeChartTemplateUpsertCommand.Column> columns) {
        List<SizeChartTemplateColumn> created = new ArrayList<>(columns.size());
        for (SizeChartTemplateUpsertCommand.Column column : columns) {
            created.add(new SizeChartTemplateColumn(
                snowflakeIdGenerator.generateId(), templateId, column.name(), column.description(), column.displayOrder()
            ));
        }
        return created;
    }

    private static void requireDistinctColumns(List<SizeChartTemplateUpsertCommand.Column> columns) {
        Set<String> names = new HashSet<>();
        Set<Integer> orders = new HashSet<>();
        for (SizeChartTemplateUpsertCommand.Column column : columns) {
            if (!names.add(column.name())) {
                throw new SizeChartException(SizeChartErrorCode.COLUMN_NAME_DUPLICATED);
            }
            if (!orders.add(column.displayOrder())) {
                throw new SizeChartException(SizeChartErrorCode.COLUMN_ORDER_DUPLICATED);
            }
        }
    }

    private static SizeChartTemplateDetailInfo toDetail(SizeChartTemplate template, List<SizeChartTemplateColumn> columns) {
        List<SizeChartTemplateDetailInfo.Column> items = columns.stream()
            .sorted(COLUMN_ORDER)
            .map(column -> new SizeChartTemplateDetailInfo.Column(column.id(), column.name(), column.description(), column.displayOrder()))
            .toList();
        return new SizeChartTemplateDetailInfo(template.id(), template.name(), template.baseUnit(), items);
    }
}
