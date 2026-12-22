import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import MultipartLabPage from './page';

const { getCookie } = vi.hoisted(() => ({ getCookie: vi.fn() }));
vi.mock('next/headers', () => ({ cookies: async () => ({ get: getCookie }) }));
vi.mock('next/navigation', () => ({
  notFound: () => {
    throw new Error('not found');
  },
}));

function setRole(role?: string) {
  getCookie.mockReturnValue(
    role ? { value: `header.${btoa(JSON.stringify({ role }))}.signature` } : undefined,
  );
}

afterEach(() => {
  vi.unstubAllEnvs();
  getCookie.mockReset();
});

describe('검증 화면 접근', () => {
  it.each(['ADMIN', 'OWNER'])('활성 플래그가 있으면 %s 에게 검증 화면을 표시한다', async (role) => {
    vi.stubEnv('ADMIN_MULTIPART_LAB_ENABLED', 'true');
    setRole(role);
    const html = renderToStaticMarkup(await MultipartLabPage());
    expect(html).toContain('멀티파트 업로드 검증');
    expect(html).toContain('업로드 세션 ID');
    expect(html).toContain('비공개 격리 공간');
  });

  it.each(['MANAGER', 'STAFF', 'CUSTOMER', undefined])(
    '활성 상태여도 %s 에게 화면을 닫는다',
    async (role) => {
      vi.stubEnv('ADMIN_MULTIPART_LAB_ENABLED', 'true');
      setRole(role);
      await expect(MultipartLabPage()).rejects.toThrow('not found');
    },
  );

  it.each([undefined, 'false', 'True'])(
    '명시적으로 켜지지 않으면 권한자도 화면을 열 수 없다 (%s)',
    async (flag) => {
      vi.stubEnv('ADMIN_MULTIPART_LAB_ENABLED', flag);
      setRole('OWNER');
      await expect(MultipartLabPage()).rejects.toThrow('not found');
    },
  );
});
