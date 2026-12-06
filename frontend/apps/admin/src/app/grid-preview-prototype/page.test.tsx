import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import GridPreviewPrototypePage from '@/app/grid-preview-prototype/page';

vi.mock('next/navigation', () => ({
  notFound: () => {
    throw new Error('페이지 없음');
  },
}));

afterEach(() => vi.unstubAllEnvs());

describe('그리드 미리보기 경로', () => {
  it.each(['production', 'test'])('%s 환경에서 페이지를 닫는다', (environment) => {
    vi.stubEnv('NODE_ENV', environment);
    expect(() => renderToStaticMarkup(<GridPreviewPrototypePage />)).toThrow('페이지 없음');
  });

  it('개발 환경에서 합성 초안 조회 상태를 표시한다', () => {
    vi.stubEnv('NODE_ENV', 'development');
    const markup = renderToStaticMarkup(<GridPreviewPrototypePage />);
    expect(markup).toContain('페이지 그리드 미리보기');
    expect(markup).toContain('초안 조회 중…');
    expect(markup).toContain('초안 저장');
    expect(markup).toContain('최신 초안 조회');
  });
});
