import { ApiError, apiFetch, type PageResponse } from '@cf/api-client';
import {
  isPageDocumentHeroHeading,
  isPageDocumentSpacerSize,
  isPageDocumentStoryBody,
  pageDocumentHeroTitleLimit,
  pageDocumentStoryBodyLimit,
  readPageDocumentHeroTitle,
  readPageDocumentStoryBody,
} from '@cf/ui';
import {
  isLocalizedBlock,
  MAX_BLOCK_DEPTH,
  REFERENCE_NAMES,
  referenceIdOf,
  toDocument,
  type Block,
  type EditorBlock,
  type ImageAlt,
  type LocalizedBlock,
  type ManagedImage,
  type PageDocument,
  type ReferenceType,
  type SchemaVersion,
} from '@/app/grid-preview-prototype/grid-preview-model';

export const DRAFT_PAGE_ID = '9007199254740993';
export const DRAFT_PATH = draftPath(DRAFT_PAGE_ID);
export const DRAFT_VERSIONS_PATH = `${DRAFT_PATH}/versions`;
export const HISTORY_PAGE_SIZE = 20;
export const DRAFT_CONFLICT = 'PAGE_DOCUMENT_021';
const MAX_VERSION = 2_147_483_647;
const MAX_DOCUMENT_BYTES = 65_536;
const MAX_BLOCKS = 60;
const MAX_RUN_TEXT_UNITS = 2048;
const MAX_IMAGE_ALT_UNITS = 160;

export type DraftSnapshot = {
  slug: string;
  version: number;
  title: string;
  documentJson: string;
  document: PageDocument;
};

export type DraftVersionSummary = {
  pageId: string;
  version: number;
  title: string;
  schemaVersion: number;
  authoredBy: string;
  createdAt: string;
};

export type DraftVersion = DraftVersionSummary & { documentJson: string };

type DraftWrite = { expectedVersion: number; title: string; documentJson: string };

export function draftPath(pageId: string): string {
  if (!isPositiveLong(pageId)) throw new ApiError('validation', null, null, null);
  return `/api/v1/admin/pages/${pageId}`;
}

export async function readDraft(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  pageId = DRAFT_PAGE_ID,
) {
  return decodeSnapshot(
    await apiFetch<unknown>(
      draftPath(pageId),
      { method: 'GET', cache: 'no-store', signal },
      fetchImpl,
    ),
    pageId,
  );
}

export async function readDraftVersions(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  page: number,
  pageId = DRAFT_PAGE_ID,
): Promise<PageResponse<DraftVersionSummary>> {
  return readHistoryPage(fetchImpl, signal, `${draftPath(pageId)}/versions`, page, (row) =>
    isVersionSummary(row, pageId) ? row : null,
  );
}

export async function readHistoryPage<T extends { version: number }>(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  path: string,
  page: number,
  decode: (value: unknown) => T | null,
): Promise<PageResponse<T>> {
  const value = await apiFetch<unknown>(
    `${path}?page=${page}&size=${HISTORY_PAGE_SIZE}`,
    { method: 'GET', cache: 'no-store', signal },
    fetchImpl,
  );
  if (
    !isRecord(value) ||
    value.page !== page ||
    value.size !== HISTORY_PAGE_SIZE ||
    !isCount(value.totalElements) ||
    !isCount(value.totalPages) ||
    value.totalPages !== Math.ceil(value.totalElements / HISTORY_PAGE_SIZE) ||
    !Array.isArray(value.contents) ||
    value.contents.length > HISTORY_PAGE_SIZE
  ) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  const contents: T[] = [];
  for (const valueRow of value.contents as unknown[]) {
    const row = decode(valueRow);
    const previous = contents.at(-1);
    if (!row || (previous && previous.version <= row.version)) {
      throw new ApiError('invalidResponse', null, null, null);
    }
    contents.push(row);
  }
  const expectedLength = Math.max(
    0,
    Math.min(HISTORY_PAGE_SIZE, value.totalElements - page * HISTORY_PAGE_SIZE),
  );
  if (contents.length !== expectedLength) throw new ApiError('invalidResponse', null, null, null);
  return {
    contents,
    page,
    size: HISTORY_PAGE_SIZE,
    totalElements: value.totalElements,
    totalPages: value.totalPages,
  };
}

export async function readDraftVersion(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  slug: string,
  version: number,
  pageId = DRAFT_PAGE_ID,
): Promise<DraftVersion> {
  const value = await apiFetch<unknown>(
    `${draftPath(pageId)}/versions/${version}`,
    { method: 'GET', cache: 'no-store', signal },
    fetchImpl,
  );
  if (isRecord(value) && value.slug === slug && value.version === version) {
    const { documentJson } = value;
    if (typeof documentJson === 'string' && isVersionSummary(value, pageId)) {
      // The history API exposes stored JSON even if it no longer meets the current write rules.
      return { ...value, documentJson };
    }
  }
  throw new ApiError('invalidResponse', null, null, null);
}

function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function isVersionSummary(value: unknown, pageId: string): value is DraftVersionSummary {
  return (
    isRecord(value) &&
    value.pageId === pageId &&
    isVersion(value.version) &&
    typeof value.title === 'string' &&
    isVersion(value.schemaVersion) &&
    isPositiveLong(value.authoredBy) &&
    typeof value.createdAt === 'string' &&
    value.createdAt.endsWith('Z') &&
    Number.isFinite(Date.parse(value.createdAt))
  );
}

export async function saveDraft(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  base: DraftSnapshot,
  items: EditorBlock[],
  pageId = DRAFT_PAGE_ID,
): Promise<DraftSnapshot> {
  const json: DraftWrite = {
    expectedVersion: base.version,
    title: base.title,
    documentJson: JSON.stringify(toDocument(items, base.document.schemaVersion)),
  };
  const error =
    draftContentProblem(items) ?? draftWriteProblem(json.expectedVersion, json.documentJson);
  if (error) throw new Error(error);

  const saved = decodeSnapshot(
    await apiFetch<unknown>(draftPath(pageId), { method: 'PUT', json, signal }, fetchImpl),
    pageId,
  );
  if (
    saved.version !== base.version + 1 ||
    saved.slug !== base.slug ||
    saved.title !== json.title ||
    saved.documentJson !== json.documentJson
  ) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  return saved;
}

export function isDraftConflict(cause: unknown): boolean {
  return cause instanceof ApiError && cause.status === 409 && cause.code === DRAFT_CONFLICT;
}

export function decodeDraftWrite(body: unknown): DraftWrite | null {
  if (typeof body !== 'string') return null;
  const value = parseJson(body);
  if (
    !hasFields(value, 'expectedVersion', 'title', 'documentJson') ||
    !isVersion(value.expectedVersion) ||
    !isDraftTitle(value.title) ||
    typeof value.documentJson !== 'string' ||
    !decodeDocument(value.documentJson)
  ) {
    return null;
  }
  return {
    expectedVersion: value.expectedVersion,
    title: value.title,
    documentJson: value.documentJson,
  };
}

export function decodeSnapshot(value: unknown, pageId: string): DraftSnapshot {
  if (
    isRecord(value) &&
    value.pageId === pageId &&
    isDraftSlug(value.slug) &&
    isVersion(value.version) &&
    isDraftTitle(value.title) &&
    isSchemaVersion(value.schemaVersion) &&
    isPositiveLong(value.authoredBy) &&
    typeof value.createdAt === 'string' &&
    value.createdAt.endsWith('Z') &&
    Number.isFinite(Date.parse(value.createdAt)) &&
    typeof value.documentJson === 'string'
  ) {
    const document = decodeDocument(value.documentJson);
    if (document?.schemaVersion === value.schemaVersion) {
      return {
        slug: value.slug,
        title: value.title,
        version: value.version,
        documentJson: value.documentJson,
        document,
      };
    }
  }
  throw new ApiError('invalidResponse', null, null, null);
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return null;
  }
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function hasFields<T extends string>(value: unknown, ...fields: T[]): value is Record<T, unknown> {
  return (
    isRecord(value) &&
    Object.keys(value).length === fields.length &&
    fields.every((field) => Object.hasOwn(value, field))
  );
}

export function isVersion(value: unknown): value is number {
  return (
    typeof value === 'number' && Number.isSafeInteger(value) && value > 0 && value <= MAX_VERSION
  );
}

function isSchemaVersion(value: unknown): value is SchemaVersion {
  return value === 1 || value === 2;
}

function isSpan(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1 && value <= 12;
}

export function isPositiveLong(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^[1-9][0-9]{0,18}$(?![\s\S])/.test(value) &&
    (value.length < 19 || value <= '9223372036854775807')
  );
}

function textProblem(text: string, limit: number): string | null {
  if (text.length === 0) return '텍스트를 입력해 주세요.';
  if (text.length > limit)
    return `텍스트는 UTF-16 단위 ${limit.toLocaleString('ko-KR')}개 이하여야 합니다.`;
  if (/[<>\p{Cc}\p{Cf}\p{Cs}]/u.test(text)) {
    return '꺾쇠, 제어·서식 문자, 쌍이 없는 서로게이트는 사용할 수 없습니다.';
  }
  return null;
}

function isText(value: unknown, limit: number): value is string {
  return typeof value === 'string' && textProblem(value, limit) === null;
}

export function textRunProblem(text: string): string | null {
  return textProblem(text, MAX_RUN_TEXT_UNITS);
}

export function heroTitleProblem(text: string, required: boolean): string | null {
  if (!required && text === '') return null;
  if (isPageDocumentHeroHeading(text)) return null;
  return textProblem(text, pageDocumentHeroTitleLimit) ?? '보이는 글자를 하나 이상 입력해 주세요.';
}

export function localizedBodyProblem(text: string, required: boolean): string | null {
  if (!required && text === '') return null;
  const textWithoutLineFeeds = text.replaceAll('\n', ' ');
  if (isPageDocumentStoryBody(text)) return null;
  return (
    textProblem(textWithoutLineFeeds, pageDocumentStoryBodyLimit) ??
    '보이는 글자를 하나 이상 입력해 주세요.'
  );
}

export function referenceProblem(type: ReferenceType, referenceId: string): string | null {
  return isPositiveLong(referenceId)
    ? null
    : `유효한 ${REFERENCE_NAMES[type]} ID를 숫자로 입력해 주세요.`;
}

const LOCALIZED_BLOCK_LABELS = { hero: '히어로', story: '스토리', detail: '디테일' } as const;

function contentProblem(block: Block): string | null {
  switch (block.type) {
    case 'group':
      for (const child of block.children) {
        const error = contentProblem(child);
        if (error) return error;
      }
      return null;
    case 'text':
      return block.runs.some(({ text }) => textRunProblem(text) !== null)
        ? '텍스트 입력 오류를 수정한 뒤 초안을 저장해 주세요.'
        : null;
    case 'product':
    case 'look':
      return referenceProblem(block.type, referenceIdOf(block))
        ? `${REFERENCE_NAMES[block.type]} ID 입력 오류를 수정한 뒤 초안을 저장해 주세요.`
        : null;
    case 'spacer':
      return isPageDocumentSpacerSize(block.size) ? null : '올바른 여백 크기를 골라 주세요.';
    case 'hero':
    case 'story':
    case 'detail': {
      const label = LOCALIZED_BLOCK_LABELS[block.type];
      if (heroTitleProblem(block.title.ko, true) || heroTitleProblem(block.title.en ?? '', false)) {
        return `${label} 제목 입력 오류를 수정한 뒤 초안을 저장해 주세요.`;
      }
      if (
        block.type !== 'hero' &&
        (localizedBodyProblem(block.body.ko, true) ||
          localizedBodyProblem(block.body.en ?? '', false))
      ) {
        return `${label} 본문 입력 오류를 수정한 뒤 초안을 저장해 주세요.`;
      }
      return block.image ? managedImageProblem(block.image) : null;
    }
    case 'image':
      // 판독한 이미지는 이미 맞다. 편집(FE-2)으로 생긴 미완성 블록만 여기서 걸린다
      return managedImageProblem(block);
  }
}

function managedImageProblem(image: ManagedImage): string | null {
  if (!isAssetId(image.assetId)) return '이미지를 올린 뒤 초안을 저장해 주세요.';
  if (!image.decorative && (imageAltProblem(image.alt.ko) || imageAltProblem(image.alt.en))) {
    return '이미지의 국문·영문 대체 텍스트를 입력하거나 장식 이미지로 표시한 뒤 초안을 저장해 주세요.';
  }
  return null;
}

export function draftContentProblem(items: EditorBlock[]): string | null {
  for (const { block } of items) {
    const error = contentProblem(block);
    if (error) return error;
  }
  return null;
}

export function isDraftSlug(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length <= 80 &&
    /^[a-z0-9]+(?:-[a-z0-9]+)*$(?![\s\S])/.test(value)
  );
}

export function isDraftTitle(value: unknown): value is string {
  // Java String.isBlank() excludes the three no-break space characters.
  return (
    isText(value, 100) &&
    !/^[ \u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]+$/u.test(value)
  );
}

function decodeRuns(value: unknown): Extract<Block, { type: 'text' }>['runs'] | null {
  if (!Array.isArray(value) || value.length < 1 || value.length > 32) return null;
  const runs: Extract<Block, { type: 'text' }>['runs'] = [];
  for (const run of value as unknown[]) {
    if (
      !hasFields(run, 'text', 'marks') ||
      !isText(run.text, MAX_RUN_TEXT_UNITS) ||
      !Array.isArray(run.marks)
    ) {
      return null;
    }
    const marks: ('bold' | 'italic')[] = [];
    for (const mark of run.marks as unknown[]) {
      if ((mark !== 'bold' && mark !== 'italic') || marks.includes(mark)) return null;
      marks.push(mark);
    }
    runs.push({ text: run.text, marks });
  }
  return runs;
}

function fitsDocumentLimit(text: string): boolean {
  return (
    text.length <= MAX_DOCUMENT_BYTES && new TextEncoder().encode(text).length <= MAX_DOCUMENT_BYTES
  );
}

function countBlocks(blocks: Block[]): number {
  return blocks.reduce(
    (count, block) => count + 1 + (block.type === 'group' ? countBlocks(block.children) : 0),
    0,
  );
}

export function fitsDraftAddLimits(document: PageDocument): boolean {
  return countBlocks(document.blocks) <= MAX_BLOCKS && fitsDocumentLimit(JSON.stringify(document));
}

export function draftWriteProblem(version: number, documentJson: string): string | null {
  if (version === MAX_VERSION) return '다음 초안 버전을 만들 수 없습니다.';
  if (!fitsDocumentLimit(documentJson)) return '초안 문서는 UTF-8 기준 64 KiB 이하여야 합니다.';
  return null;
}

const ASSET_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$(?![\s\S])/;

/** 자산 ID는 소문자 정규 UUID 문자열이다(스키마 2) */
export function isAssetId(value: unknown): value is string {
  return typeof value === 'string' && ASSET_ID.test(value);
}

/**
 * 대체 텍스트 한 언어 값의 입력 오류. 서버 저장 규칙과 같게 1~160 UTF-16 단위, 꺾쇠·제어·서식 문자·쌍이 없는 서로게이트 금지,
 * 앞뒤 공백 없음, 결합 기호·채움 문자·공백만으로 된 값 금지를 확인한다. 판독(`isImageAltText`)과 편집 화면이 이 함수 하나를 쓴다.
 * JS의 `trim()`과 `\s`는 같은 공백 집합(전각 공백·줄 바꿈 없는 공백·줄 구분자 포함)을 쓴다.
 */
export function imageAltProblem(text: string): string | null {
  if (text.trim() === '') return '대체 텍스트를 입력해 주세요.';
  const problem = textProblem(text, MAX_IMAGE_ALT_UNITS);
  if (problem) return problem;
  if (text.trim() !== text) return '앞뒤 공백 없이 입력해 주세요.';
  if (!/[^\p{M}\s\u115F\u1160\u3164\uFFA0\u2800]/u.test(text)) {
    return '보이는 글자를 하나 이상 입력해 주세요.';
  }
  return null;
}

function isImageAltText(value: unknown): value is string {
  return typeof value === 'string' && imageAltProblem(value) === null;
}

function decodeImageAlt(value: unknown): ImageAlt | null {
  if (!hasFields(value, 'ko', 'en') || !isImageAltText(value.ko) || !isImageAltText(value.en)) {
    return null;
  }
  return { ko: value.ko, en: value.en };
}

const BLOCK_LAYOUT = ['type', 'desktopSpan', 'mobileSpan'] as const;

/** 이미지 블록과 현지화 블록의 이미지 참조에 같은 자산·대체 텍스트 규칙을 적용한다 */
function decodeManagedImage(value: unknown, base: readonly string[] = []): ManagedImage | null {
  if (!isRecord(value) || !isAssetId(value.assetId)) return null;
  const { assetId, decorative } = value;
  if (decorative === true && hasFields(value, ...base, 'assetId', 'decorative')) {
    return { assetId, decorative };
  }
  if (decorative === false && hasFields(value, ...base, 'assetId', 'decorative', 'alt')) {
    const alt = decodeImageAlt(value.alt);
    if (alt) return { assetId, decorative, alt };
  }
  return null;
}

export function draftImageOptions(items: readonly EditorBlock[]): ManagedImage[] {
  const images = new Map<string, ManagedImage>();

  function collect(block: Block) {
    if (block.type === 'group') block.children.forEach(collect);
    const image =
      block.type === 'image'
        ? decodeManagedImage(block, BLOCK_LAYOUT)
        : isLocalizedBlock(block)
          ? decodeManagedImage(block.image)
          : null;
    if (image && !images.has(image.assetId)) images.set(image.assetId, image);
  }

  items.forEach(({ block }) => collect(block));
  return [...images.values()];
}

/**
 * 저장 문서 원문을 편집 모델로 읽는다. 스키마 1·2를 받고 `image`는 스키마 2에서만 받는다.
 * 블록 하나라도 계약과 다르면 문서 전체를 읽지 않는다(편집기가 모르는 원문을 덮어쓰지 않게).
 */
export function decodeDocument(text: string): PageDocument | null {
  if (!fitsDocumentLimit(text)) return null;
  const value = parseJson(text);
  if (!hasFields(value, 'schemaVersion', 'blocks') || !isSchemaVersion(value.schemaVersion)) {
    return null;
  }
  const { schemaVersion } = value;
  let count = 0;

  function decodeBlocks(value: unknown, depth: number): Block[] | null {
    if (!Array.isArray(value) || depth > MAX_BLOCK_DEPTH) return null;
    const blocks: Block[] = [];
    for (const block of value as unknown[]) {
      count += 1;
      if (
        count > MAX_BLOCKS ||
        !isRecord(block) ||
        !isSpan(block.desktopSpan) ||
        !isSpan(block.mobileSpan)
      ) {
        return null;
      }
      const { type, desktopSpan, mobileSpan } = block;
      const layout = { desktopSpan, mobileSpan };
      switch (type) {
        case 'group': {
          if (!hasFields(block, 'type', 'desktopSpan', 'mobileSpan', 'children')) return null;
          const children = decodeBlocks(block.children, depth + 1);
          if (!children?.length) return null;
          blocks.push({ type, ...layout, children });
          break;
        }
        case 'text': {
          if (!hasFields(block, 'type', 'desktopSpan', 'mobileSpan', 'runs')) return null;
          const runs = decodeRuns(block.runs);
          if (!runs) return null;
          blocks.push({ type, ...layout, runs });
          break;
        }
        case 'product':
          if (
            !hasFields(block, 'type', 'desktopSpan', 'mobileSpan', 'productId') ||
            !isPositiveLong(block.productId)
          ) {
            return null;
          }
          blocks.push({ type, ...layout, productId: block.productId });
          break;
        case 'look':
          if (
            !hasFields(block, 'type', 'desktopSpan', 'mobileSpan', 'lookId') ||
            !isPositiveLong(block.lookId)
          ) {
            return null;
          }
          blocks.push({ type, ...layout, lookId: block.lookId });
          break;
        case 'spacer':
          if (
            !hasFields(block, 'type', 'desktopSpan', 'mobileSpan', 'size') ||
            !isPageDocumentSpacerSize(block.size)
          ) {
            return null;
          }
          blocks.push({ type, ...layout, size: block.size });
          break;
        case 'image': {
          const image = schemaVersion === 2 ? decodeManagedImage(block, BLOCK_LAYOUT) : null;
          if (!image) return null;
          blocks.push({ type, ...layout, ...image });
          break;
        }
        case 'hero':
        case 'story':
        case 'detail': {
          const { title: rawTitle, body: rawBody, image: rawImage } = block;
          const title = readPageDocumentHeroTitle(rawTitle);
          if (!title) return null;
          const body = type === 'hero' ? null : readPageDocumentStoryBody(rawBody);
          const content: LocalizedBlock | null =
            type === 'hero' ? { type, ...layout, title } : body && { type, ...layout, title, body };
          if (!content) return null;
          const fields =
            type === 'hero' ? [...BLOCK_LAYOUT, 'title'] : [...BLOCK_LAYOUT, 'title', 'body'];
          if (hasFields(block, ...fields)) {
            blocks.push(content);
            break;
          }
          if (schemaVersion !== 2 || !hasFields(block, ...fields, 'image')) return null;
          const image = decodeManagedImage(rawImage);
          if (!image) return null;
          blocks.push({ ...content, image });
          break;
        }
        default:
          return null;
      }
    }
    return blocks;
  }

  const blocks = decodeBlocks(value.blocks, 1);
  return blocks && { schemaVersion, blocks };
}

/** 버전 단건(이력·게시본)의 원문을 읽는다. 응답의 `schemaVersion`과 원문이 다르면 읽지 않는다 */
export function decodeVersionDocument({
  schemaVersion,
  documentJson,
}: Pick<DraftVersion, 'schemaVersion' | 'documentJson'>): PageDocument | null {
  const document = decodeDocument(documentJson);
  return document?.schemaVersion === schemaVersion ? document : null;
}
