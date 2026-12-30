import { describe, expect, it } from 'vitest';
import {
  canAccessPath,
  canManageCatalog,
  canManageFulfillment,
  canManageInventory,
  canManageOrders,
  permissionsOf,
  requiredPermissionOf,
  visibleNav,
} from './permissions';

type Group = { title: string; items: { label: string; href?: string }[] };

const NAV: Group[] = [
  {
    title: '주문',
    items: [
      { label: '주문 목록', href: '/orders' },
      { label: '결제 확인', href: '/payments' },
    ],
  },
  {
    title: '운영',
    items: [
      { label: '관리자 계정', href: '/admins' },
      { label: '관리자 감사 로그', href: '/audit-logs' },
    ],
  },
  { title: '준비', items: [{ label: '대시보드' }] },
];

describe('permissionsOf', () => {
  it('ADMIN 은 OWNER 와 같이 모든 조회 권한을 갖는다(#236 이행)', () => {
    expect(permissionsOf('ADMIN')).toEqual(permissionsOf('OWNER'));
    expect(permissionsOf('OWNER')).toContain('SETTLEMENT_READ');
    expect(permissionsOf('OWNER')).toContain('STAFF_READ');
  });

  it('MANAGER 는 정산 · 원가 · 직원 · 보안 · 설정 조회 권한이 없다(BE AdminPermission)', () => {
    const manager = permissionsOf('MANAGER');
    for (const missing of [
      'SETTLEMENT_READ',
      'COST_READ',
      'STAFF_READ',
      'SECURITY_READ',
      'SETTINGS_READ',
    ] as const) {
      expect(manager).not.toContain(missing);
    }
    expect(manager).toContain('INVENTORY_READ');
    expect(manager).toContain('REPORT_READ');
  });

  it('STAFF 는 상품 · 주문 · 출고 · CS 조회만 갖는다', () => {
    expect(permissionsOf('STAFF')).toEqual([
      'CATALOG_READ',
      'ORDER_READ',
      'FULFILLMENT_READ',
      'CS_READ',
    ]);
  });

  it('역할을 모르면 null(거르지 않는다)', () => {
    expect(permissionsOf(null)).toBeNull();
  });
});

describe('requiredPermissionOf', () => {
  it('경로가 같거나 그 아래면 그 화면의 권한이다', () => {
    expect(requiredPermissionOf('/payments')).toBe('SETTLEMENT_READ');
    expect(requiredPermissionOf('/settlements')).toBe('SETTLEMENT_READ');
    expect(requiredPermissionOf('/settlements-other')).toBeNull();
    expect(requiredPermissionOf('/admins')).toBe('STAFF_READ');
    expect(requiredPermissionOf('/products/new')).toBe('CATALOG_READ');
    expect(requiredPermissionOf('/store/footer')).toBe('SETTINGS_READ');
    expect(requiredPermissionOf('/store/navigation')).toBe('SETTINGS_READ');
    expect(requiredPermissionOf('/store/brand-assets')).toBe('SETTINGS_READ');
  });

  it('비슷한 앞부분만 같은 경로는 맞지 않는다', () => {
    expect(requiredPermissionOf('/size-chart-templates')).toBe('CATALOG_READ');
    expect(requiredPermissionOf('/paymentsx')).toBeNull();
  });

  it('홈 · 내 계정 · 연습은 운영자 전체에게 열려 있다', () => {
    expect(requiredPermissionOf('/')).toBeNull();
    expect(requiredPermissionOf('/account')).toBeNull();
    expect(requiredPermissionOf('/practice')).toBeNull();
  });
});

describe('canAccessPath', () => {
  it.each([
    ['ADMIN', true],
    ['OWNER', true],
    ['MANAGER', false],
    ['STAFF', false],
  ] as const)('%s의 정산 조회 접근을 SETTLEMENT_READ로 제한한다', (role, allowed) => {
    const permissions = permissionsOf(role);
    const nav = [{ title: '주문', items: [{ label: '정산 조회', href: '/settlements' }] }];
    expect(canAccessPath(permissions, '/settlements', role)).toBe(allowed);
    expect(visibleNav(nav, permissions, role).length).toBe(allowed ? 1 : 0);
  });

  it('매출 리포트 목록과 상세는 REPORT_READ로 조회한다', () => {
    for (const path of ['/reports/sales', '/reports/sales/4611686018427387904']) {
      expect(canAccessPath(permissionsOf('ADMIN'), path, 'ADMIN')).toBe(true);
      expect(canAccessPath(permissionsOf('OWNER'), path, 'OWNER')).toBe(true);
      expect(canAccessPath(permissionsOf('MANAGER'), path, 'MANAGER')).toBe(true);
      expect(canAccessPath(permissionsOf('STAFF'), path, 'STAFF')).toBe(false);
    }
    expect(requiredPermissionOf('/reports/sales-summary')).toBeNull();
  });

  it('공헌이익 리포트 상세는 비용 조회 권한(COST_READ)이 있는 역할만 들어간다', () => {
    const path = '/reports/contribution-margins/4611686018427387904';
    expect(requiredPermissionOf(path)).toBe('COST_READ');
    expect(canAccessPath(permissionsOf('ADMIN'), path, 'ADMIN')).toBe(true);
    expect(canAccessPath(permissionsOf('OWNER'), path, 'OWNER')).toBe(true);
    expect(canAccessPath(permissionsOf('MANAGER'), path, 'MANAGER')).toBe(false);
    expect(canAccessPath(permissionsOf('STAFF'), path, 'STAFF')).toBe(false);
    // 상세 API 는 REPORT_READ 도 요구한다 — COST_READ 를 가진 역할은 모두 REPORT_READ 도 가진다
    for (const role of ['ADMIN', 'OWNER', 'MANAGER', 'STAFF'] as const) {
      const permissions = permissionsOf(role) ?? [];
      if (permissions.includes('COST_READ')) expect(permissions).toContain('REPORT_READ');
    }
    expect(requiredPermissionOf('/reports/sales/1')).toBe('REPORT_READ');
  });

  it('MANAGER 는 결제 확인(정산) · 관리자 계정(직원 관리)에 들어갈 수 없다', () => {
    const manager = permissionsOf('MANAGER');
    expect(canAccessPath(manager, '/payments')).toBe(false);
    expect(canAccessPath(manager, '/admins')).toBe(false);
    expect(canAccessPath(manager, '/orders/123')).toBe(true);
    expect(canAccessPath(manager, '/account')).toBe(true);
  });

  it.each(['ADMIN', 'OWNER', 'MANAGER', 'STAFF'] as const)(
    '탐지 결과는 출고 · 주문 · 정산 조회 중 하나면 들어간다 (%s)',
    (role) => {
      const nav = [
        { title: 'AI 운영 비서', items: [{ label: '탐지 결과', href: '/assistant/findings' }] },
      ];
      expect(canAccessPath(permissionsOf(role), '/assistant/findings', role)).toBe(true);
      expect(visibleNav(nav, permissionsOf(role), role)).toEqual(nav);
    },
  );

  it('탐지 결과의 any-of 는 세 권한 중 하나만 있어도 맞고 셋 다 없으면 막는다', () => {
    expect(requiredPermissionOf('/assistant/findings')).toEqual([
      'FULFILLMENT_READ',
      'ORDER_READ',
      'SETTLEMENT_READ',
    ]);
    for (const permission of ['FULFILLMENT_READ', 'ORDER_READ', 'SETTLEMENT_READ'] as const) {
      expect(canAccessPath([permission], '/assistant/findings')).toBe(true);
    }
    expect(canAccessPath(['CATALOG_READ', 'REPORT_READ', 'CS_READ'], '/assistant/findings')).toBe(
      false,
    );
    expect(canAccessPath([], '/assistant/findings')).toBe(false);
    // 질문 결과는 여전히 REPORT_READ 하나다 — STAFF 는 탐지 결과만 들어간다
    expect(canAccessPath(permissionsOf('STAFF'), '/assistant/questions/1', 'STAFF')).toBe(false);
    expect(canAccessPath(permissionsOf('STAFF'), '/assistant/sales-inquiries/1', 'STAFF')).toBe(
      false,
    );
    expect(requiredPermissionOf('/assistant/sales-inquiries/1')).toBe('REPORT_READ');
    expect(requiredPermissionOf('/assistant/findings-other')).toBeNull();
  });

  it('권한을 모르면 막지 않는다', () => {
    expect(canAccessPath(null, '/admins')).toBe(true);
  });

  it('방문 분석은 REPORT_READ 에 더해 ADMIN · OWNER 만이다 — MANAGER 는 권한이 있어도 역할로 막는다', () => {
    expect(requiredPermissionOf('/analytics')).toBe('REPORT_READ');
    expect(canAccessPath(permissionsOf('OWNER'), '/analytics', 'OWNER')).toBe(true);
    expect(canAccessPath(permissionsOf('ADMIN'), '/analytics', 'ADMIN')).toBe(true);
    expect(canAccessPath(permissionsOf('MANAGER'), '/analytics', 'MANAGER')).toBe(false);
    expect(canAccessPath(permissionsOf('STAFF'), '/analytics', 'STAFF')).toBe(false);
    // 역할을 주지 않으면 역할 조건은 보지 않는다(서버 403 안내에 맡긴다)
    expect(canAccessPath(permissionsOf('MANAGER'), '/analytics')).toBe(true);
    // 역할이 묶이지 않은 화면은 역할을 줘도 권한만 본다
    expect(canAccessPath(permissionsOf('MANAGER'), '/jobs', 'MANAGER')).toBe(true);
  });
});

describe('visibleNav', () => {
  it('MANAGER 는 정산 · 직원 관리 메뉴가 빠지고, 비는 묶음은 제목째 빠진다', () => {
    expect(visibleNav(NAV, permissionsOf('MANAGER'))).toEqual([
      { title: '주문', items: [{ label: '주문 목록', href: '/orders' }] },
      { title: '준비', items: [{ label: '대시보드' }] },
    ]);
  });

  it('역할을 주면 역할이 묶인 메뉴(방문 분석)도 빠진다', () => {
    const groups: Group[] = [
      {
        title: '분석',
        items: [
          { label: '방문 분석', href: '/analytics' },
          { label: '백그라운드 작업', href: '/jobs' },
        ],
      },
    ];
    expect(visibleNav(groups, permissionsOf('MANAGER'), 'MANAGER')).toEqual([
      { title: '분석', items: [{ label: '백그라운드 작업', href: '/jobs' }] },
    ]);
    expect(visibleNav(groups, permissionsOf('OWNER'), 'OWNER')).toEqual(groups);
  });

  it('OWNER · 역할 모름은 그대로다', () => {
    expect(visibleNav(NAV, permissionsOf('OWNER'))).toEqual(NAV);
    expect(visibleNav(NAV, null)).toEqual(NAV);
  });
});

describe('canManageOrders', () => {
  it('ORDER_MANAGE 는 ADMIN · OWNER · MANAGER 가 갖고 STAFF 는 없다. 역할을 모르면 null', () => {
    expect(canManageOrders('ADMIN')).toBe(true);
    expect(canManageOrders('OWNER')).toBe(true);
    expect(canManageOrders('MANAGER')).toBe(true);
    expect(canManageOrders('STAFF')).toBe(false);
    expect(canManageOrders(null)).toBeNull();
  });
});

describe('canManageFulfillment', () => {
  it('FULFILLMENT_MANAGE 는 ADMIN · OWNER · MANAGER 가 갖고 STAFF 는 조회만 한다. 역할을 모르면 null', () => {
    expect(canManageFulfillment('ADMIN')).toBe(true);
    expect(canManageFulfillment('OWNER')).toBe(true);
    expect(canManageFulfillment('MANAGER')).toBe(true);
    expect(canManageFulfillment('STAFF')).toBe(false);
    expect(canManageFulfillment(null)).toBeNull();
    // STAFF 도 작업대(조회)에는 들어간다 — 닫기 버튼만 숨긴다
    expect(canAccessPath(permissionsOf('STAFF'), '/picking/9')).toBe(true);
  });
});

describe('canManageInventory', () => {
  it('INVENTORY_MANAGE 는 ADMIN · OWNER 만 갖는다(MANAGER 는 조회만). 역할을 모르면 null', () => {
    expect(canManageInventory('ADMIN')).toBe(true);
    expect(canManageInventory('OWNER')).toBe(true);
    expect(canManageInventory('MANAGER')).toBe(false);
    expect(canManageInventory('STAFF')).toBe(false);
    expect(canManageInventory(null)).toBeNull();
  });

  it('재주문 추천 화면은 재고 화면과 같은 INVENTORY_READ 라 스태프에게 열리지 않는다', () => {
    expect(requiredPermissionOf('/stocks/reorder-suggestions')).toBe('INVENTORY_READ');
    expect(canAccessPath(permissionsOf('STAFF'), '/stocks/reorder-suggestions')).toBe(false);
    expect(canAccessPath(permissionsOf('MANAGER'), '/stocks/reorder-suggestions')).toBe(true);
  });

  it('품절 임박 SKU 화면도 INVENTORY_READ 다', () => {
    expect(requiredPermissionOf('/stocks/low')).toBe('INVENTORY_READ');
    expect(canAccessPath(permissionsOf('STAFF'), '/stocks/low')).toBe(false);
    expect(canAccessPath(permissionsOf('MANAGER'), '/stocks/low')).toBe(true);
  });
});

describe('canManageCatalog', () => {
  it('CATALOG_MANAGE 는 대표(ADMIN · OWNER)만 갖고 MANAGER · STAFF 는 조회만 한다. 역할을 모르면 null', () => {
    expect(canManageCatalog('ADMIN')).toBe(true);
    expect(canManageCatalog('OWNER')).toBe(true);
    expect(canManageCatalog('MANAGER')).toBe(false);
    expect(canManageCatalog('STAFF')).toBe(false);
    expect(canManageCatalog(null)).toBeNull();
    // 조회 권한으로 옵션 · SKU 화면에는 들어간다 — 추가 통화 가격만 읽기 전용이다
    expect(canAccessPath(permissionsOf('STAFF'), '/products/9/edit/options')).toBe(true);
  });
});
