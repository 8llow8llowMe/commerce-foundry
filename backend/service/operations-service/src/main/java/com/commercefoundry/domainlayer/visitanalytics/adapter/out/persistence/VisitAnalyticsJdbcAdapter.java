package com.commercefoundry.domainlayer.visitanalytics.adapter.out.persistence;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.VisitAnalyticsStore;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitCountryVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitDailyViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageDwellQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitPageViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitProductViewsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitReferrerVisitsQueryResult;
import com.commercefoundry.domainlayer.visitanalytics.application.port.out.query.VisitUtmVisitsQueryResult;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 방문 분석 영속 어댑터 — 영수증의 유일성 판정과 카운트 증분을 같은 트랜잭션에 두려고 PostgreSQL 충돌 무시 쓰기(H2 PostgreSQL 모드 호환)를 쓴다.
 * 카운트 행은 "0 으로 넣기(충돌 무시) → 더하기" 두 문장으로 올린다. 기본 키에 null 을 둘 수 없는 칸(직접 유입 · 빠진 UTM)은 빈 문자열로 적고 읽을 때 null 로 되돌린다.
 */
@Repository
@RequiredArgsConstructor
public class VisitAnalyticsJdbcAdapter implements VisitAnalyticsStore {

    private static final int TOP_LIMIT = 20;
    private static final String NONE = "";
    /** 하루 상한을 넘은 출처 · UTM 조합을 모으는 "기타" 줄 — 호스트 · UTM 검증 규칙상 실제 값으로 올 수 없는 문자다. */
    public static final String OVERFLOW = "*";
    /** 하루에 따로 세는 출처 호스트 · UTM 조합 수 상한 — 넘으면 "기타"로 모아 400일 보존 표가 무작위 값으로 부풀지 않게 한다. 동시 수집으로 조금 넘을 수 있다. */
    static final int MAX_REFERRER_HOSTS_PER_DAY = 2000;
    static final int MAX_UTM_COMBINATIONS_PER_DAY = 1000;

    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    @Override
    @Transactional
    public void recordProductView(UUID eventId, long productId, LocalDate day) {
        if (!claim(eventId, day)) {
            return;
        }

        jdbc.update("""
            insert into operations.visit_product_daily (visit_day, product_id, view_count)
            values (?, ?, 0) on conflict do nothing
            """, day, productId);
        entityManager.createQuery("""
            update VisitProductDailyEntity counter
               set counter.viewCount = counter.viewCount + 1
             where counter.visitDay = :day and counter.productId = :productId
            """).setParameter("day", day).setParameter("productId", productId).executeUpdate();
    }

    @Override
    @Transactional
    public void recordPageView(UUID eventId, LocalDate day, VisitPage page, boolean landing, String referrerHost, VisitUtm utm, VisitCountry country) {
        if (!claim(eventId, day)) {
            return;
        }

        int landed = landing ? 1 : 0;
        jdbc.update("""
            insert into operations.visit_page_daily (visit_day, page, view_count, landing_count)
            values (?, ?, 0, 0) on conflict do nothing
            """, day, page.name());
        jdbc.update("""
            update operations.visit_page_daily
               set view_count = view_count + 1, landing_count = landing_count + ?
             where visit_day = ? and page = ?
            """, landed, day, page.name());
        if (!landing) {
            return;
        }
        if (country != null) {
            // 국가는 ISO 목록(약 250개)과 미확인 한 줄로 유한하다 — 출처 · UTM 과 달리 "기타" 상한이 필요 없다. UTM 이 없어도 세도록 아래 조기 반환보다 앞에 둔다
            String code = VisitCountry.isSupported(country.code()) ? country.code() : NONE;
            jdbc.update("""
                insert into operations.visit_country_daily (visit_day, country_code, landing_count)
                values (?, ?, 0) on conflict do nothing
                """, day, code);
            jdbc.update("""
                update operations.visit_country_daily set landing_count = landing_count + 1
                 where visit_day = ? and country_code = ?
                """, day, code);
        }

        String host = referrerHost == null ? NONE : referrerHost;
        if (!incrementReferrer(day, host)) {
            // 처음 보는 출처다 — 하루 종류 수가 상한에 닿았으면 "기타"로 모은다(무작위 값으로 표를 부풀리는 공격 방어). 직접 유입은 늘 제 줄에 센다
            Long known = jdbc.queryForObject("select count(*) from operations.visit_referrer_daily where visit_day = ?", Long.class, day);
            String key = host.isEmpty() || known == null || known < MAX_REFERRER_HOSTS_PER_DAY ? host : OVERFLOW;
            jdbc.update("""
                insert into operations.visit_referrer_daily (visit_day, referrer_host, landing_count)
                values (?, ?, 0) on conflict do nothing
                """, day, key);
            incrementReferrer(day, key);
        }
        if (utm == null || (utm.source() == null && utm.medium() == null && utm.campaign() == null)) {
            return;
        }

        String source = orNone(utm.source());
        String medium = orNone(utm.medium());
        String campaign = orNone(utm.campaign());
        if (!incrementUtm(day, source, medium, campaign)) {
            Long known = jdbc.queryForObject("select count(*) from operations.visit_utm_daily where visit_day = ?", Long.class, day);
            boolean full = known != null && known >= MAX_UTM_COMBINATIONS_PER_DAY;
            String keySource = full ? OVERFLOW : source;
            String keyMedium = full ? OVERFLOW : medium;
            String keyCampaign = full ? OVERFLOW : campaign;
            jdbc.update("""
                insert into operations.visit_utm_daily (visit_day, utm_source, utm_medium, utm_campaign, landing_count)
                values (?, ?, ?, ?, 0) on conflict do nothing
                """, day, keySource, keyMedium, keyCampaign);
            incrementUtm(day, keySource, keyMedium, keyCampaign);
        }
    }

    /** 있는 출처 줄에 유입 1을 더한다 — 줄이 없으면 false. */
    private boolean incrementReferrer(LocalDate day, String host) {
        return jdbc.update("""
            update operations.visit_referrer_daily set landing_count = landing_count + 1
             where visit_day = ? and referrer_host = ?
            """, day, host) > 0;
    }

    /** 있는 UTM 조합 줄에 유입 1을 더한다 — 줄이 없으면 false. */
    private boolean incrementUtm(LocalDate day, String source, String medium, String campaign) {
        return jdbc.update("""
            update operations.visit_utm_daily set landing_count = landing_count + 1
             where visit_day = ? and utm_source = ? and utm_medium = ? and utm_campaign = ?
            """, day, source, medium, campaign) > 0;
    }

    @Override
    @Transactional
    public void recordDwell(UUID eventId, LocalDate day, VisitPage page, int seconds) {
        if (!claim(eventId, day)) {
            return;
        }

        jdbc.update("""
            insert into operations.visit_dwell_daily (visit_day, page, dwell_seconds, sample_count)
            values (?, ?, 0, 0) on conflict do nothing
            """, day, page.name());
        jdbc.update("""
            update operations.visit_dwell_daily set dwell_seconds = dwell_seconds + ?, sample_count = sample_count + 1
             where visit_day = ? and page = ?
            """, seconds, day, page.name());
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitProductViewsQueryResult> topProducts(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.productId, sum(counter.viewCount)
              from VisitProductDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.productId
             order by sum(counter.viewCount) desc, counter.productId asc
            """, VisitProductViewsQueryResult.class).setParameter("from", from).setParameter("to", to).setMaxResults(TOP_LIMIT).getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitDailyViewsQueryResult> dailyProduct(long productId, LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.visitDay, counter.viewCount
              from VisitProductDailyEntity counter
             where counter.productId = :productId and counter.visitDay between :from and :to
             order by counter.visitDay
            """, VisitDailyViewsQueryResult.class).setParameter("productId", productId).setParameter("from", from).setParameter("to", to).getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitPageViewsQueryResult> pageViews(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.page, sum(counter.viewCount), sum(counter.landingCount)
              from VisitPageDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.page
            """, VisitPageViewsQueryResult.class).setParameter("from", from).setParameter("to", to).getResultList();
    }

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public List<VisitCountryVisitsQueryResult> countryVisits(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.countryCode, sum(counter.landingCount)
              from VisitCountryDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.countryCode
            having sum(counter.landingCount) > 0
             order by case when counter.countryCode = '' then 1 else 0 end,
                      sum(counter.landingCount) desc, counter.countryCode asc
            """, VisitCountryVisitsQueryResult.class)
            .setParameter("from", from).setParameter("to", to).getResultList()
            .stream().map(row -> new VisitCountryVisitsQueryResult(orNull(row.countryCode()), row.visits())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitPageDwellQueryResult> pageDwell(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.page, sum(counter.dwellSeconds), sum(counter.sampleCount)
              from VisitDwellDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.page
            """, VisitPageDwellQueryResult.class).setParameter("from", from).setParameter("to", to).getResultList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitReferrerVisitsQueryResult> topReferrers(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.referrerHost, sum(counter.landingCount)
              from VisitReferrerDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.referrerHost
             order by sum(counter.landingCount) desc, counter.referrerHost asc
            """, VisitReferrerVisitsQueryResult.class).setParameter("from", from).setParameter("to", to).setMaxResults(TOP_LIMIT).getResultList()
            .stream().map(row -> new VisitReferrerVisitsQueryResult(orNull(row.host()), row.visits())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisitUtmVisitsQueryResult> topUtm(LocalDate from, LocalDate to) {
        return entityManager.createQuery("""
            select counter.utmSource, counter.utmMedium, counter.utmCampaign, sum(counter.landingCount)
              from VisitUtmDailyEntity counter
             where counter.visitDay between :from and :to
             group by counter.utmSource, counter.utmMedium, counter.utmCampaign
             order by sum(counter.landingCount) desc, counter.utmSource asc, counter.utmMedium asc, counter.utmCampaign asc
            """, VisitUtmVisitsQueryResult.class).setParameter("from", from).setParameter("to", to).setMaxResults(TOP_LIMIT).getResultList()
            .stream().map(row -> new VisitUtmVisitsQueryResult(orNull(row.source()), orNull(row.medium()), orNull(row.campaign()), row.visits())).toList();
    }

    @Override
    @Transactional
    public void purgeBefore(LocalDate receiptCutoff, LocalDate aggregateCutoff) {
        entityManager.createQuery("delete from VisitEventReceiptEntity receipt where receipt.visitDay < :cutoff")
            .setParameter("cutoff", receiptCutoff).executeUpdate();
        for (String entity : List.of("VisitProductDailyEntity", "VisitPageDailyEntity", "VisitDwellDailyEntity", "VisitReferrerDailyEntity",
            "VisitUtmDailyEntity")) {
            entityManager.createQuery("delete from " + entity + " counter where counter.visitDay < :cutoff")
                .setParameter("cutoff", aggregateCutoff).executeUpdate();
        }
    }

    @Override
    @Transactional
    public void purgeCountryBefore(LocalDate aggregateCutoff) {
        entityManager.createQuery("delete from VisitCountryDailyEntity counter where counter.visitDay < :cutoff")
            .setParameter("cutoff", aggregateCutoff).executeUpdate();
    }

    /** 이 이벤트를 처음 받았는가 — 같은 UUID 의 재전송 · 동시 중복은 한 번만 true 다. */
    private boolean claim(UUID eventId, LocalDate day) {
        return jdbc.update("""
            insert into operations.visit_event_receipt (event_id, visit_day)
            values (?, ?) on conflict do nothing
            """, eventId, day) > 0;
    }

    private static String orNone(String value) {
        return value == null ? NONE : value;
    }

    private static String orNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
