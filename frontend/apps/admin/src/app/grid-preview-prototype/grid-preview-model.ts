import { arrayMove } from '@dnd-kit/sortable';

export const SPANS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
export const MAX_BLOCK_DEPTH = 4;
export type SpanField = 'desktopSpan' | 'mobileSpan';

export type TextMark = 'bold' | 'italic';
type TextRun = { text: string; marks: TextMark[] };

/** 의미 있는 이미지의 국문·영문 대체 텍스트(스키마 2, `backend/docs/page-document-guide.md` 문서 스키마 2) */
export type ImageAlt = { ko: string; en: string };

/**
 * 스키마 2 이미지 블록의 두 형태. 장식 이미지는 `alt` 키가 없고, 의미 있는 이미지는 국·영문 `alt`가 둘 다 있다.
 * 이 편집기(FE-1b)는 서버가 저장한 값을 그대로 보존하고 칸 수·순서만 바꾼다.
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
/** 편집기에서 새로 추가할 수 있는 유형. 이미지 추가는 업로드와 함께 후속(FE-2)이다 */
export type AddableBlockType = Exclude<Block['type'], 'image'>;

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

const NEW_BLOCKS = {
  text: NEW_TEXT,
  product: { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
  look: { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
  group: { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [NEW_TEXT] },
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

function createBlock(type: AddableBlockType, referenceId?: string): Block {
  if (referenceId !== undefined) {
    if (type === 'product') return { ...NEW_BLOCKS.product, productId: referenceId };
    if (type === 'look') return { ...NEW_BLOCKS.look, lookId: referenceId };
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

/**
 * 편집 목록을 저장 문서로. 스키마 버전은 연 문서의 것을 그대로 쓴다(기존 2면 2, 1이면 1).
 * 스키마 1 문서에 이미지가 생길 때 2로 올리는 것은 이미지 추가(FE-2)의 몫이다.
 */
export function toDocument(items: EditorBlock[], schemaVersion: SchemaVersion = 1): PageDocument {
  return { schemaVersion, blocks: items.map(({ block }) => block) };
}
