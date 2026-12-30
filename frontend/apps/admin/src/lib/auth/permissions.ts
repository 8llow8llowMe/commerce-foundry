/**
 * 운영자 역할 → 기능 권한 → 화면 (#237). BE 정본은 `AdminPermission.grantedTo(role)`(security-core)와
 * `backend/docs/security-guide.md` 의 "어드민 엔드포인트 → 권한" 표다. 이 파일은 그 표를 **메뉴 · 화면 진입 안내용으로만** 옮긴 사본이다.
 * - 인가의 정본은 서버다. 여기서 숨겨도 API 는 서버가 403 으로 막고, 여기서 보여도 서버가 403 이면 `AccessNotice` 가 안내한다.
 * - BE 표가 바뀌면 이 파일도 같이 바꾼다. 역할 · 권한을 내려주는 API(`GET /api/v1/admin/me` 류)가 생기면 이 사본을 지우고 그 응답을 쓴다.
 */

/** 운영자 역할 — BE `MemberRole.OPERATOR_ROLES`. `ADMIN` 은 #236 이행용이며 권한은 `OWNER` 와 같다 */
export const OPERATOR_ROLES = ['ADMIN', 'OWNER', 'MANAGER', 'STAFF'] as const;
export type OperatorRole = (typeof OPERATOR_ROLES)[number];

/** 화면 진입을 가르는 조회 권한만 둔다(BE `AdminPermission` 의 `*_READ`). 버튼 단위(`*_MANAGE`)는 아래 `canManageSettlement` · `canManageOrders` · `canManageInventory` · `canManageFulfillment` · `canManageCatalog` 뿐이다 */
export type AdminReadPermission =
  | 'CATALOG_READ'
  | 'INVENTORY_READ'
  | 'ORDER_READ'
  | 'FULFILLMENT_READ'
  | 'CS_READ'
  | 'REPORT_READ'
  | 'SETTLEMENT_READ'
  | 'COST_READ'
  | 'STAFF_READ'
  | 'SECURITY_READ'
  | 'SETTINGS_READ';

const ALL_READ: readonly AdminReadPermission[] = [
  'CATALOG_READ',
  'INVENTORY_READ',
  'ORDER_READ',
  'FULFILLMENT_READ',
  'CS_READ',
  'REPORT_READ',
  'SETTLEMENT_READ',
  'COST_READ',
  'STAFF_READ',
  'SECURITY_READ',
  'SETTINGS_READ',
];

/** BE `AdminPermission.grantedTo` 의 조회 권한 부분 */
const GRANTED: Record<OperatorRole, readonly AdminReadPermission[]> = {
  ADMIN: ALL_READ,
  OWNER: ALL_READ,
  MANAGER: [
    'CATALOG_READ',
    'INVENTORY_READ',
    'ORDER_READ',
    'FULFILLMENT_READ',
    'CS_READ',
    'REPORT_READ',
  ],
  STAFF: ['CATALOG_READ', 'ORDER_READ', 'FULFILLMENT_READ', 'CS_READ'],
};

/**
 * 역할의 조회 권한. 역할을 모르면(null) null — "거르지 않는다" 는 뜻이다.
 * 토큰을 읽지 못했다고 메뉴를 모두 숨기면 쓸 수 있는 화면까지 막으므로, 그때는 서버 403 안내에 맡긴다.
 */
export function permissionsOf(role: OperatorRole | null): readonly AdminReadPermission[] | null {
  return role === null ? null : GRANTED[role];
}

/**
 * 정산 쓰기(`SETTLEMENT_MANAGE`) — 클레임 수동 환불 확정 · 재고 복원 없이 종결(#17 A3) 버튼을 거른다. BE `grantedTo` 에서 대표(ADMIN · OWNER)만 갖는다.
 * 역할을 모르면(null) null — 버튼을 숨기지 않고 서버 403 안내에 맡긴다(`permissionsOf` 와 같은 규칙).
 */
export function canManageSettlement(role: OperatorRole | null): boolean | null {
  if (role === null) return null;
  return role === 'ADMIN' || role === 'OWNER';
}

/**
 * 주문 쓰기(`ORDER_MANAGE`) — 반품 승인 · 거절(#17 B2c-2) 버튼을 거른다. BE `grantedTo` 에서 ADMIN · OWNER · MANAGER 가 갖고 STAFF 는 없다.
 * 역할을 모르면(null) null — 버튼을 숨기지 않고 서버 403 안내에 맡긴다(`canManageSettlement` 와 같은 규칙).
 */
export function canManageOrders(role: OperatorRole | null): boolean | null {
  if (role === null) return null;
  return role !== 'STAFF';
}

/**
 * 재고 쓰기(`INVENTORY_MANAGE`) — 재주문 설정 저장 · 삭제(#841) 버튼을 거른다. BE `grantedTo` 에서 대표(ADMIN · OWNER)만 갖고
 * MANAGER 는 조회(`INVENTORY_READ`)만 한다. 역할을 모르면(null) null — 버튼을 숨기지 않고 서버 403 안내에 맡긴다.
 */
export function canManageInventory(role: OperatorRole | null): boolean | null {
  if (role === null) return null;
  return role === 'ADMIN' || role === 'OWNER';
}

/**
 * 출고 쓰기(`FULFILLMENT_MANAGE`) — 출고 묶음 닫기(#742) 버튼을 거른다. 되돌리지 않는 동작이라 권한 없는 운영자에게는 보이지 않는다.
 * BE `grantedTo` 에서 ADMIN · OWNER · MANAGER 가 갖고 STAFF 는 조회(`FULFILLMENT_READ`)만 한다.
 * 역할을 모르면(null) null — 버튼을 숨기지 않고 서버 403 안내에 맡긴다(`canManageSettlement` 와 같은 규칙).
 */
export function canManageFulfillment(role: OperatorRole | null): boolean | null {
  if (role === null) return null;
  // 허용 목록 — 역할이 늘어도 기본으로 버튼이 보이지 않게
  return role === 'ADMIN' || role === 'OWNER' || role === 'MANAGER';
}

/**
 * 상품 쓰기(`CATALOG_MANAGE`) — 추가 통화 가격(#20 B2) 편집을 거른다. BE `grantedTo` 에서 대표(ADMIN · OWNER)만 갖고
 * MANAGER · STAFF 는 조회(`CATALOG_READ`)만 한다. 그 섹션은 읽기 전용으로 그린다. 역할을 모르면(null) null — 숨기지 않고 서버 403 안내에 맡긴다.
 */
export function canManageCatalog(role: OperatorRole | null): boolean | null {
  if (role === null) return null;
  return role === 'ADMIN' || role === 'OWNER';
}

/**
 * 화면에 필요한 조회 권한 — 권한 하나, 또는 그중 하나만 있으면 되는 목록(any-of).
 * 목록은 BE 가 `<권한> or <권한>` 으로 막는 API 를 처음 부르는 화면에만 쓴다(운영 비서 탐지 결과).
 */
export type RoutePermission = AdminReadPermission | readonly AdminReadPermission[];

/**
 * 화면 경로(앞부분) → 그 화면이 처음 부르는 조회 API 의 권한. 여기 없는 경로(홈 · 내 계정 · 연습)는 운영자 전체에게 열려 있다.
 * 결제 확인(`/payments`)은 정산 업무라 `SETTLEMENT_READ`, 관리자 계정(`/admins`)은 직원 관리라 `STAFF_READ` 다.
 */
const ROUTE_PERMISSIONS: readonly (readonly [prefix: string, permission: RoutePermission])[] = [
  ['/products', 'CATALOG_READ'],
  ['/categories', 'CATALOG_READ'],
  ['/size-charts', 'CATALOG_READ'],
  ['/size-chart-templates', 'CATALOG_READ'],
  ['/displays', 'CATALOG_READ'],
  ['/stocks', 'INVENTORY_READ'],
  ['/sku-costs', 'COST_READ'],
  ['/orders', 'ORDER_READ'],
  ['/claims', 'ORDER_READ'],
  ['/payments', 'SETTLEMENT_READ'],
  ['/settlements', 'SETTLEMENT_READ'],
  ['/shipping-policies', 'FULFILLMENT_READ'],
  ['/picking', 'FULFILLMENT_READ'],
  ['/members', 'CS_READ'],
  ['/support', 'CS_READ'],
  ['/store', 'SETTINGS_READ'],
  ['/jobs', 'REPORT_READ'],
  ['/analytics', 'REPORT_READ'],
  ['/reports/sales', 'REPORT_READ'],
  // 상세 API 는 REPORT_READ 와 COST_READ 를 함께 요구한다. COST_READ 를 가진 역할(ADMIN · OWNER)은 REPORT_READ 도 가져
  // 비용 권한 하나로 가른다. 서버가 403 이면 `AccessNotice` 가 안내한다.
  ['/reports/contribution-margins', 'COST_READ'],
  ['/assistant/questions', 'REPORT_READ'],
  ['/assistant/sales-inquiries', 'REPORT_READ'],
  // 탐지 결과 목록(#224) — BE `AssistantFindingAdminController.READ_AUTHORITY` 가 종류별 조회 권한을 or 로 묶는다
  // (출고 지연 FULFILLMENT_READ · 미처리 반품 · 반복 취소 · 고액 주문 · 같은 배송지 ORDER_READ ·
  // 결제 결과 미확정 · 결제 실패 급증 SETTLEMENT_READ). 볼 종류는 서버가 다시 거른다.
  ['/assistant/findings', ['FULFILLMENT_READ', 'ORDER_READ', 'SETTLEMENT_READ']],
  ['/admins', 'STAFF_READ'],
  ['/audit-logs', 'SECURITY_READ'],
];

/**
 * 조회 권한에 더해 역할까지 묶인 화면. BE 가 `<권한> and hasAnyRole(...)` 으로 막는 API 를 처음 부르는 화면이다
 * (`security-guide.md` 권한표의 "`REPORT_READ` + ADMIN·OWNER"). 방문 분석(#227)은 MANAGER 도 `REPORT_READ` 가 있지만 서버가 403 이다.
 */
const ROUTE_ROLES: readonly (readonly [prefix: string, roles: readonly OperatorRole[]])[] = [
  ['/analytics', ['ADMIN', 'OWNER']],
];

const underPrefix = (pathname: string, prefix: string) =>
  pathname === prefix || pathname.startsWith(`${prefix}/`);

/**
 * 경로에 필요한 조회 권한. 경로가 같거나 그 아래면 맞는다(`/products/new` → `/products`). 없으면 null.
 * 목록이면 그중 하나만 있으면 된다(any-of).
 */
export function requiredPermissionOf(pathname: string): RoutePermission | null {
  const match = ROUTE_PERMISSIONS.find(([prefix]) => underPrefix(pathname, prefix));
  return match ? match[1] : null;
}

function hasAnyPermission(
  permissions: readonly AdminReadPermission[],
  required: RoutePermission,
): boolean {
  return typeof required === 'string'
    ? permissions.includes(required)
    : required.some((permission) => permissions.includes(permission));
}

/**
 * 이 권한 목록(과 역할)으로 경로에 들어갈 수 있는가. 권한을 모르면(null) 막지 않는다.
 * 역할을 주면 역할이 묶인 화면(`ROUTE_ROLES`)도 가른다 — 역할을 모르면(null) 그 조건은 보지 않는다.
 */
export function canAccessPath(
  permissions: readonly AdminReadPermission[] | null,
  pathname: string,
  role: OperatorRole | null = null,
): boolean {
  if (permissions === null) return true;
  const required = requiredPermissionOf(pathname);
  if (required !== null && !hasAnyPermission(permissions, required)) return false;
  const roles = ROUTE_ROLES.find(([prefix]) => underPrefix(pathname, prefix))?.[1];
  return role === null || roles === undefined || roles.includes(role);
}

/**
 * 메뉴에서 권한 없는 화면을 뺀다. 항목이 모두 빠진 묶음은 제목째 뺀다. 준비 중(href 없음) 항목은 그대로 둔다.
 * 권한을 모르면(null) 그대로 돌려준다. 역할을 주면 역할이 묶인 화면도 뺀다(`canAccessPath`).
 */
export function visibleNav<G extends { items: readonly { href?: string }[] }>(
  groups: readonly G[],
  permissions: readonly AdminReadPermission[] | null,
  role: OperatorRole | null = null,
): G[] {
  if (permissions === null) return [...groups];
  return groups
    .map((group) => ({
      ...group,
      items: group.items.filter(
        (item) => !item.href || canAccessPath(permissions, item.href, role),
      ),
    }))
    .filter((group) => group.items.length > 0);
}
