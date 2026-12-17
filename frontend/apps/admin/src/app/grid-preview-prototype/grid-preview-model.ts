import { arrayMove } from '@dnd-kit/sortable';

export const SPANS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
export const MAX_BLOCK_DEPTH = 4;
export type SpanField = 'desktopSpan' | 'mobileSpan';

export type TextMark = 'bold' | 'italic';
type TextRun = { text: string; marks: TextMark[] };

/** 의미 있는 이미지의 국문·영문 대체 텍스트(스키마 2, `backend/docs/page-document-guide.md` 문서 스키마 2) */
export type ImageAlt = { ko: string; en: string };

export type ImageAltLocale = keyof ImageAlt;

/**
 * 스키마 2 이미지 블록의 두 형태. 장식 이미지는 `alt` 키가 없고, 의미 있는 이미지는 국·영문 `alt`가 둘 다 있다.
 * 판독한 값은 그대로 보존한다. 이미지 편집(FE-2, 플래그)이 켜져 있으면 자산 교체·장식 여부·대체 텍스트를 바꾼다.
 * 편집 중에는 대체 텍스트가 비어 있거나 규칙에 맞지 않을 수 있고, 그동안 저장을 막는다(`draftContentProblem`).
 */
type ImageContent = { type: 'image'; assetId: string } & (
  { decorative: true } | { decorative: false; alt: ImageAlt }
);

export type Block = Record<SpanField, number> &
  (
    | { type: 'group'; children: Block[] }
    | { type: 'text'; runs: TextRun[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
    | ImageContent
  );

export type ImageBlock = Extract<Block, { type: 'image' }>;
/** 편집기에서 새로 추가할 수 있는 유형. 이미지는 업로드로 확정한 자산 ID가 있어야 추가한다(플래그가 켜진 실제 페이지만) */
export type AddableBlockType = Block['type'];

type ReferenceBlock = Extract<Block, { type: 'product' | 'look' }>;
export type ReferenceType = ReferenceBlock['type'];

export const REFERENCE_NAMES = { product: '상품', look: '룩' } satisfies Record<
  ReferenceType,
  string
>;

export function isReferenceType(type: Block['type']): type is ReferenceType {
  return type === 'product' || type === 'look';
}

export function referenceIdOf(block: ReferenceBlock): string {
  return block.type === 'product' ? block.productId : block.lookId;
}

/** 편집기가 읽는 문서 스키마 버전. 이미지 블록은 2에서만 판독한다 */
export type SchemaVersion = 1 | 2;
export type PageDocument = { schemaVersion: SchemaVersion; blocks: Block[] };

export type EditorBlock = {
  key: string;
  label: string;
  block: Block;
};

const productId = '9007199254740993';
const lookId = '9223372036854775807';

export const sampleBlocks: EditorBlock[] = [
  {
    key: 'intro',
    label: '소개 문구',
    block: {
      type: 'text',
      desktopSpan: 12,
      mobileSpan: 12,
      runs: [
        { text: '봄 기획전', marks: ['bold'] },
        { text: ' · 상품과 룩을 한 페이지에서 소개합니다.', marks: [] },
      ],
    },
  },
  {
    key: 'product',
    label: '상품 참조',
    block: { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
  },
  {
    key: 'look',
    label: '샘플 룩',
    block: { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
  },
  {
    key: 'group',
    label: '샘플 그룹',
    block: {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: [
        {
          type: 'text',
          desktopSpan: 4,
          mobileSpan: 12,
          runs: [
            { text: '좁은 칸의 줄바꿈 예시', marks: ['italic'] },
            { text: ' · ' + 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'.repeat(3), marks: [] },
          ],
        },
        {
          type: 'group',
          desktopSpan: 8,
          mobileSpan: 12,
          children: [
            { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
            { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
          ],
        },
      ],
    },
  },
];

const BLOCK_NAMES = {
  text: { key: 'intro', label: '소개 문구' },
  product: { key: 'product', label: '상품 참조' },
  look: { key: 'look', label: '룩 참조', sampleLabel: '샘플 룩' },
  group: { key: 'group', label: '그룹', sampleLabel: '샘플 그룹' },
  image: { key: 'image', label: '이미지' },
};

const NEW_TEXT: Block = {
  type: 'text',
  desktopSpan: 12,
  mobileSpan: 12,
  runs: [{ text: '새 소개 문구', marks: [] }],
};

const EMPTY_ALT: ImageAlt = { ko: '', en: '' };

const NEW_BLOCKS = {
  text: NEW_TEXT,
  product: { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
  look: { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
  group: { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [NEW_TEXT] },
  // 새 이미지는 의미 있는 이미지로 시작한다. 대체 텍스트를 채우거나 장식 이미지로 표시해야 저장할 수 있다
  image: {
    type: 'image',
    desktopSpan: 12,
    mobileSpan: 12,
    assetId: '',
    decorative: false,
    alt: EMPTY_ALT,
  },
} satisfies Record<AddableBlockType, Block>;

function toEditorBlock(block: Block, count: number, sampleLabels: boolean): EditorBlock {
  const name = BLOCK_NAMES[block.type];
  const { key } = name;
  const label = sampleLabels && 'sampleLabel' in name ? name.sampleLabel : name.label;
  return count === 1
    ? { key, label, block }
    : { key: `${key}-${count}`, label: `${label} ${count}`, block };
}

export function toEditorBlocks({ blocks }: PageDocument, sampleLabels = false): EditorBlock[] {
  const counts = { text: 0, product: 0, look: 0, group: 0, image: 0 };
  return blocks.map((block) => toEditorBlock(block, ++counts[block.type], sampleLabels));
}

export function createTopLevelBlock(
  items: EditorBlock[],
  type: AddableBlockType,
  referenceId: string | undefined,
  sampleLabels: boolean,
): EditorBlock {
  const count = items.filter(({ block }) => block.type === type).length;
  return toEditorBlock(createBlock(type, referenceId), count + 1, sampleLabels);
}

/** `referenceId`는 상품·룩이면 참조 ID, 이미지면 확정한 자산 ID다 */
function createBlock(type: AddableBlockType, referenceId?: string): Block {
  if (referenceId !== undefined) {
    if (type === 'product') return { ...NEW_BLOCKS.product, productId: referenceId };
    if (type === 'look') return { ...NEW_BLOCKS.look, lookId: referenceId };
    if (type === 'image') return { ...NEW_BLOCKS.image, assetId: referenceId };
  }
  return NEW_BLOCKS[type];
}

export function reorderBlocks(items: EditorBlock[], from: number, to: number): EditorBlock[] {
  if (from === to || from < 0 || to < 0 || from >= items.length || to >= items.length) return items;
  return arrayMove(items, from, to);
}

export function updateBlockSpan(
  items: EditorBlock[],
  key: string,
  field: SpanField,
  span: number,
  path?: readonly number[],
): EditorBlock[] {
  if (!Number.isInteger(span) || span < 1 || span > 12) return items;
  return updateBlock(
    items,
    key,
    (block) => (block[field] === span ? block : { ...block, [field]: span }),
    path,
  );
}

export function updateTextRun(
  items: EditorBlock[],
  key: string,
  index: number,
  text: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateRun(items, key, index, (run) => (run.text === text ? run : { ...run, text }), path);
}

export function updateTextMark(
  items: EditorBlock[],
  key: string,
  index: number,
  mark: TextMark,
  checked: boolean,
  path?: readonly number[],
): EditorBlock[] {
  return updateRun(
    items,
    key,
    index,
    (run) => {
      if (run.marks.includes(mark) === checked) return run;
      const marks = checked ? [...run.marks, mark] : run.marks.filter((value) => value !== mark);
      return { ...run, marks };
    },
    path,
  );
}

function updateRun(
  items: EditorBlock[],
  key: string,
  index: number,
  edit: (run: TextRun) => TextRun,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) => {
      if (block.type !== 'text') return block;
      const run = block.runs[index];
      if (!run) return block;
      const updated = edit(run);
      if (updated === run) return block;
      const runs = [...block.runs];
      runs[index] = updated;
      return { ...block, runs };
    },
    path,
  );
}

export function appendGroupBlock(
  items: EditorBlock[],
  key: string,
  path: readonly number[],
  type: AddableBlockType,
  referenceId?: string,
): EditorBlock[] {
  const childDepth = path.length + 2;
  if (childDepth > MAX_BLOCK_DEPTH || (type === 'group' && childDepth === MAX_BLOCK_DEPTH)) {
    return items;
  }
  return updateBlock(
    items,
    key,
    (block) =>
      block.type === 'group'
        ? { ...block, children: [...block.children, createBlock(type, referenceId)] }
        : block,
    path,
  );
}

function updateBlock(
  items: EditorBlock[],
  key: string,
  edit: (block: Block) => Block,
  path: readonly number[] = [],
): EditorBlock[] {
  const position = items.findIndex((item) => item.key === key);
  const item = items[position];
  if (!item) return items;

  function visit(block: Block, depth: number): Block {
    if (depth === path.length) return edit(block);
    if (block.type !== 'group') return block;
    const index = path[depth]!;
    const child = block.children[index];
    if (!child) return block;
    const updated = visit(child, depth + 1);
    if (updated === child) return block;
    const children = [...block.children];
    children[index] = updated;
    return { ...block, children };
  }

  const block = visit(item.block, 0);
  if (block === item.block) return items;
  const next = [...items];
  next[position] = { ...item, block };
  return next;
}

export function updateReference(
  items: EditorBlock[],
  key: string,
  referenceId: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) => {
      if (block.type !== 'product' && block.type !== 'look') return block;
      if (referenceIdOf(block) === referenceId) return block;
      return block.type === 'product'
        ? { ...block, productId: referenceId }
        : { ...block, lookId: referenceId };
    },
    path,
  );
}

function updateImage(
  items: EditorBlock[],
  key: string,
  edit: (block: ImageBlock) => ImageBlock,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(items, key, (block) => (block.type === 'image' ? edit(block) : block), path);
}

/** 이미지 교체. 장식 여부와 대체 텍스트는 그대로 둔다 */
export function updateImageAsset(
  items: EditorBlock[],
  key: string,
  assetId: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateImage(
    items,
    key,
    (block) => (block.assetId === assetId ? block : { ...block, assetId }),
    path,
  );
}

/**
 * 장식 여부를 바꾼다. 장식이면 `alt` 키를 없애고, 의미 있는 이미지로 돌리면 `alt`(기본은 빈 값)를 둔다.
 * 키 순서는 판독(`decodeImageBlock`)과 같게 만들어 원문 대조가 어긋나지 않게 한다.
 */
export function updateImageDecorative(
  items: EditorBlock[],
  key: string,
  decorative: boolean,
  alt: ImageAlt = EMPTY_ALT,
  path?: readonly number[],
): EditorBlock[] {
  return updateImage(
    items,
    key,
    (block) => {
      if (block.decorative === decorative) return block;
      const { type, desktopSpan, mobileSpan, assetId } = block;
      return decorative
        ? { type, desktopSpan, mobileSpan, assetId, decorative: true }
        : { type, desktopSpan, mobileSpan, assetId, decorative: false, alt };
    },
    path,
  );
}

/** 의미 있는 이미지의 한 언어 대체 텍스트. 입력은 그대로 두고 검사는 저장 전에 한다 */
export function updateImageAlt(
  items: EditorBlock[],
  key: string,
  locale: ImageAltLocale,
  text: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateImage(
    items,
    key,
    (block) =>
      block.decorative || block.alt[locale] === text
        ? block
        : { ...block, alt: { ...block.alt, [locale]: text } },
    path,
  );
}

function hasImage(blocks: readonly Block[]): boolean {
  return blocks.some(
    (block) => block.type === 'image' || (block.type === 'group' && hasImage(block.children)),
  );
}

/**
 * 저장할 문서의 스키마 버전. 연 문서가 2면 2를 유지하고, 1이면 이미지 블록이 생길 때만 2로 올린다.
 * 이미지를 모두 빼도 2에서 1로 내리지 않는다(연 문서가 2이면 2). 스키마 1은 이미지를 받지 않는다.
 */
export function documentSchemaVersion(
  blocks: readonly Block[],
  baseVersion: SchemaVersion,
): SchemaVersion {
  return baseVersion === 2 || hasImage(blocks) ? 2 : 1;
}

/** 편집 목록을 저장 문서로. 스키마 버전은 `documentSchemaVersion` 규칙을 따른다 */
export function toDocument(items: EditorBlock[], schemaVersion: SchemaVersion = 1): PageDocument {
  const blocks = items.map(({ block }) => block);
  return { schemaVersion: documentSchemaVersion(blocks, schemaVersion), blocks };
}
