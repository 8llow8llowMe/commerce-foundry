import {
  isPageDocumentSpacerSize,
  readPageDocumentHeroTitle,
  readPageDocumentStoryBody,
  type PageDocumentHeroTitle,
  type PageDocumentSpacerSize,
  type PageDocumentStoryBody,
} from '@cf/ui';
import { isPageAssetId } from '@/lib/page-document/image-path';

const MAX_DOCUMENT_BYTES = 65_536;
const MAX_DEPTH = 4;
const MAX_BLOCKS = 60;
const MAX_LONG = '9223372036854775807';
const MAX_MANAGED_IMAGE_ALT = 160;

type Span = { desktopSpan: number; mobileSpan: number };
type TextMark = 'bold' | 'italic';
type TextRun = { text: string; marks: TextMark[] };
/** 의미 있는 이미지의 대체 텍스트. 국문 · 영문을 따로 둔다(스키마 2, 2026-12-16 결정) */
export type PageImageAlt = { ko: string; en: string };
export type PageDocumentImageContent =
  { assetId: string; decorative: true } | { assetId: string; decorative: false; alt: PageImageAlt };
type ImageBlock = { type: 'image' } & PageDocumentImageContent;
type HeroBlock = {
  type: 'hero';
  title: PageDocumentHeroTitle;
  image?: PageDocumentImageContent;
};
type EditorialBodyBlock = {
  type: 'story' | 'detail';
  title: PageDocumentHeroTitle;
  body: PageDocumentStoryBody;
  image?: PageDocumentImageContent;
};

export type PageDocumentBlock = Span &
  (
    | { type: 'group'; children: PageDocumentBlock[] }
    | { type: 'text'; runs: TextRun[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
    | { type: 'spacer'; size: PageDocumentSpacerSize }
    | ImageBlock
    | HeroBlock
    | EditorialBodyBlock
  );

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isSpan(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1 && value <= 12;
}

function isReferenceId(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^[1-9][0-9]{0,18}$/.test(value) &&
    (value.length < MAX_LONG.length || value <= MAX_LONG)
  );
}

function readRuns(value: unknown): TextRun[] | null {
  if (!Array.isArray(value) || value.length < 1 || value.length > 32) return null;

  const runs: TextRun[] = [];
  for (const run of value) {
    if (!isRecord(run)) return null;
    const { text, marks } = run;
    if (typeof text !== 'string' || text.length < 1 || text.length > 2048) return null;
    if (!Array.isArray(marks) || marks.length > 2) return null;

    const allowedMarks: TextMark[] = [];
    for (const mark of marks) {
      if ((mark !== 'bold' && mark !== 'italic') || allowedMarks.includes(mark)) return null;
      allowedMarks.push(mark);
    }
    runs.push({ text, marks: allowedMarks });
  }
  return runs;
}

function nonBlank(value: unknown): value is string {
  return typeof value === 'string' && value.trim() !== '';
}

/**
 * 이미지 블록 계약(`backend/docs/page-document-guide.md` 스키마 2): 장식 이미지는 `decorative: true` 이고 `alt` 가 없다.
 * 의미 있는 이미지는 `decorative: false` 와 비지 않은 국문 · 영문 `alt` 문자열을 가진다. 그 밖은 블록 하나만 건너뛴다.
 */
function readImage(value: Record<string, unknown>): PageDocumentImageContent | null {
  const { assetId, decorative, alt } = value;
  if (!isPageAssetId(assetId)) return null;
  if (decorative === true) {
    return 'alt' in value ? null : { assetId, decorative };
  }
  if (decorative !== false || !isRecord(alt) || !nonBlank(alt.ko) || !nonBlank(alt.en)) return null;
  return { assetId, decorative, alt: { ko: alt.ko, en: alt.en } };
}

function isManagedImageAlt(text: string): boolean {
  return (
    text.length <= MAX_MANAGED_IMAGE_ALT &&
    text.trim() === text &&
    !/[<>\p{Cc}\p{Cf}\p{Cs}]/u.test(text) &&
    /[^\p{M}\s\u115F\u1160\u3164\uFFA0\u2800]/u.test(text)
  );
}

function readEditorialImage(image: unknown): PageDocumentImageContent | null {
  if (!isRecord(image)) return null;
  const media = readImage(image);
  if (!media || Object.keys(image).length !== (media.decorative ? 2 : 3)) return null;
  if (
    !media.decorative &&
    (!isRecord(image.alt) ||
      Object.keys(image.alt).length !== 2 ||
      ![media.alt.ko, media.alt.en].every(isManagedImageAlt))
  ) {
    return null;
  }
  return media;
}

function readEditorialBlock(
  value: Record<string, unknown>,
  type: HeroBlock['type'] | EditorialBodyBlock['type'],
  imageAllowed: boolean,
): HeroBlock | EditorialBodyBlock | null {
  const title = readPageDocumentHeroTitle(value.title);
  const hasImage = 'image' in value;
  const textFieldCount = type === 'hero' ? 4 : 5;
  if (!title || Object.keys(value).length !== textFieldCount + Number(hasImage)) return null;

  const image = hasImage && imageAllowed ? readEditorialImage(value.image) : null;
  if (hasImage && !image) return null;
  const content = image ? { title, image } : { title };
  if (type === 'hero') return { type, ...content };

  const body = readPageDocumentStoryBody(value.body);
  return body ? { type, ...content, body } : null;
}

/**
 * 렌더링할 필드만 읽는다. 이미지와 히어로·스토리·디테일의 첨부 사진은 스키마 2 에서만 읽는다.
 * 모르는 블록과 잘못된 블록은 형제의 순서에 영향을 주지 않는다.
 */
export function readPageDocumentBlocks(documentJson: string): PageDocumentBlock[] {
  if (
    typeof documentJson !== 'string' ||
    documentJson.length > MAX_DOCUMENT_BYTES ||
    new TextEncoder().encode(documentJson).length > MAX_DOCUMENT_BYTES
  ) {
    return [];
  }

  let root: unknown;
  try {
    root = JSON.parse(documentJson);
  } catch {
    return [];
  }
  if (!isRecord(root) || !Array.isArray(root.blocks)) return [];
  const { schemaVersion } = root;
  if (schemaVersion !== 1 && schemaVersion !== 2) return [];

  let remaining = MAX_BLOCKS;
  return readBlocks(root.blocks, 1);

  function readBlocks(values: unknown[], depth: number): PageDocumentBlock[] {
    if (depth > MAX_DEPTH) return [];

    const blocks: PageDocumentBlock[] = [];
    for (const value of values) {
      if (remaining === 0) break;
      remaining -= 1;
      const block = readBlock(value, depth);
      if (block) blocks.push(block);
    }
    return blocks;
  }

  function readBlock(value: unknown, depth: number): PageDocumentBlock | null {
    if (!isRecord(value)) return null;
    const { type, desktopSpan, mobileSpan } = value;
    if (!isSpan(desktopSpan) || !isSpan(mobileSpan)) return null;
    const spans = { desktopSpan, mobileSpan };

    switch (type) {
      case 'group': {
        if (!Array.isArray(value.children)) return null;
        const children = readBlocks(value.children, depth + 1);
        return children.length ? { ...spans, type, children } : null;
      }
      case 'text': {
        const runs = readRuns(value.runs);
        return runs ? { ...spans, type, runs } : null;
      }
      case 'product':
        return isReferenceId(value.productId)
          ? { ...spans, type, productId: value.productId }
          : null;
      case 'look':
        return isReferenceId(value.lookId) ? { ...spans, type, lookId: value.lookId } : null;
      case 'spacer':
        return Object.keys(value).length === 4 && isPageDocumentSpacerSize(value.size)
          ? { ...spans, type, size: value.size }
          : null;
      case 'image': {
        if (schemaVersion !== 2) return null;
        const image = readImage(value);
        return image ? { ...spans, type, ...image } : null;
      }
      case 'hero':
      case 'story':
      case 'detail': {
        const block = readEditorialBlock(value, type, schemaVersion === 2);
        return block ? { ...spans, ...block } : null;
      }
      default:
        return null;
    }
  }
}
