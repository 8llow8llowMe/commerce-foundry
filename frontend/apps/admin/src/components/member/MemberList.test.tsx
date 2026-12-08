// @vitest-environment jsdom
import { ApiError, apiFetch, type PageResponse } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE } from '@/lib/api-errors';
import { DEFAULT_QUERY, type MemberListItem } from '@/lib/member/query';
import { MemberList } from './MemberList';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const customer: MemberListItem = {
  memberId: '101',
  name: '가*다',
  email: 'fi***@e***.invalid',
  phone: null,
  role: 'CUSTOMER',
  createdAt: '2026-11-01T03:00:00Z',
};

describe('어드민 회원 목록의 탈퇴 표시', () => {
  let container: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.mocked(apiFetch).mockReset();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('탈퇴 시각이 있는 고객에게만 탈퇴를 표시한다', async () => {
    const withdrawnAt = '2026-12-01T04:00:00Z';
    const contents = [
      { ...customer, withdrawnAt },
      { ...customer, memberId: '102', name: '그*람', withdrawnAt: null },
      { ...customer, memberId: '103', name: '옛*원' },
      { ...customer, memberId: '104', name: '운*자', role: 'ADMIN', withdrawnAt: null },
      { ...customer, memberId: '105', name: '대*자', role: 'OWNER', withdrawnAt },
    ];
    vi.mocked(apiFetch).mockResolvedValue({
      contents,
      page: 0,
      size: 20,
      totalElements: contents.length,
      totalPages: 1,
    } satisfies PageResponse<MemberListItem>);

    await act(async () => root.render(<MemberList query={DEFAULT_QUERY} />));

    expect(apiFetch).toHaveBeenCalledWith('/api/v1/admin/members?page=0&size=20');
    const names = [...container.querySelectorAll('th[scope="row"]')];
    expect(names.map((name) => name.textContent)).toEqual([
      '가*다 탈퇴',
      '그*람',
      '옛*원',
      '운*자',
      '대*자',
    ]);
    expect(container.textContent).toContain(customer.email);
  });

  it('빈 회원 목록에서도 조회 안내와 상담 인박스 링크를 제공한다', async () => {
    vi.mocked(apiFetch).mockResolvedValue({
      contents: [],
      page: 0,
      size: 20,
      totalElements: 0,
      totalPages: 0,
    } satisfies PageResponse<MemberListItem>);

    await act(async () => root.render(<MemberList query={DEFAULT_QUERY} />));

    const help = container.querySelector('details');
    expect(help?.textContent).toContain('역할로 회원 찾기');
    expect(help?.querySelector('a')?.getAttribute('href')).toBe('/support/conversations');
    expect(container.querySelector('table')).toBeNull();
  });

  it('조회 권한이 없으면 기존 안내를 표시하고 회원 행을 숨긴다', async () => {
    vi.mocked(apiFetch).mockRejectedValue(new ApiError('forbidden', 403, 'SECURITY_005', null));

    await act(async () => root.render(<MemberList query={DEFAULT_QUERY} />));

    expect(container.querySelector('[role="status"]')?.textContent).toContain(FORBIDDEN_TITLE);
    expect(container.querySelector('table, details')).toBeNull();
  });
});
