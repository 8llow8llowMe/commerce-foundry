import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { PolicyEditor } from '@/lib/shipping/use-policy-editor';
import { PolicyEditorFrame } from './PolicyParts';

type Form = { version: number | null; updatedAt: string | null };

function render(status: PolicyEditor<Form>['status'], form: Form | null) {
  const editor: PolicyEditor<Form> = {
    status,
    form,
    update: () => {},
    errors: {},
    notice: null,
    saving: false,
    revision: 0,
    save: async () => {},
    reload: async () => {},
  };
  return renderToStaticMarkup(
    <PolicyEditorFrame title="배송비 정책" missingPolicyMessage="주문 차단 안내" editor={editor}>
      {() => <p>편집 폼</p>}
    </PolicyEditorFrame>,
  );
}

describe('PolicyEditorFrame', () => {
  const missing = { version: null, updatedAt: null };

  it('조회에 성공했고 저장된 정책이 없으면 주문 차단을 경고하고 편집 폼을 연다', () => {
    const html = render({ kind: 'ready' }, missing);
    expect(html).toContain('role="alert"');
    expect(html).toContain('주문 차단 안내');
    expect(html).toContain('편집 폼');
  });

  it('첫 저장 버전이 0이어도 경고가 사라지고 마지막 저장을 보인다', () => {
    const html = render({ kind: 'ready' }, { version: 0, updatedAt: '2026-01-01T00:00:00Z' });
    expect(html).not.toContain('주문 차단 안내');
    expect(html).toContain('마지막 저장');
  });

  it.each(['loading', 'loadFailed'] as const)('정책 확인 전에는 경고하지 않는다 (%s)', (kind) => {
    expect(render({ kind }, missing)).not.toContain('주문 차단 안내');
  });
});
