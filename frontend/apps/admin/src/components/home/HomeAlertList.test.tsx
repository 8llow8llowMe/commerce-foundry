import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { loadHomeAlerts, type HomeAlert } from '@/lib/home/alerts';
import { HomeAlertList } from './HomeAlertList';

vi.mock('@/components/product/RefreshButton', () => ({
  RefreshButton: ({ children }: { children: string }) => <button type="button">{children}</button>,
}));

const anomaly: HomeAlert = {
  id: '21',
  title: '운영 상태를 확인하세요.',
  kind: { code: 'ANOMALY', name: '이상 징후' },
  severity: { code: 'CRITICAL', name: '위험' },
  createdAt: '2026-12-02T10:00:00Z',
  href: '/payments',
};
const plain: HomeAlert = {
  ...anomaly,
  id: '20',
  title: '리포트 <준비>',
  kind: { code: 'REPORT_READY', name: '리포트 준비' },
  severity: { code: 'INFO', name: '안내' },
  href: null,
};

describe('HomeAlertList', () => {
  it('시스템 이상 알림을 한 번 표시하고 현재 콘솔에 없는 화면은 제목만 보여 준다', () => {
    const html = renderToStaticMarkup(
      <HomeAlertList
        snapshot={{ kind: 'ready', alerts: [anomaly, plain], canViewAnomalies: true }}
      />,
    );
    expect(html).toContain('시스템 이상 알림');
    expect(html).toContain('위험');
    expect(html).toContain('dateTime="2026-12-02T10:00:00Z"');
    expect(html.match(/<li/g)).toHaveLength(2);
    expect(html.match(/<a /g)).toHaveLength(1);
    expect(html).toContain('href="/payments"');
    expect(html).toContain('리포트 &lt;준비&gt;');
    expect(html).not.toContain('읽음');
  });

  it('대사 알림은 기존 확인 화면으로 연결하고 목적지가 없는 이상 알림은 안내한다', () => {
    const html = renderToStaticMarkup(
      <HomeAlertList
        snapshot={{
          kind: 'ready',
          canViewAnomalies: true,
          alerts: [
            { ...anomaly, href: '/payments/refund-reconciliations' },
            { ...anomaly, id: '22', href: null, title: '합성 메시징 이상' },
            plain,
          ],
        }}
      />,
    );
    expect(html).toContain('href="/payments/refund-reconciliations"');
    expect(html.match(/<a /g)).toHaveLength(1);
    expect(html.match(/연결된 확인 화면이 없습니다/g)).toHaveLength(1);
    expect(html).toContain('합성 메시징 이상');
    expect(html).not.toContain('대표 관리자만 확인');
  });

  it('대표 권한이 없으면 시스템 이상 알림의 제목이나 링크를 노출하지 않고 권한을 안내한다', async () => {
    const snapshot = await loadHomeAlerts('MANAGER', async () => ({
      contents: [
        {
          notificationId: '42',
          kind: { code: 'ANOMALY', name: '이상 징후', description: '' },
          severity: { code: 'CRITICAL', name: '위험', description: '' },
          title: '이전 대표 알림',
          linkPath: '/admin/payments/refund-reconciliations',
          read: false,
          createdAt: '2026-12-02T10:00:00Z',
        },
      ],
      page: 0,
      size: 10,
      totalElements: 1,
      totalPages: 1,
    }));
    const html = renderToStaticMarkup(<HomeAlertList snapshot={snapshot} />);
    expect(html).toContain('홈의 시스템 이상 알림은 대표 관리자만 확인할 수 있습니다.');
    expect(html).toContain('표시할 최근 알림이 없습니다.');
    expect(html).not.toContain('이전 대표 알림');
    expect(html).not.toContain('href=');
  });

  it.each(['HIGH_VALUE_ORDER', 'SHARED_SHIPPING_ADDRESS'])(
    '새 탐지 알림은 탐지 목록으로 연결하고 확인 화면이 없다고 안내하지 않는다 (%s)',
    async (type) => {
      const load = async () => ({
        contents: [
          {
            notificationId: '43',
            kind: { code: 'ANOMALY', name: '이상 징후', description: '' },
            severity: { code: 'WARNING', name: '주의', description: '' },
            title: '합성 탐지 알림',
            linkPath: `/admin/assistant/findings?type=${type}`,
            read: false,
            createdAt: '2026-12-02T10:00:00Z',
          },
        ],
        page: 0,
        size: 10,
        totalElements: 1,
        totalPages: 1,
      });
      const owner = renderToStaticMarkup(
        <HomeAlertList snapshot={await loadHomeAlerts('OWNER', load)} />,
      );
      expect(owner).toContain(`href="/assistant/findings?type=${type}"`);
      expect(owner).toContain('합성 탐지 알림');
      expect(owner).not.toContain('연결된 확인 화면이 없습니다');

      const staff = renderToStaticMarkup(
        <HomeAlertList snapshot={await loadHomeAlerts('STAFF', load)} />,
      );
      expect(staff).not.toContain('합성 탐지 알림');
      expect(staff).not.toContain('href=');
    },
  );

  it('빈 알림, 권한 부족, 로그인 만료, 조회 실패를 각각 안내한다', () => {
    expect(
      renderToStaticMarkup(
        <HomeAlertList snapshot={{ kind: 'ready', alerts: [], canViewAnomalies: true }} />,
      ),
    ).toContain('표시할 최근 알림이 없습니다.');
    expect(renderToStaticMarkup(<HomeAlertList snapshot={{ kind: 'forbidden' }} />)).toContain(
      '알림을 조회할 권한이 없습니다.',
    );
    expect(renderToStaticMarkup(<HomeAlertList snapshot={{ kind: 'unauthorized' }} />)).toContain(
      'href="/login"',
    );
    expect(renderToStaticMarkup(<HomeAlertList snapshot={{ kind: 'unknownRole' }} />)).toContain(
      '운영자 계정을 확인할 수 없습니다.',
    );
    expect(renderToStaticMarkup(<HomeAlertList snapshot={{ kind: 'error' }} />)).toContain(
      '>알림 다시 불러오기</button>',
    );
  });
});
