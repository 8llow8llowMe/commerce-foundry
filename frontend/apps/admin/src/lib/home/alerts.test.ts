import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import type { NotificationItem } from '@/lib/notification/types';
import { loadHomeAlerts } from './alerts';

const PATH = '/api/v1/admin/notifications?page=0&size=10';
const meta = (code: string, name = code) => ({ code, name, description: '메타데이터 원문' });

function item(id: string, overrides: Partial<NotificationItem> = {}): NotificationItem {
  return {
    notificationId: id,
    kind: meta('JOB_SUCCEEDED', '작업 성공'),
    severity: meta('INFO', '안내'),
    title: '처리 결과를 확인하세요.',
    linkPath: null,
    read: false,
    createdAt: '2026-12-02T10:00:00.123456Z',
    ...overrides,
  };
}

const page = (contents: unknown[]) => ({
  contents,
  page: 0,
  size: 10,
  totalElements: contents.length,
  totalPages: contents.length === 0 ? 0 : 1,
});

describe('loadHomeAlerts', () => {
  it('운영자 역할이 확인되지 않으면 알림을 조회하지 않는다', async () => {
    const load = vi.fn();
    await expect(loadHomeAlerts(null, load)).resolves.toEqual({ kind: 'unknownRole' });
    expect(load).not.toHaveBeenCalled();
  });

  it('운영자 본인 알림 첫 페이지를 캐시 없이 읽고 성공한 빈 목록을 표시한다', async () => {
    const load = vi.fn().mockResolvedValue(page([]));
    await expect(loadHomeAlerts('STAFF', load)).resolves.toEqual({
      kind: 'ready',
      alerts: [],
      canViewAnomalies: false,
    });
    expect(load).toHaveBeenCalledExactlyOnceWith(
      PATH,
      expect.objectContaining({ cache: 'no-store', signal: expect.any(AbortSignal) }),
    );
  });

  it.each([
    { cause: new ApiError('unauthorized', 401, null, '원본 오류'), kind: 'unauthorized' },
    { cause: new ApiError('forbidden', 403, null, '원본 오류'), kind: 'forbidden' },
    { cause: new Error('원본 오류'), kind: 'error' },
  ])('실패 종류를 빈 수신함과 구분하고 원문을 전달하지 않는다 ($kind)', async ({ cause, kind }) => {
    await expect(loadHomeAlerts('OWNER', vi.fn().mockRejectedValue(cause))).resolves.toEqual({
      kind,
    });
  });

  it.each([
    null,
    {},
    { ...page([]), page: 1 },
    { ...page([]), size: 20 },
    { ...page([]), totalPages: -1 },
    { ...page([]), totalElements: '0' },
    { ...page([]), totalElements: Number.MAX_SAFE_INTEGER + 1 },
    page([item('20', { createdAt: '원본 시간 오류' })]),
    page([item('abc')]),
    page([item('20', { title: '  ' })]),
  ])('응답이 계약과 다르면 실패로 표시한다 (%o)', async (response) => {
    await expect(loadHomeAlerts('OWNER', vi.fn().mockResolvedValue(response))).resolves.toEqual({
      kind: 'error',
    });
  });

  it.each(['ADMIN', 'OWNER'] as const)(
    '%s은 순서대로 최근 시스템·개인 알림을 확인한다',
    async (role) => {
      const alerts = [
        {
          ...item('25', {
            kind: meta('ANOMALY', '이상 징후'),
            severity: meta('CRITICAL', '위험'),
            linkPath: '/admin/payments',
          }),
          sourceType: '비공개 출처',
        },
        item('24', { linkPath: '/admin/jobs/42' }),
        item('23', { kind: meta('LOW_STOCK'), linkPath: '/admin/stocks' }),
        item('22', { kind: meta('CS_HANDOFF'), linkPath: '/admin/support/conversations/5' }),
        item('21', { kind: meta('REPORT_READY'), linkPath: '/admin/reports/sales/3' }),
      ];
      const snapshot = await loadHomeAlerts(role, vi.fn().mockResolvedValue(page(alerts)));
      expect(snapshot.kind).toBe('ready');
      if (snapshot.kind !== 'ready') throw new Error('알림 조회 실패');
      expect(snapshot.canViewAnomalies).toBe(true);
      expect(snapshot.alerts.map(({ id, href }) => [id, href])).toEqual([
        ['25', '/payments'],
        ['24', '/jobs/42'],
        ['23', '/stocks'],
        ['22', '/support/conversations/5'],
        ['21', null],
      ]);
      expect(snapshot.alerts[0]).toEqual({
        id: '25',
        title: alerts[0]?.title,
        kind: { code: 'ANOMALY', name: '이상 징후' },
        severity: { code: 'CRITICAL', name: '위험' },
        createdAt: alerts[0]?.createdAt,
        href: '/payments',
      });
      expect(JSON.stringify(snapshot)).not.toMatch(
        /메타데이터 원문|비공개 출처|linkPath|sourceType|"read"/,
      );
    },
  );

  it.each(['ADMIN', 'OWNER'] as const)(
    '%s의 결제·메시징 이상은 서버가 보낸 확인 화면으로만 연결한다',
    async (role) => {
      const kind = meta('ANOMALY', '이상 징후');
      const alerts = [
        item('47', { kind, linkPath: '/admin/payments/refund-reconciliations' }),
        item('46', { kind, linkPath: '/admin/payments' }),
        item('45', { kind, linkPath: '/admin/jobs' }),
        item('44', { kind, linkPath: '/admin/support/conversations' }),
        item('43', { kind, linkPath: '/admin/claims' }),
        item('42', { kind, linkPath: null, title: '주문 만료 이벤트를 점검하세요.' }),
        item('41', { kind, linkPath: '/admin/payments/42' }),
      ];
      const snapshot = await loadHomeAlerts(role, vi.fn().mockResolvedValue(page(alerts)));
      expect(snapshot).toMatchObject({
        kind: 'ready',
        canViewAnomalies: true,
        alerts: [
          { href: '/payments/refund-reconciliations' },
          { href: '/payments' },
          { href: '/jobs' },
          { href: '/support/conversations' },
          { href: '/claims' },
          { href: null },
          { href: null },
        ],
      });
    },
  );

  // 왼쪽은 BE 세 탐지기의 `LINK_PATH` 글자 그대로다
  it.each([
    ['/admin/payments?status=FAILED', '/payments?status=FAILED'],
    [
      '/admin/assistant/findings?type=HIGH_VALUE_ORDER',
      '/assistant/findings?type=HIGH_VALUE_ORDER',
    ],
    [
      '/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS',
      '/assistant/findings?type=SHARED_SHIPPING_ADDRESS',
    ],
  ])(
    '새 탐지 알림은 대상만 거른 목록을 열고, 대표가 아니면 보이지 않는다 (%s)',
    async (linkPath, href) => {
      const load = vi
        .fn()
        .mockResolvedValue(page([item('25', { kind: meta('ANOMALY'), linkPath })]));
      for (const role of ['ADMIN', 'OWNER'] as const) {
        await expect(loadHomeAlerts(role, load)).resolves.toMatchObject({ alerts: [{ href }] });
      }
      for (const role of ['MANAGER', 'STAFF'] as const) {
        await expect(loadHomeAlerts(role, load)).resolves.toMatchObject({
          kind: 'ready',
          alerts: [],
        });
      }
    },
  );

  it.each([
    ['/admin/payments?status=UNKNOWN', '/payments'],
    ['/admin/payments?status=failed', '/payments'],
    ['/admin/payments?status=FAILED&orderId=42', '/payments'],
    ['/admin/payments?orderId=42&status=FAILED', '/payments'],
    ['/admin/payments?status=FAILED&status=DONE', '/payments'],
    ['/admin/payments?status=FAILED#details', '/payments'],
    ['/admin/claims?status=FAILED', '/claims'],
    ['/admin/jobs?status=FAILED', '/jobs'],
    ['/admin/assistant/findings', null],
    ['/admin/assistant/findings?type=OVERDUE_FULFILLMENT', null],
    ['/admin/assistant/findings?type=high_value_order', null],
    ['/admin/assistant/findings?type=HIGH_VALUE_ORDER&page=2', null],
    ['/admin/assistant/findings?status=OPEN&type=HIGH_VALUE_ORDER', null],
    ['/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS#details', null],
    ['/admin/orders?type=HIGH_VALUE_ORDER', null],
    ['https://example.test/admin/payments?status=FAILED', null],
  ])('허용한 주소와 글자까지 같지 않으면 조건을 떼고 연다 (%s)', async (linkPath, href) => {
    const alerts = [item('25', { kind: meta('ANOMALY'), linkPath })];
    const snapshot = await loadHomeAlerts('OWNER', vi.fn().mockResolvedValue(page(alerts)));
    expect(snapshot).toMatchObject({ kind: 'ready', alerts: [{ href }] });
  });

  it('결제 조회 권한이 없는 역할에는 실패 결제 목록 링크를 연결하지 않는다', async () => {
    const alerts = [item('25', { linkPath: '/admin/payments?status=FAILED' })];
    for (const role of ['MANAGER', 'STAFF'] as const) {
      await expect(
        loadHomeAlerts(role, vi.fn().mockResolvedValue(page(alerts))),
      ).resolves.toMatchObject({ kind: 'ready', alerts: [] });
    }
  });

  it('대표 관리자에서 바뀐 역할은 시스템 알림과 조회 권한 없는 목적지의 알림을 볼 수 없다', async () => {
    const alerts = [
      item('30', { kind: meta('ANOMALY'), linkPath: '/admin/payments/refund-reconciliations' }),
      item('29', { kind: meta('ANOMALY') }),
      item('28', { kind: meta('LOW_STOCK'), linkPath: '/admin/stocks' }),
      item('27', { kind: meta('CS_HANDOFF'), linkPath: '/admin/support/conversations/5' }),
      item('26', { kind: meta('REPORT_READY'), linkPath: '/admin/reports/sales/3' }),
      item('25', { linkPath: '/admin/jobs/%2e%2e/payments?extra=숨김' }),
      item('24', { linkPath: '/admin/jobs/42' }),
      item('23', { linkPath: '/admin/claims?extra=숨김#details' }),
      item('22', { linkPath: '/admin/stocks' }),
      item('21', { linkPath: '/admin/support/conversations/5' }),
    ];
    const load = vi.fn().mockResolvedValue(page(alerts));
    const manager = await loadHomeAlerts('MANAGER', load);
    const staff = await loadHomeAlerts('STAFF', load);
    expect(manager).toMatchObject({ kind: 'ready', canViewAnomalies: false });
    expect(staff).toMatchObject({ kind: 'ready', canViewAnomalies: false });
    expect(manager.kind === 'ready' && manager.alerts.map(({ id, href }) => [id, href])).toEqual([
      ['24', '/jobs'],
      ['23', '/claims'],
      ['22', '/stocks'],
      ['21', '/support/conversations/5'],
    ]);
    expect(staff.kind === 'ready' && staff.alerts.map(({ id, href }) => [id, href])).toEqual([
      ['23', '/claims'],
      ['21', '/support/conversations/5'],
    ]);
  });

  it.each([
    'https://example.test/admin/jobs/42',
    '//example.test/admin/jobs/42',
    '/admin/../api/jobs/42',
    '/admin/jobs/42/cancel',
    '/admin/payments/refund-reconciliations/42',
    '/admin/jobs/01',
    '/admin/jobs/9223372036854775808',
    '/admin/support/conversations/9223372036854775808',
    '/admin/support/conversations/1/messages',
    '/admin/reports/sales/42',
  ])('허용 화면과 맞지 않는 경로는 제목만 표시한다 (%s)', async (linkPath) => {
    const alerts = [item('25', { linkPath })];
    const result = await loadHomeAlerts('OWNER', vi.fn().mockResolvedValue(page(alerts)));
    expect(result).toMatchObject({
      kind: 'ready',
      alerts: [{ id: '25', title: alerts[0]?.title, href: null }],
    });
  });
});
