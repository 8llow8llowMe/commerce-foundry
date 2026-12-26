import { describe, expect, it } from 'vitest';
import { permissionsOf } from '@/lib/auth/permissions';
import {
  DEFAULT_FINDING_QUERY,
  findingSourceHref,
  findingsApiPath,
  findingsHref,
  hasFindingFilter,
  parseFindingQuery,
} from './query';

describe('parseFindingQuery', () => {
  it('허용 값만 읽고 나머지는 기본값(확인 필요 · 전체 · 첫 페이지)이다', () => {
    expect(parseFindingQuery({})).toEqual(DEFAULT_FINDING_QUERY);
    expect(parseFindingQuery({ status: 'RESOLVED', type: 'UNRESOLVED_RETURN', page: '3' })).toEqual(
      { status: 'RESOLVED', type: 'UNRESOLVED_RETURN', page: 3 },
    );
    expect(
      parseFindingQuery({ status: ['EXPIRED', 'OPEN'], type: 'REPEATED_CANCELLATION' }),
    ).toEqual({ status: 'EXPIRED', type: 'REPEATED_CANCELLATION', page: 0 });
    expect(parseFindingQuery({ status: 'open', type: 'UNKNOWN_KIND', page: '-1' })).toEqual(
      DEFAULT_FINDING_QUERY,
    );
    for (const type of ['HIGH_VALUE_ORDER', 'SHARED_SHIPPING_ADDRESS', 'PAYMENT_FAILURE_SPIKE']) {
      expect(parseFindingQuery({ type })).toEqual({ ...DEFAULT_FINDING_QUERY, type });
    }
    expect(parseFindingQuery({ page: '1234567' }).page).toBe(0);
    expect(parseFindingQuery({ page: '1e3' }).page).toBe(0);
  });
});

describe('findingsHref · findingsApiPath', () => {
  it('화면 주소는 기본값을 빼고, BFF 경로는 상태 · 페이지 · 크기를 늘 보낸다', () => {
    expect(findingsHref(DEFAULT_FINDING_QUERY)).toBe('/assistant/findings');
    expect(findingsHref({ status: 'RESOLVED', type: 'PAYMENT_UNKNOWN_STUCK', page: 2 })).toBe(
      '/assistant/findings?status=RESOLVED&type=PAYMENT_UNKNOWN_STUCK&page=2',
    );
    expect(findingsApiPath(DEFAULT_FINDING_QUERY)).toBe(
      '/api/v1/admin/assistant/findings?status=OPEN&page=0&size=20',
    );
    expect(findingsApiPath({ status: 'EXPIRED', type: 'OVERDUE_FULFILLMENT', page: 1 })).toBe(
      '/api/v1/admin/assistant/findings?status=EXPIRED&type=OVERDUE_FULFILLMENT&page=1&size=20',
    );
  });

  it('조건 초기화는 상태나 종류가 기본값이 아닐 때만이다(페이지는 보지 않는다)', () => {
    expect(hasFindingFilter(DEFAULT_FINDING_QUERY)).toBe(false);
    expect(hasFindingFilter({ ...DEFAULT_FINDING_QUERY, page: 4 })).toBe(false);
    expect(hasFindingFilter({ ...DEFAULT_FINDING_QUERY, status: 'RESOLVED' })).toBe(true);
    expect(hasFindingFilter({ ...DEFAULT_FINDING_QUERY, type: 'UNRESOLVED_RETURN' })).toBe(true);
  });
});

describe('findingSourceHref', () => {
  it('서버 linkPath 의 /admin 접두어를 떼고 쿼리 문자열을 둔다', () => {
    const owner = permissionsOf('OWNER');
    expect(findingSourceHref('/admin/orders/101', owner, 'OWNER')).toBe('/orders/101');
    expect(findingSourceHref('/admin/payments?status=UNKNOWN', owner, 'OWNER')).toBe(
      '/payments?status=UNKNOWN',
    );
    expect(findingSourceHref('/admin/payments?status=FAILED', owner, 'OWNER')).toBe(
      '/payments?status=FAILED',
    );
    expect(findingSourceHref('/admin/claims?type=CANCELLATION', owner, 'OWNER')).toBe(
      '/claims?type=CANCELLATION',
    );
  });

  it('null · 외부 · 쓸 수 없는 경로는 링크를 두지 않는다', () => {
    for (const link of [null, '', 'https://evil.test/x', '//evil.test', '/admin/api/v1/x']) {
      expect(findingSourceHref(link, null, null)).toBeNull();
    }
  });

  it('지금 역할로 들어갈 수 없는 원천 화면은 링크를 두지 않고, 역할을 모르면 거르지 않는다', () => {
    expect(
      findingSourceHref('/admin/payments?status=UNKNOWN', permissionsOf('MANAGER'), 'MANAGER'),
    ).toBeNull();
    expect(findingSourceHref('/admin/orders/101', permissionsOf('STAFF'), 'STAFF')).toBe(
      '/orders/101',
    );
    expect(findingSourceHref('/admin/payments?status=UNKNOWN', null, null)).toBe(
      '/payments?status=UNKNOWN',
    );
  });
});
