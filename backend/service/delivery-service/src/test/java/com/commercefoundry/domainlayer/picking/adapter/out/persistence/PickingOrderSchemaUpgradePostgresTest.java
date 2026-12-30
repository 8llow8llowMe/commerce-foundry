package com.commercefoundry.domainlayer.picking.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.persistence.util.ConstraintViolations;
import com.commercefoundry.support.DeliveryRepositoryPostgres;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 운영 업그레이드 스크립트({@code ddl/picking-order-open-order-id.sql}, #742 PR-A · PR-B)를 #742 이전 picking_batch · picking_order
 * (develop 76fe419d 생성 스냅숏 그대로)에 적용한다.
 * 공유 컨테이너에 database 두 개를 따로 만든다 — 업그레이드한 DB 의 두 테이블 모양이 현재 생성 스냅숏({@code ddl/delivery-schema.sql})으로 만든 DB 와 같아야 한다.
 * 묶음 · 주문 아이디는 합성 값이다.
 */
@EnabledWithDockerOrOnCi
class PickingOrderSchemaUpgradePostgresTest {
    private static final String SCRIPT = "ddl/picking-order-open-order-id.sql";
    private static final String LEGACY_DATABASE = "picking_order_upgrade";
    private static final String FRESH_DATABASE = "picking_order_fresh";
    private static final String OPEN_ORDER_KEY = "uk_picking_order_open_order_id";
    private static final String OPEN_ORDER_CHECK = "ck_picking_order_open_order_id";

    /** 더 늦게 만든 묶음보다 아이디가 크다 — 점유는 아이디가 아니라 생성 시각으로 고른다. */
    private static final long OLD_BATCH = 1009;
    private static final long NEW_BATCH = 1002;
    /** 생성 시각이 같은 두 묶음 — 아이디가 큰 쪽이 점유한다. */
    private static final long TIE_SMALL_BATCH = 1003;
    private static final long TIE_LARGE_BATCH = 1005;
    private static final Instant OLD_AT = Instant.parse("2026-11-01T01:00:00Z");
    private static final Instant NEW_AT = Instant.parse("2026-11-02T01:00:00Z");
    private static final Instant TIE_AT = Instant.parse("2026-11-03T01:00:00Z");
    private static final Instant CLOSED_AT = Instant.parse("2026-11-04T01:00:00.123456Z");

    /** 두 묶음의 대상이고, 가장 늦은 묶음에는 제외 행으로만 있다. */
    private static final long REPEATED_ORDER = 74301;
    /** 생성 시각이 같은 두 묶음의 대상이다. */
    private static final long TIED_ORDER = 74302;
    private static final long SINGLE_ORDER = 74303;
    /** 제외 행만 있다 — 점유하지 않는다. */
    private static final long EXCLUDED_ORDER = 74304;
    private static final long NEW_ORDER = 74305;

    /** #742 이전 생성 스냅숏의 두 테이블 그대로다(exclusion_reason 열 check 에 IN_ANOTHER_BATCH 없음, open_order_id 없음). */
    private static final String LEGACY_TABLES = """
        create schema delivery;

        create table delivery.picking_batch (
            id bigint not null,
            created_at timestamp(6) with time zone not null,
            updated_at timestamp(6) with time zone not null,
            check_count integer not null,
            version bigint not null,
            primary key (id),
            constraint ck_picking_batch_check_count check (check_count >= 0)
        );

        comment on table delivery.picking_batch is
            '출고 묶음(피킹 리스트) — 검수 완료는 출고 완료가 아니다';

        comment on column delivery.picking_batch.id is
            '출고 묶음 아이디 (Snowflake)';

        comment on column delivery.picking_batch.created_at is
            '생성 시각';

        comment on column delivery.picking_batch.updated_at is
            '수정 시각';

        comment on column delivery.picking_batch.check_count is
            '검수 기록 수 — 기록을 더할 때마다 올려 버전 비교 갱신을 일으킨다';

        comment on column delivery.picking_batch.version is
            '낙관적 락 버전';

        create table delivery.picking_order (
            id bigint not null,
            created_at timestamp(6) with time zone not null,
            updated_at timestamp(6) with time zone not null,
            batch_id bigint not null,
            country_code varchar(2),
            exclusion_reason varchar(32) check ((exclusion_reason in ('ORDER_NOT_FOUND','PAYMENT_PENDING','CANCELED_OR_EXPIRED','ALREADY_SHIPPED',\
        'NOT_READY_TO_SHIP','OVERSEAS_SHIPPING','CUSTOM_ORDER_INCLUDED','NO_ORDER_ITEMS'))),
            order_id bigint not null,
            order_status varchar(32),
            primary key (id),
            constraint uk_picking_order_batch_id_order_id unique (batch_id, order_id),
            constraint ck_picking_order_target_snapshot check ((exclusion_reason is null and order_status is not null and country_code is not null) \
        or (exclusion_reason is not null and order_status is null and country_code is null))
        );

        comment on table delivery.picking_order is
            '출고 묶음 요청 주문 — 대상과 제외(사유) 주문';

        comment on column delivery.picking_order.id is
            '출고 묶음 주문 아이디 (Snowflake)';

        comment on column delivery.picking_order.created_at is
            '생성 시각';

        comment on column delivery.picking_order.updated_at is
            '수정 시각';

        comment on column delivery.picking_order.batch_id is
            '출고 묶음 아이디 (FK: picking_batch.id)';

        comment on column delivery.picking_order.country_code is
            '묶음 생성 때 배송 국가 코드 — 대상 주문에만 있다';

        comment on column delivery.picking_order.exclusion_reason is
            '제외 사유 (PickingExclusion.Reason). null 이면 묶음에 담은 대상 주문';

        comment on column delivery.picking_order.order_id is
            '주문 아이디 (외부 FK: order-service orders.id)';

        comment on column delivery.picking_order.order_status is
            '묶음 생성 때 주문 상태 코드 — 대상 주문에만 있다';
        """;

    private static final String SHAPE = """
        select 'column' as kind, table_name || '.' || column_name as name,
               data_type || coalesce('(' || character_maximum_length || ')', '') || ' ' || is_nullable || ' ' || coalesce(column_default, '') as definition
          from information_schema.columns where table_schema = 'delivery' and table_name in ('picking_batch', 'picking_order')
        union all
        select 'constraint', rel.relname || '.' || con.conname, pg_get_constraintdef(con.oid)
          from pg_constraint con join pg_class rel on rel.oid = con.conrelid join pg_namespace ns on ns.oid = rel.relnamespace
         where ns.nspname = 'delivery' and rel.relname in ('picking_batch', 'picking_order')
        union all
        select 'index', tablename || '.' || indexname, indexdef from pg_indexes where schemaname = 'delivery' and tablename in ('picking_batch', 'picking_order')
        union all
        select 'comment', c.table_name || '.' || c.column_name, col_description(('delivery.' || c.table_name)::regclass, c.ordinal_position)
          from information_schema.columns c where c.table_schema = 'delivery' and c.table_name in ('picking_batch', 'picking_order')
        union all
        select 'comment', relname, obj_description(oid, 'pg_class') from pg_class
         where relnamespace = 'delivery'::regnamespace and relname in ('picking_batch', 'picking_order')
        order by 1, 2
        """;

    // 사후 점검 ①(배포 창에서 0행 기대 — 점유 행이 없는 열린 묶음 대상 주문). 스크립트 머리 주석 · deploy-guide 의 질의 그대로다
    private static final String UNHELD_TARGETS = """
        select po.order_id, po.batch_id from delivery.picking_order po
          join delivery.picking_batch b on b.id = po.batch_id
         where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null
           and not exists (select 1 from delivery.picking_order held where held.open_order_id = po.order_id)
        """;

    // 사후 점검 ②(0행 기대 — 점유 묶음보다 늦게 만든 열린 묶음의 비점유 대상 행). 재실행으로 고쳐지지 않는다
    private static final String LATE_UNHELD_TARGETS = """
        select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
          join delivery.picking_batch b on b.id = po.batch_id
          join delivery.picking_order held on held.open_order_id = po.order_id
          join delivery.picking_batch hb on hb.id = held.batch_id
         where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null and (b.created_at, b.id) > (hb.created_at, hb.id)
        """;

    // 사후 점검 ③(0행 기대 — 닫힌 묶음인데 점유가 남은 행. 불변식 위반이라 그 묶음 상세가 500 이다)
    private static final String CLOSED_BUT_HELD = """
        select po.batch_id, po.order_id from delivery.picking_order po
          join delivery.picking_batch b on b.id = po.batch_id
         where b.closed_at is not null and po.open_order_id is not null
        """;

    // 밀린 (batch_id, order_id) 목록 — 현장 공지용 진단. deploy-guide 의 질의 그대로다
    private static final String HELD_ELSEWHERE_TARGETS = """
        select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
          join delivery.picking_batch b on b.id = po.batch_id
          join delivery.picking_order held on held.open_order_id = po.order_id
         where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null
         order by po.order_id, po.batch_id
        """;

    private static DataSource legacySource;
    private static JdbcTemplate legacy;
    private static JdbcTemplate shared;
    private static JdbcTemplate fresh;
    private static List<Map<String, Object>> sharedShape;
    private static List<Map<String, Object>> freshShape;

    @BeforeAll
    static void createDatabases() {
        PostgreSQLContainer postgres = DeliveryRepositoryPostgres.instance();
        shared = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        assertThat(currentDatabase(shared)).as("공유 저장소 DB")
            .isEqualTo(postgres.getDatabaseName()).isNotIn(LEGACY_DATABASE, FRESH_DATABASE);
        sharedShape = shape(shared);
        assertThat(sharedShape).as("공유 저장소 DB의 초기 피킹 스키마").isNotEmpty();
        for (String database : List.of(LEGACY_DATABASE, FRESH_DATABASE)) {
            shared.execute("drop database if exists " + database);
            shared.execute("create database " + database);
        }
        legacySource = database(postgres, LEGACY_DATABASE);
        legacy = new JdbcTemplate(legacySource);
        DataSource freshSource = database(postgres, FRESH_DATABASE);
        fresh = new JdbcTemplate(freshSource);
        assertThat(currentDatabase(legacy)).as("업그레이드 대상 DB").isEqualTo(LEGACY_DATABASE);
        assertThat(currentDatabase(fresh)).as("신규 스키마 비교용 DB").isEqualTo(FRESH_DATABASE);

        var populator = new ResourceDatabasePopulator(new ClassPathResource("ddl/delivery-schema.sql"));
        populator.setSqlScriptEncoding("UTF-8");
        populator.execute(freshSource);
        freshShape = shape(fresh);
        assertThat(freshShape).extracting(row -> row.get("name")).contains("picking_order.open_order_id", "picking_order." + OPEN_ORDER_KEY,
            "picking_order." + OPEN_ORDER_CHECK, "picking_batch.closed_at");
    }

    @BeforeEach
    void legacyTables() {
        legacy.execute("drop schema if exists delivery cascade");
        legacy.execute(LEGACY_TABLES);
        assertThat(shape(legacy)).isNotEqualTo(freshShape);
    }

    @AfterEach
    void verifyUntouchedSchemas() {
        assertThat(shape(shared)).as("공유 저장소 DB의 피킹 스키마").isEqualTo(sharedShape);
        assertThat(shape(fresh)).as("신규 스키마 비교용 DB의 피킹 스키마").isEqualTo(freshShape);
    }

    @Test
    void latestOpenBatchHoldsEachTargetOrderAndUpgradedTablesMatchFreshSnapshotAndRerunChangesNothing() throws Exception {
        seedLegacyBatches();
        // 스크립트 전에는 새 사유를 쓸 수 없다 — 새 delivery-service 보다 DDL 이 먼저인 이유
        assertThatThrownBy(() -> insertExclusion(2101, NEW_BATCH, NEW_ORDER, "IN_ANOTHER_BATCH")).isInstanceOf(DataIntegrityViolationException.class);
        var batches = batches();
        var legacyOrders = orders();

        migrate();

        assertThat(shape(legacy)).isEqualTo(freshShape);
        assertThat(holders()).containsExactly(
            Map.of("order_id", REPEATED_ORDER, "batch_id", NEW_BATCH),
            Map.of("order_id", TIED_ORDER, "batch_id", TIE_LARGE_BATCH),
            Map.of("order_id", SINGLE_ORDER, "batch_id", OLD_BATCH));
        assertThat(legacy.queryForList("select id from delivery.picking_order where open_order_id is not null order by id", Long.class))
            .as("점유는 대상 행 하나씩이다 — 제외 행 · 밀린 묶음의 행은 null").containsExactly(2002L, 2004L, 2006L);
        assertThat(legacy.queryForList(UNHELD_TARGETS)).isEmpty();
        assertThat(legacy.queryForList(LATE_UNHELD_TARGETS)).as("밀린 레거시 행은 점유 묶음보다 이르다").isEmpty();
        assertThat(legacy.queryForList(HELD_ELSEWHERE_TARGETS)).as("밀린 행 — 열린 묶음의 대상인데 점유하지 않는다").containsExactly(
            Map.of("batch_id", OLD_BATCH, "order_id", REPEATED_ORDER, "holding_batch_id", NEW_BATCH),
            Map.of("batch_id", TIE_SMALL_BATCH, "order_id", TIED_ORDER, "holding_batch_id", TIE_LARGE_BATCH));
        assertThat(batches()).isEqualTo(batches);
        assertThat(legacy.queryForList("select closed_at from delivery.picking_batch", Object.class)).as("기존 묶음은 열린 묶음이다").containsOnlyNulls();
        assertThat(ordersWithoutOpenOrderId()).as("기존 행 · 이력은 그대로 둔다").isEqualTo(legacyOrders);
        var upgraded = orders();

        migrate();

        assertThat(orders()).as("재실행 무변화").isEqualTo(upgraded);
        assertThat(shape(legacy)).isEqualTo(freshShape);
    }

    @Test
    void upgradedConstraintsAcceptTheNewReasonAndRejectASecondHolderOrAHoldingExclusion() throws Exception {
        seedLegacyBatches();
        migrate();

        assertThat(insertExclusion(2101, NEW_BATCH, NEW_ORDER, "IN_ANOTHER_BATCH")).isEqualTo(1);
        assertThat(insertTarget(2102, NEW_BATCH, EXCLUDED_ORDER, EXCLUDED_ORDER)).as("제외 행만 있던 주문은 새로 점유한다").isEqualTo(1);
        assertThat(insertTarget(2103, TIE_SMALL_BATCH, SINGLE_ORDER, null)).as("점유 없는 대상 행(닫힌 묶음 모양)은 받는다").isEqualTo(1);
        assertThatThrownBy(() -> insertTarget(2104, TIE_SMALL_BATCH, REPEATED_ORDER, REPEATED_ORDER)).as("열린 묶음 두 개가 같은 주문을 점유")
            .isInstanceOf(DataIntegrityViolationException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo(OPEN_ORDER_KEY));
        assertThatThrownBy(() -> legacy.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, exclusion_reason, "
            + "open_order_id) values (2105, now(), now(), ?, ?, 'IN_ANOTHER_BATCH', ?)", OLD_BATCH, NEW_ORDER + 1, NEW_ORDER + 1)).as("제외 행의 점유")
            .isInstanceOf(DataIntegrityViolationException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo(OPEN_ORDER_CHECK));
        assertThatThrownBy(() -> insertTarget(2106, OLD_BATCH, NEW_ORDER + 2, NEW_ORDER + 3)).as("다른 주문 아이디로 점유")
            .isInstanceOf(DataIntegrityViolationException.class)
            .satisfies(exception -> assertThat(ConstraintViolations.constraintNameOf(exception)).isEqualTo(OPEN_ORDER_CHECK));
        assertThatThrownBy(() -> insertExclusion(2107, OLD_BATCH, NEW_ORDER + 4, "SOMETHING_ELSE")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void emptyTablesUpgradeToTheFreshShape() throws Exception {
        migrate();
        assertThat(shape(legacy)).isEqualTo(freshShape);
        assertThat(orders()).isEmpty();
        migrate();
        assertThat(shape(legacy)).isEqualTo(freshShape);
    }

    /**
     * dev 처럼 새 앱이 먼저 떠 ddl-auto update 가 칼럼 · 유일 키만 더하고 점유 행을 쓴 뒤에도 스크립트를 그대로 돌린다. 그 뒤 이전 버전 인스턴스가 점유 없이 쓴
     * 더 늦은 묶음의 행이 있어도 이미 점유된 주문은 건너뛴다 — 그 행은 사후 점검 ②에 남고 재실행으로 고쳐지지 않는다(현장 공지 · 수동 판정).
     */
    @Test
    void columnAndKeyAddedByHibernateUpdateBeforeTheScriptAreKept() throws Exception {
        seedLegacyBatches();
        legacy.execute("alter table delivery.picking_order add column open_order_id bigint");
        legacy.execute("alter table delivery.picking_order add constraint " + OPEN_ORDER_KEY + " unique (open_order_id)");
        legacy.execute("alter table delivery.picking_batch add column closed_at timestamp(6) with time zone");
        assertThat(insertTarget(2101, NEW_BATCH, SINGLE_ORDER, SINGLE_ORDER)).isEqualTo(1);
        assertThat(insertTarget(2102, TIE_LARGE_BATCH, SINGLE_ORDER, null)).isEqualTo(1);

        migrate();

        assertThat(shape(legacy)).isEqualTo(freshShape);
        assertThat(holders()).as("새 앱이 먼저 점유한 주문은 backfill 이 건너뛴다").containsExactly(
            Map.of("order_id", REPEATED_ORDER, "batch_id", NEW_BATCH),
            Map.of("order_id", TIED_ORDER, "batch_id", TIE_LARGE_BATCH),
            Map.of("order_id", SINGLE_ORDER, "batch_id", NEW_BATCH));
        assertThat(legacy.queryForList(UNHELD_TARGETS)).isEmpty();
        var late = Map.<String, Object>of("batch_id", TIE_LARGE_BATCH, "order_id", SINGLE_ORDER, "holding_batch_id", NEW_BATCH);
        assertThat(legacy.queryForList(LATE_UNHELD_TARGETS)).containsExactly(late);

        migrate();

        assertThat(legacy.queryForList(LATE_UNHELD_TARGETS)).as("재실행으로 고쳐지지 않는다").containsExactly(late);
    }

    /**
     * 닫기를 쓰기 시작한 뒤의 재실행 — 닫힌 묶음의 행도, 닫힌 묶음에 담겼던 주문의 밀린 행도 점유로 올리지 않는다(밀린 묶음은 옛 스냅숏이다).
     * 그런 밀린 행은 사후 점검 ①에 남는 정상 상태다 — 밀린 묶음을 닫고 새 묶음으로 다시 담는다. 닫힌 묶음과 무관한 주문(되돌린 동안 이전 버전이 점유 없이
     * 만든 행)은 재실행이 그대로 점유로 올린다. closed_at 만 손으로 채운 묶음은 점검 ③에 남고 스크립트가 고치지 않는다.
     */
    @Test
    void rerunAfterClosingDoesNotPromoteLaggingRowsOfClosedOrders() throws Exception {
        seedLegacyBatches();
        migrate();
        closeLikeTheApplication(NEW_BATCH);
        // 닫힌 묶음과 무관한 주문 — 이전 버전이 점유 없이 담았다
        assertThat(insertTarget(2101, TIE_SMALL_BATCH, NEW_ORDER, null)).isEqualTo(1);
        var laggingOfClosed = Map.<String, Object>of("order_id", REPEATED_ORDER, "batch_id", OLD_BATCH);
        assertThat(legacy.queryForList(UNHELD_TARGETS)).containsExactlyInAnyOrder(laggingOfClosed,
            Map.of("order_id", NEW_ORDER, "batch_id", TIE_SMALL_BATCH));
        var closedBatches = batches();
        var closedOrders = orders();

        migrate();

        assertThat(holders()).containsExactly(
            Map.of("order_id", TIED_ORDER, "batch_id", TIE_LARGE_BATCH),
            Map.of("order_id", SINGLE_ORDER, "batch_id", OLD_BATCH),
            Map.of("order_id", NEW_ORDER, "batch_id", TIE_SMALL_BATCH));
        assertThat(legacy.queryForList("select open_order_id from delivery.picking_order where order_id = ?", Long.class, REPEATED_ORDER))
            .as("닫힌 묶음의 행도, 그 주문의 밀린 행(2001)도 올리지 않는다").containsOnlyNulls();
        assertThat(orders()).as("올라간 행(2101) 말고는 그대로다").filteredOn(row -> !Long.valueOf(2101).equals(row.get("id")))
            .isEqualTo(closedOrders.stream().filter(row -> !Long.valueOf(2101).equals(row.get("id"))).toList());
        assertThat(batches()).isEqualTo(closedBatches);
        assertThat(legacy.queryForList(UNHELD_TARGETS)).as("닫힌 묶음에 담겼던 주문의 밀린 행은 ①에 남는다(정상)").containsExactly(laggingOfClosed);
        assertThat(legacy.queryForList(LATE_UNHELD_TARGETS)).isEmpty();
        assertThat(legacy.queryForList(CLOSED_BUT_HELD)).isEmpty();
        assertThat(shape(legacy)).isEqualTo(freshShape);

        // closed_at 만 채우면 점유가 남는다 — 점검 ③ 이 잡고, 재실행은 고치지 않는다
        legacy.update("update delivery.picking_batch set closed_at = ? where id = ?", Timestamp.from(CLOSED_AT), TIE_LARGE_BATCH);
        var manual = Map.<String, Object>of("batch_id", TIE_LARGE_BATCH, "order_id", TIED_ORDER);
        assertThat(legacy.queryForList(CLOSED_BUT_HELD)).containsExactly(manual);
        migrate();
        assertThat(legacy.queryForList(CLOSED_BUT_HELD)).containsExactly(manual);
    }

    /** PR-A 스크립트만 돌린 dev · local(closed_at 없음)에 합친 스크립트를 한 번 더 돌린다 — 점유는 그대로이고 모양만 따라온다. */
    @Test
    void scriptRerunOnThePrAStateAddsOnlyTheClosedAtColumn() throws Exception {
        seedLegacyBatches();
        migrate();
        legacy.execute("alter table delivery.picking_batch drop column closed_at");
        assertThat(shape(legacy)).isNotEqualTo(freshShape);
        var prAOrders = orders();

        migrate();

        assertThat(shape(legacy)).isEqualTo(freshShape);
        assertThat(orders()).isEqualTo(prAOrders);
    }

    @Test
    void closedAtOfAnotherTypeIsRefusedBeforeAnyChange() throws Exception {
        seedLegacyBatches();
        legacy.execute("alter table delivery.picking_batch add column closed_at timestamp");

        assertRefusedWithoutChange();
    }

    @Test
    void missingNamedReasonCheckIsRefusedBeforeAnyChange() throws Exception {
        seedLegacyBatches();
        legacy.execute("alter table delivery.picking_order rename constraint picking_order_exclusion_reason_check to picking_order_reason_check_old");

        assertRefusedWithoutChange();
    }

    @Test
    void anotherCheckOnTheReasonColumnIsRefusedBeforeAnyChange() throws Exception {
        seedLegacyBatches();
        legacy.execute("alter table delivery.picking_order add constraint picking_order_exclusion_reason_check1 check (exclusion_reason <> 'NO_ORDER_ITEMS')");

        assertRefusedWithoutChange();
    }

    @Test
    void openOrderIdOfAnotherTypeIsRefusedBeforeAnyChange() throws Exception {
        seedLegacyBatches();
        legacy.execute("alter table delivery.picking_order add column open_order_id integer");

        assertRefusedWithoutChange();
    }

    private void assertRefusedWithoutChange() throws Exception {
        var before = orders();
        var legacyShape = shape(legacy);

        assertThatThrownBy(this::migrate).isInstanceOfSatisfying(SQLException.class, failure -> assertThat(failure.getSQLState()).isEqualTo("P0001"));

        assertThat(orders()).isEqualTo(before);
        assertThat(shape(legacy)).isEqualTo(legacyShape).extracting(row -> row.get("definition")).noneMatch(definition -> String.valueOf(definition)
            .contains("IN_ANOTHER_BATCH"));
    }

    private void seedLegacyBatches() {
        for (var batch : List.of(Map.entry(OLD_BATCH, OLD_AT), Map.entry(NEW_BATCH, NEW_AT), Map.entry(TIE_SMALL_BATCH, TIE_AT),
            Map.entry(TIE_LARGE_BATCH, TIE_AT))) {
            legacy.update("insert into delivery.picking_batch (id, created_at, updated_at, check_count, version) values (?, ?, ?, 2, 3)", batch.getKey(),
                Timestamp.from(batch.getValue()), Timestamp.from(batch.getValue()));
        }
        insertLegacyTarget(2001, OLD_BATCH, REPEATED_ORDER);
        insertLegacyTarget(2002, NEW_BATCH, REPEATED_ORDER);
        insertExclusion(2003, TIE_LARGE_BATCH, REPEATED_ORDER, "ALREADY_SHIPPED");
        // 같은 시각 두 묶음 — 행 아이디는 작은 묶음 쪽이 크다(행 아이디로 고르지 않는다)
        insertLegacyTarget(2004, TIE_LARGE_BATCH, TIED_ORDER);
        insertLegacyTarget(2005, TIE_SMALL_BATCH, TIED_ORDER);
        insertLegacyTarget(2006, OLD_BATCH, SINGLE_ORDER);
        insertExclusion(2007, OLD_BATCH, EXCLUDED_ORDER, "PAYMENT_PENDING");
    }

    private void insertLegacyTarget(long id, long batchId, long orderId) {
        legacy.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, order_status, country_code) "
            + "values (?, now(), now(), ?, ?, 'PREPARING', 'KR')", id, batchId, orderId);
    }

    private int insertTarget(long id, long batchId, long orderId, Long openOrderId) {
        return legacy.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, order_status, country_code, open_order_id) "
            + "values (?, now(), now(), ?, ?, 'PREPARING', 'KR', ?)", id, batchId, orderId, openOrderId);
    }

    private int insertExclusion(long id, long batchId, long orderId, String reason) {
        return legacy.update("insert into delivery.picking_order (id, created_at, updated_at, batch_id, order_id, exclusion_reason) "
            + "values (?, now(), now(), ?, ?, ?)", id, batchId, orderId, reason);
    }

    private static List<Map<String, Object>> holders() {
        return legacy.queryForList("select order_id, batch_id from delivery.picking_order where open_order_id is not null order by order_id");
    }

    /**
     * 앱의 닫기와 같은 모양의 쓰기 — 머리 행에 닫은 시각 · 버전, 이 묶음의 점유 행을 닫은 시각으로 푼다(앱은 한 트랜잭션이다). 머리 행의 updated_at 은 앱에서는
     * JPA 감사({@code @LastModifiedDate})가 채우므로 닫은 시각과 다를 수 있다 — 여기서는 같은 값으로 둔다(이 시험은 두 값이 같은지에 기대지 않는다).
     */
    private void closeLikeTheApplication(long batchId) {
        legacy.update("update delivery.picking_batch set closed_at = ?, updated_at = ?, version = version + 1 where id = ?", Timestamp.from(CLOSED_AT),
            Timestamp.from(CLOSED_AT), batchId);
        legacy.update("update delivery.picking_order set open_order_id = null, updated_at = ? where batch_id = ? and open_order_id is not null",
            Timestamp.from(CLOSED_AT), batchId);
    }

    /** #742 이전 칼럼만 본다 — closed_at 은 따로 본다. */
    private static List<Map<String, Object>> batches() {
        return legacy.queryForList("select id, created_at, updated_at, check_count, version from delivery.picking_batch order by id");
    }

    private static List<Map<String, Object>> orders() {
        return legacy.queryForList("select * from delivery.picking_order order by id");
    }

    private static List<Map<String, Object>> ordersWithoutOpenOrderId() {
        return legacy.queryForList("select id, created_at, updated_at, batch_id, country_code, exclusion_reason, order_id, order_status "
            + "from delivery.picking_order order by id");
    }

    private static String currentDatabase(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select current_database()", String.class);
    }

    private static List<Map<String, Object>> shape(JdbcTemplate jdbc) {
        return jdbc.queryForList(SHAPE);
    }

    private static DataSource database(PostgreSQLContainer postgres, String name) {
        return new DriverManagerDataSource(postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/" + name), postgres.getUsername(),
            postgres.getPassword());
    }

    private void migrate() throws Exception {
        String sql;
        try (var input = getClass().getClassLoader().getResourceAsStream(SCRIPT)) {
            assertThat(input).isNotNull();
            sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        // 운영 스크립트의 BEGIN/COMMIT 과 DO $$ 블록이 한 물리 커넥션의 한 문장 묶음으로 돌아야 한다(psql -f 와 같다).
        try (var connection = legacySource.getConnection(); var statement = connection.createStatement()) {
            try {
                statement.execute(sql);
            } catch (SQLException failure) {
                statement.execute("rollback");
                throw failure;
            }
        }
    }
}
