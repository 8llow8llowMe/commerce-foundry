import { RESET_HASH_SCRIPT } from '@cf/api-client';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, it, vi } from 'vitest';
import PasswordResetPage from './page';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

it('주소에서 토큰을 떼는 스크립트를 폼보다 앞에 그대로 싣는다 (#1914)', () => {
  const html = renderToStaticMarkup(<PasswordResetPage />);
  // 이스케이프되면 돌지 않는다 — 원문 그대로 한 번
  const script = html.indexOf(`<script>${RESET_HASH_SCRIPT}</script>`);
  expect(script).toBeGreaterThan(-1);
  expect(html.match(/<script/g)).toHaveLength(1);
  // 서버는 fragment 를 모르므로 폼 자리는 "확인하는 중" 이다
  expect(script).toBeLessThan(html.indexOf('링크를 확인하는 중…'));
});
