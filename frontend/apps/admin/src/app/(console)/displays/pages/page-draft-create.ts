import { ApiError, apiFetch, messagesFor } from '@cf/api-client';
import { decodeSnapshot, isRecord } from '@/app/grid-preview-prototype/grid-preview-draft';
import { FORBIDDEN_DETAIL, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import { isLongId } from '@/lib/product/query';

const EMPTY_DOCUMENT = JSON.stringify({ schemaVersion: 1, blocks: [] });

export type DraftCreateFields = { slug: string; title: string };
export type DraftCreateErrors = Partial<Record<keyof DraftCreateFields | 'form', string[]>>;

export async function createPageDraft(
  fields: DraftCreateFields,
  signal: AbortSignal,
): Promise<string> {
  const value = await apiFetch<unknown>('/api/v1/admin/pages', {
    method: 'POST',
    signal,
    json: { ...fields, documentJson: EMPTY_DOCUMENT },
  });
  if (!isRecord(value) || typeof value.pageId !== 'string' || !isLongId(value.pageId)) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  const draft = decodeSnapshot(value, value.pageId);
  if (
    draft.version !== 1 ||
    draft.slug !== fields.slug ||
    draft.title !== fields.title ||
    draft.documentJson !== EMPTY_DOCUMENT
  ) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  return value.pageId;
}

export function draftCreateErrors(error: unknown): DraftCreateErrors {
  if (error instanceof ApiError) {
    if (error.status === 401) return { form: [SESSION_EXPIRED_ON_SAVE] };
    if (error.status === 403)
      return { form: [`페이지를 만들 권한이 없습니다. ${FORBIDDEN_DETAIL}`] };
    if (error.status === 409 && error.code === 'PAGE_DOCUMENT_020') {
      return { slug: ['이미 사용 중인 주소입니다. 다른 주소를 입력해 주세요.'] };
    }
    if (error.status === 400) {
      const slug = messagesFor(error, 'slug');
      const title = messagesFor(error, 'title');
      if (slug.length || title.length) return { slug, title };
      if (error.code === 'PAGE_DOCUMENT_101') return { slug: [error.message] };
      if (error.code === 'PAGE_DOCUMENT_102') return { title: [error.message] };
      return { form: ['초안을 만들지 못했습니다. 제목과 주소를 확인해 주세요.'] };
    }
  }
  return {
    form: [
      '생성 결과를 확인하지 못했습니다. 다시 만들기 전에 다른 운영자에게 초안이 생성됐는지 확인해 주세요. 페이지 ID를 알고 있다면 아래에서 초안을 열 수 있습니다.',
    ],
  };
}
