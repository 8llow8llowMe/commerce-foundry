package com.commercefoundry.domainlayer.order.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo.Group;
import com.commercefoundry.domainlayer.order.application.port.in.SharedShippingAddressGroupUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.SharedShippingAddressGroupQueryPort.GroupQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import jakarta.persistence.EntityManagerFactory;
import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * H2 · PostgreSQL 에서 같게 확인하는 같은 배송지 묶음 계약 (#224) — 실제 Processor(읽기 전용 새 트랜잭션) · QueryDSL · DB 다.
 * 서로 다른 회원 수, 배송지 비교 규칙, 결제된 적 있는 상태, 주문 생성 시각 창, 묶음을 쪼개지 않는 keyset, 배송지 · 회원 비노출을 본다. 값은 모두 가짜다.
 */
@ExtendWith(OutputCaptureExtension.class)
public abstract class SharedShippingAddressGroupQueryContract {

    protected static final Instant NOW = Instant.parse("2026-12-01T00:00:00.123456Z");
    protected static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    protected static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00.123456Z");
    private static final Instant LAST_MICROSECOND = CUTOFF.minus(1, ChronoUnit.MICROS);

    /** 가짜 배송지. 상세 주소만 바꿔 다른 곳을 만든다. */
    protected static final Address HOME = new Address("KR", "00000", "Synthetic-ro 1", "101-1", null, null);
    private static final Address ABROAD = new Address("US", "00000", "1 Synthetic St", "Apt 1", "Testville", "TS");

    /** 원천이 고르는 상태(결제가 확인된 적 있음)와 고르지 않는 상태. */
    private static final EnumSet<OrderStatus> PAID_ONCE = EnumSet.of(OrderStatus.PAID, OrderStatus.MAKING, OrderStatus.PREPARING, OrderStatus.SHIPPING,
        OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED, OrderStatus.CANCEL_REQUESTED, OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED);
    private static final EnumSet<OrderStatus> EXCLUDED = EnumSet.of(OrderStatus.PENDING_PAYMENT, OrderStatus.EXPIRED, OrderStatus.CANCELED);

    @Autowired protected SharedShippingAddressGroupUseCase useCase;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void clearFixtures() {
        jdbc.update("delete from orders.order_shipping_address");
        jdbc.update("delete from orders.orders");
    }

    @Test
    void countsDistinctMembersNotOrdersAndDescribesTheWholeGroup() {
        order(103, 1, FROM.plusSeconds(30), HOME);
        order(102, 1, FROM.plusSeconds(40), HOME);
        order(104, 1, FROM.plusSeconds(10), HOME);
        assertThat(read(3, 0, 50).groups()).as("같은 회원의 주문 여러 건은 한 명이다").isEmpty();

        order(105, 2, FROM.plusSeconds(20), HOME);
        order(106, 3, FROM.plusSeconds(50), HOME.withLine2("101-2"));
        assertThat(read(3, 0, 50).groups()).as("주문 네 건이어도 회원은 두 명이다").isEmpty();

        order(107, 4, FROM.plusSeconds(35), HOME);
        Statistics statistics = resetStatistics();

        // 대표 주문은 가장 작은 주문 아이디(생성 시각 순이 아니다), 마지막 주문 시각은 묶음 전체의 최댓값이다.
        assertPage(read(3, 0, 50), false, new Group(102, 3, FROM.plusSeconds(40)));
        assertThat(statistics.getPrepareStatementCount()).as("집계 한 문장").isOne();
        assertThat(statistics.getEntityLoadCount()).as("엔티티(배송지)를 올리지 않는 집계").isZero();
        assertThat(read(4, 0, 50).groups()).isEmpty();
    }

    @Test
    void treatsAddressesThatDifferOnlyInCaseOrSpacesAsTheSamePlaceAndIgnoresTheRecipient() {
        order(201, 1, FROM, HOME);
        order(202, 2, FROM, new Address("KR", " 000 00 ", " SYNTHETIC-RO  1 ", "101 - 1", null, null));
        order(203, 3, FROM, new Address("KR", "00000", "synthetic-ro1", "101-1", "", " "));

        order(204, 1, FROM, ABROAD);
        order(205, 2, FROM, new Address("US", "00000", "1 SYNTHETIC ST", "apt1", "TEST VILLE", "ts"));
        order(206, 3, FROM, new Address("US", "0 0000", "1synthetic st", "APT 1", "testville", "T S"));

        // 받는 분 이름 · 연락처 · 배송 메모는 픽스처가 주문마다 다르게 넣는다.
        assertPage(read(3, 0, 50), false, new Group(201, 3, FROM), new Group(204, 3, FROM));
    }

    @Test
    void treatsAMissingDetailAddressAsEmptyButNotAsAnotherDetailAddress() {
        order(301, 1, FROM, HOME.withLine2(null));
        order(302, 2, FROM, HOME.withLine2(null));
        order(303, 3, FROM, HOME.withLine2(""));
        order(304, 4, FROM, HOME);

        assertPage(read(3, 0, 50), false, new Group(301, 3, FROM));
    }

    @Test
    void separatesPlacesThatDifferInAnyComparedPart() {
        // 주소마다 회원 두 명 — 하한(3)에는 못 미치지만 어느 두 주소라도 하나로 묶이면 네 명이 되어 걸린다.
        long id = 401;
        for (var address : new Address[] {ABROAD, ABROAD.withLine2("Apt 2"), ABROAD.withLine2(null),
            new Address("CA", "00000", "1 Synthetic St", "Apt 1", "Testville", "TS"),
            new Address("US", "00001", "1 Synthetic St", "Apt 1", "Testville", "TS"),
            new Address("US", null, "1 Synthetic St", "Apt 1", "Testville", "TS"),
            new Address("US", "00000", "2 Synthetic St", "Apt 1", "Testville", "TS"),
            new Address("US", "00000", "1 Synthetic St", "Apt 1", "Otherville", "TS"),
            new Address("US", "00000", "1 Synthetic St", "Apt 1", "Testville", "TT"),
            // 이어 붙이면 같은 글자가 되는 주소 — 칸마다 따로 비교한다.
            new Address("US", "00000", "1 Synthetic StApt", "1", "Testville", "TS")}) {
            order(id, id, FROM, address);
            order(id + 1, id + 1, FROM, address);
            id += 2;
        }

        assertPage(read(3, 0, 50), false);
    }

    /** 상태가 늘면 여기서 먼저 깨진다 — 결제가 확인된 적 있는 상태인지 정해 질의의 목록과 함께 고친다. */
    @Test
    void readsOnlyOrdersWhosePaymentWasOnceConfirmedAndEveryStatusIsClassified() {
        var classified = EnumSet.copyOf(PAID_ONCE);
        classified.addAll(EXCLUDED);
        assertThat(classified).containsExactlyInAnyOrder(OrderStatus.values());

        var expected = new ArrayList<Group>();
        for (OrderStatus status : OrderStatus.values()) {
            long id = 500 + status.ordinal() * 10L;
            var address = HOME.withLine2(status.name());
            order(id, 1, status, FROM, address);
            order(id + 1, 2, status, FROM, address);
            order(id + 2, 3, status, FROM, address);
            if (PAID_ONCE.contains(status)) {
                expected.add(new Group(id, 3, FROM));
            }
        }

        assertPage(read(3, 0, 50), false, expected.toArray(Group[]::new));
    }

    @Test
    void excludedOrdersNeitherCountNorRepresentTheGroup() {
        order(601, 1, OrderStatus.PENDING_PAYMENT, FROM, HOME);
        order(602, 2, OrderStatus.PAID, FROM, HOME);
        order(603, 3, OrderStatus.CANCELED, FROM.plusSeconds(5), HOME);
        order(604, 4, OrderStatus.DELIVERED, FROM.plusSeconds(1), HOME);
        assertPage(read(3, 0, 50), false);

        order(605, 5, OrderStatus.SHIPPING, FROM, HOME);
        assertPage(read(3, 0, 50), false, new Group(602, 3, FROM.plusSeconds(1)));
        assertPage(read(4, 0, 50), false);
    }

    @Test
    void theNextOrderRepresentsTheGroupOnceTheRepresentativeIsCanceled() {
        order(1001, 1, FROM.plusSeconds(3), HOME);
        order(1002, 2, FROM, HOME);
        order(1003, 3, FROM.plusSeconds(1), HOME);
        order(1004, 4, FROM.plusSeconds(2), HOME);
        assertPage(read(3, 0, 50), false, new Group(1001, 4, FROM.plusSeconds(3)));

        changeStatus(1001, OrderStatus.CANCELED);
        // 같은 배송지지만 대표 주문 · 회원 수 · 마지막 주문 시각이 모두 남은 주문 기준으로 바뀐다.
        assertPage(read(3, 0, 50), false, new Group(1002, 3, FROM.plusSeconds(2)));

        changeStatus(1003, OrderStatus.CANCELED);
        assertPage(read(3, 0, 50), false);
    }

    @Test
    void anEarlierOrderPaidLateTakesOverAsTheRepresentative() {
        order(1101, 4, OrderStatus.PENDING_PAYMENT, FROM, HOME);
        order(1102, 1, FROM.plusSeconds(1), HOME);
        order(1103, 2, FROM.plusSeconds(2), HOME);
        order(1104, 3, FROM.plusSeconds(3), HOME);
        assertPage(read(3, 0, 50), false, new Group(1102, 3, FROM.plusSeconds(3)));

        changeStatus(1101, OrderStatus.PAID);

        // 한 배송지는 여전히 한 묶음이다 — 이전 대표(1102)로는 더 나오지 않는다.
        assertPage(read(3, 0, 50), false, new Group(1101, 4, FROM.plusSeconds(3)));
        assertPage(read(3, 1101, 50), false);
    }

    @Test
    void readsOrdersCreatedFromInclusiveToCutoffExclusive() {
        order(701, 1, FROM.minus(1, ChronoUnit.MICROS), HOME);
        order(702, 2, FROM, HOME);
        order(703, 3, LAST_MICROSECOND, HOME);
        order(704, 4, CUTOFF, HOME);
        assertPage(read(3, 0, 50), false);

        order(705, 5, FROM.plusSeconds(1), HOME);
        assertPage(read(3, 0, 50), false, new Group(702, 3, LAST_MICROSECOND));
        assertPage(read(4, 0, 50), false);
    }

    @Test
    void pagesWholeGroupsByRepresentativeOrderWithoutSplittingThemAtTheCursor() {
        var first = HOME.withLine2("A");
        var second = HOME.withLine2("B");
        var third = HOME.withLine2("C");
        // 묶음의 주문 아이디가 서로 엇갈린다 — 커서를 where 에 넣으면 앞 묶음의 뒷부분(804~809)이 새 묶음으로 다시 나온다.
        order(801, 1, FROM, first);
        order(802, 1, FROM, second);
        order(803, 1, FROM, third);
        order(804, 2, FROM, first);
        order(805, 3, FROM, first);
        order(806, 2, FROM, second);
        order(807, 3, FROM.plusSeconds(1), second);
        order(808, 2, FROM, third);
        order(809, 4, FROM, first);
        order(810, 3, FROM, third);
        // 하한 미만 묶음은 쪽 크기 · 잘림 판정에 끼지 않는다.
        order(800, 1, FROM, HOME.withLine2("below"));
        order(811, 2, FROM, HOME.withLine2("below"));

        var a = new Group(801, 4, FROM);
        var b = new Group(802, 3, FROM.plusSeconds(1));
        var c = new Group(803, 3, FROM);
        assertPage(read(3, 0, 1), true, a);
        assertPage(read(3, 801, 1), true, b);
        assertPage(read(3, 802, 1), false, c);
        assertPage(read(3, 803, 1), false);
        assertPage(read(3, 0, 2), true, a, b);
        assertPage(read(3, 802, 2), false, c);
        assertPage(read(3, 0, 3), false, a, b, c);
        assertPage(read(3, Long.MAX_VALUE, 1), false);
    }

    @Test
    void neverBringsTheAddressRecipientOrMemberOutOfTheDatabase(CapturedOutput output) {
        long memberId = 9_007_199_254_741_777L;
        order(901, memberId, FROM, HOME);
        order(902, memberId + 1, FROM, HOME);
        order(903, memberId + 2, FROM, HOME);

        var page = read(3, 0, 50);

        assertPage(page, false, new Group(901, 3, FROM));
        // 포트가 받는 값은 집계 셋뿐이다. 칸을 더하면 개인정보인지 먼저 따진다.
        assertThat(GroupQueryResult.class.getRecordComponents()).extracting(RecordComponent::getName)
            .containsExactly("representativeOrderId", "memberCount", "lastOrderedAt");
        for (var text : new String[] {page.toString(), output.getAll()}) {
            assertThat(text).doesNotContainIgnoringCase(HOME.line1(), "synthetic-ro1", HOME.line2(), "Synthetic Recipient", "0100000",
                Long.toString(memberId), Long.toString(memberId + 1), Long.toString(memberId + 2));
        }
    }

    @Test
    void rejectsFutureCutoffBeforeReadingAndReturnsAnExplicitEmptyWindow() {
        Statistics statistics = resetStatistics();

        assertThatIllegalArgumentException().isThrownBy(() -> useCase.read(
            new SharedShippingAddressGroupQuery(FROM, NOW.plus(1, ChronoUnit.MICROS), 3, 0, 10)));
        assertThat(statistics.getPrepareStatementCount()).isZero();

        assertPage(useCase.read(new SharedShippingAddressGroupQuery(NOW.minus(Duration.ofDays(31)), NOW, 3, 0, 1)), false);
    }

    private SharedShippingAddressGroupInfo read(int minMembers, long afterOrderId, int limit) {
        return useCase.read(new SharedShippingAddressGroupQuery(FROM, CUTOFF, minMembers, afterOrderId, limit));
    }

    private static void assertPage(SharedShippingAddressGroupInfo page, boolean truncated, Group... groups) {
        assertThat(page.groups()).containsExactly(groups);
        assertThat(page.truncated()).isEqualTo(truncated);
    }

    private Statistics resetStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    protected void order(long id, long memberId, Instant createdAt, Address address) {
        order(id, memberId, OrderStatus.PAID, createdAt, address);
    }

    /** 배송지가 있는 주문 한 건. 금액은 check 제약을 지키는 최소값이고, 받는 분 이름 · 연락처 · 메모는 주문마다 다르다. */
    protected void order(long id, long memberId, OrderStatus status, Instant createdAt, Address address) {
        OffsetDateTime at = createdAt.atOffset(ZoneOffset.UTC);
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            values (?, ?, ?, 1000, 'KRW', ?, ?, 500, 'KRW', 500, 'KRW', false, 1, 0, 'KRW', 'DOMESTIC', ?, ?, 1500, 'KRW', 0)
            """, id, at, at, memberId, at, status.name(), id);
        jdbc.update("""
            insert into orders.order_shipping_address (order_id, created_at, updated_at, recipient_name, recipient_phone, country_code, postal_code,
                address_line1, address_line2, city, state_province, delivery_memo)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, id, at, at, "Synthetic Recipient " + id, "0100000%04d".formatted(id % 10_000), address.country(), address.postalCode(),
            address.line1(), address.line2(), address.city(), address.state(), "memo " + id);
    }

    private void changeStatus(long id, OrderStatus status) {
        assertThat(jdbc.update("update orders.orders set status = ? where id = ?", status.name(), id)).isOne();
    }

    protected record Address(String country, String postalCode, String line1, String line2, String city, String state) {

        protected Address withLine2(String value) {
            return new Address(country, postalCode, line1, value, city, state);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
