import { arrayMove } from '@dnd-kit/sortable';

export const SPANS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
export const MAX_BLOCK_DEPTH = 4;
export type SpanField = 'desktopSpan' | 'mobileSpan';

export type TextMark = 'bold' | 'italic';
type TextRun = { text: string; marks: TextMark[] };

export type Block = Record<SpanField, number> &
  (
    | { type: 'group'; children: Block[] }
    | { type: 'text'; runs: TextRun[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
  );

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

export type DocumentV1 = { schemaVersion: 1; blocks: Block[] };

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
} satisfies Record<Block['type'], Block>;

function toEditorBlock(block: Block, count: number, sampleLabels: boolean): EditorBlock {
  const name = BLOCK_NAMES[block.type];
  const { key } = name;
  const label = sampleLabels && 'sampleLabel' in name ? name.sampleLabel : name.label;
  return count === 1
    ? { key, label, block }
    : { key: `${key}-${count}`, label: `${label} ${count}`, block };
}

export function toEditorBlocks({ blocks }: DocumentV1, sampleLabels = false): EditorBlock[] {
  const counts = { text: 0, product: 0, look: 0, group: 0 };
  return blocks.map((block) => toEditorBlock(block, ++counts[block.type], sampleLabels));
}

export function createTopLevelBlock(
  items: EditorBlock[],
  type: Block['type'],
  referenceId: string | undefined,
  sampleLabels: boolean,
): EditorBlock {
  const count = items.filter(({ block }) => block.type === type).length;
  return toEditorBlock(createBlock(type, referenceId), count + 1, sampleLabels);
}

function createBlock(type: Block['type'], referenceId?: string): Block {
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
  type: Block['type'],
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

export function toDocument(items: EditorBlock[]): DocumentV1 {
  return { schemaVersion: 1, blocks: items.map(({ block }) => block) };
}
