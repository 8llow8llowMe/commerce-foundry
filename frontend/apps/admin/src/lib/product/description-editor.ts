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

// MediaStorageAdapter가 확정한 이미지 키. 공개 저장소의 호스트나 경로 접두어는 환경마다 다르다.
const MANAGED_IMAGE_PATH =
  /\/products\/media\/[1-9]\d*\/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\/[0-9a-f]{64}\.(?:jpg|png|webp)$/;

/** 이미지 확정 API가 반환한 공개 사본의 주소만 확인한다. */
export function confirmedDescriptionImageUrl(value: string): string | null {
  const safe = descriptionResourceUrl(value, 'image');
  if (!safe) return null;
  const url = new URL(safe);
  return !url.search && !url.hash && MANAGED_IMAGE_PATH.test(url.pathname) ? safe : null;
}

/** 전부 지웠을 때 브라우저가 남기는 빈 문단 · 줄바꿈을 저장하지 않는다. */
export function descriptionEditorHtml(editor: HTMLElement): string {
  return editor.textContent?.trim() || editor.querySelector('img, hr, table')
    ? editor.innerHTML
    : '';
}
