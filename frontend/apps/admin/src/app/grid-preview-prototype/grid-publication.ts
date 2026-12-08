import { ApiError, apiFetch } from '@cf/api-client';
import {
  decodeSnapshot,
  draftPath,
  isPositiveLong,
  isRecord,
  isVersion,
  readHistoryPage,
  type DraftSnapshot,
} from './grid-preview-draft';

export type PublicationRecord = {
  pageId: string;
  version: number;
  publishedBy: string;
  publishedAt: string;
};

function decodePublication(value: unknown, pageId: string): PublicationRecord | null {
  if (
    !isRecord(value) ||
    value.pageId !== pageId ||
    !isVersion(value.version) ||
    !isPositiveLong(value.publishedBy) ||
    typeof value.publishedAt !== 'string' ||
    !value.publishedAt.endsWith('Z') ||
    !Number.isFinite(Date.parse(value.publishedAt))
  ) {
    return null;
  }
  return {
    pageId,
    version: value.version,
    publishedBy: value.publishedBy,
    publishedAt: value.publishedAt,
  };
}

export function readPublications(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  pageId: string,
  page: number,
) {
  return readHistoryPage(fetchImpl, signal, `${draftPath(pageId)}/publications`, page, (value) =>
    decodePublication(value, pageId),
  );
}

export async function publishDraft(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  pageId: string,
  expectedVersion: number,
): Promise<PublicationRecord> {
  const record = decodePublication(
    await apiFetch<unknown>(
      `${draftPath(pageId)}/publication`,
      { method: 'POST', json: { expectedVersion }, signal },
      fetchImpl,
    ),
    pageId,
  );
  if (!record || record.version !== expectedVersion) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  return record;
}

export async function restoreDraft(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  pageId: string,
  base: DraftSnapshot,
  sourceVersion: number,
): Promise<DraftSnapshot> {
  if (!isVersion(sourceVersion) || sourceVersion > base.version) {
    throw new ApiError('validation', null, null, null);
  }
  const draft = decodeSnapshot(
    await apiFetch<unknown>(
      `${draftPath(pageId)}/publications/${sourceVersion}/restoration`,
      { method: 'POST', json: { expectedVersion: base.version }, signal },
      fetchImpl,
    ),
    pageId,
  );
  const sameVersion = sourceVersion === base.version;
  if (
    draft.slug !== base.slug ||
    draft.version !== (sameVersion ? base.version : base.version + 1) ||
    (sameVersion && (draft.title !== base.title || draft.documentJson !== base.documentJson))
  ) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  return draft;
}
