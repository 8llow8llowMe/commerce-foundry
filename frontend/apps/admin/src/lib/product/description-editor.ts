export type ResourceKind = 'link' | 'image';

/** 서버의 상세 설명 허용 목록과 같은 주소 종류만 새로 넣는다. */
export function descriptionResourceUrl(value: string, kind: ResourceKind): string | null {
  const input = value.trim();
  const web = /^https?:\/\//i.test(input);
  if (!web && !(kind === 'link' && /^mailto:/i.test(input))) return null;

  try {
    const url = new URL(input);
    if (web) return url.hostname && !url.username && !url.password ? url.href : null;
    return url.pathname ? url.href : null;
  } catch {
    return null;
  }
}

/** 전부 지웠을 때 브라우저가 남기는 빈 문단 · 줄바꿈을 저장하지 않는다. */
export function descriptionEditorHtml(editor: HTMLElement): string {
  return editor.textContent?.trim() || editor.querySelector('img, hr, table')
    ? editor.innerHTML
    : '';
}
