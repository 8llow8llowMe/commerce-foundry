import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import LegalDocumentsPage from './page';

const fixture = vi.hoisted(() => ({ enabled: false, cookies: vi.fn() }));
vi.mock('next/headers', () => ({ cookies: fixture.cookies }));
vi.mock('@/lib/env', () => ({
  get legalDraftGenerationEnabled() {
    return fixture.enabled;
  },
}));
vi.mock('@/components/legal/LegalDocumentScreen', () => ({
  LegalDocumentScreen: ({ generationOperatorId }: { generationOperatorId?: string }) => (
    <main>수동 편집 화면{generationOperatorId && 'AI 문서 초안 생성'}</main>
  ),
}));

const render = async () =>
  renderToStaticMarkup(
    await LegalDocumentsPage({ params: Promise.resolve({}), searchParams: Promise.resolve({}) }),
  );

describe('법률 문서 페이지의 AI 영역', () => {
  beforeEach(() => {
    fixture.enabled = false;
    fixture.cookies.mockReset();
  });

  it('기본값으로 AI 영역 없이 기존 수동 화면을 유지한다', async () => {
    const html = await render();
    expect(html).toContain('수동 편집 화면');
    expect(html).not.toContain('AI 문서 초안 생성');
    expect(fixture.cookies).not.toHaveBeenCalled();
  });

  it.each([
    ['ADMIN', '100', true],
    ['OWNER', '1234567890123456789', true],
    ['MANAGER', '200', false],
    ['STAFF', '300', false],
    ['OWNER', undefined, false],
  ] as const)('기능이 켜졌을 때 %s / %s 세션의 입력 영역을 판정한다', async (role, sub, show) => {
    fixture.enabled = true;
    const token =
      'fixture.' + Buffer.from(JSON.stringify({ role, sub })).toString('base64url') + '.fixture';
    fixture.cookies.mockResolvedValue({ get: () => ({ value: token }) });
    const html = await render();
    expect(html).toContain('수동 편집 화면');
    expect(html.includes('AI 문서 초안 생성')).toBe(show);
    expect(html).not.toContain(token);
  });
});
