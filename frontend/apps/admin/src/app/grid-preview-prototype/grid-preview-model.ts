import type { PageDocumentHeroTitle, PageDocumentSpacerSize, PageDocumentStoryBody } from '@cf/ui';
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
export type ManagedImage = { assetId: string } & (
  { decorative: true } | { decorative: false; alt: ImageAlt }
);

export type Block = Record<SpanField, number> &
  (
    | { type: 'group'; children: Block[] }
    | { type: 'text'; runs: TextRun[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
    | { type: 'spacer'; size: PageDocumentSpacerSize }
    | { type: 'hero'; title: PageDocumentHeroTitle; image?: ManagedImage }
    | {
        type: 'story' | 'detail';
        title: PageDocumentHeroTitle;
        body: PageDocumentStoryBody;
        image?: ManagedImage;
      }
    | ({ type: 'image' } & ManagedImage)
  );

export type ImageBlock = Extract<Block, { type: 'image' }>;
export type LocalizedBlock = Extract<Block, { type: 'hero' | 'story' | 'detail' }>;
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

export function isLocalizedBlock(block: Block): block is LocalizedBlock {
  return block.type === 'hero' || block.type === 'story' || block.type === 'detail';
}

export function referenceIdOf(block: ReferenceBlock): string {
  return block.type === 'product' ? block.productId : block.lookId;
}

/** 편집기가 읽는 문서 스키마 버전. 이미지 블록은 2에서만 판독한다 */
export type SchemaVersion = 1 | 2;
export type PageDocument = { schemaVersion: SchemaVersion; blocks: Block[] };

/**
 * 그룹 하위 블록의 고정 키. `block.children`과 같은 모양의 나무이고 문서에는 쓰지 않는다.
 * 위치(index)는 앞 형제를 지우면 바뀌므로, 끝날 때를 모르는 일(이미지 업로드 완료)과 React 키는 이 키로 대상을 찾는다.
 */
export type ChildKey = { key: string; children: readonly ChildKey[] };

export type EditorBlock = {
  key: string;
  label: string;
  block: Block;
  /** 하위 블록을 더하거나 지운 뒤에만 둔다. 없으면 위치로 만든 기본 키(`childKeysOf`)다 */
  childKeys?: readonly ChildKey[];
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
  spacer: { key: 'spacer', label: '여백' },
  hero: { key: 'hero', label: '히어로' },
  story: { key: 'story', label: '스토리' },
  detail: { key: 'detail', label: '디테일' },
  image: { key: 'image', label: '이미지' },
} satisfies Record<AddableBlockType, { key: string; label: string; sampleLabel?: string }>;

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
  spacer: { type: 'spacer', desktopSpan: 12, mobileSpan: 12, size: 'md' },
  hero: { type: 'hero', desktopSpan: 12, mobileSpan: 12, title: { ko: '' } },
  story: { type: 'story', desktopSpan: 12, mobileSpan: 12, title: { ko: '' }, body: { ko: '' } },
  detail: { type: 'detail', desktopSpan: 12, mobileSpan: 12, title: { ko: '' }, body: { ko: '' } },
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
  const counts = {
    text: 0,
    product: 0,
    look: 0,
    group: 0,
    spacer: 0,
    hero: 0,
    story: 0,
    detail: 0,
    image: 0,
  };
  return blocks.map((block) => toEditorBlock(block, ++counts[block.type], sampleLabels));
}

export function createTopLevelBlock(
  items: EditorBlock[],
  type: AddableBlockType,
  referenceId: string | undefined,
  sampleLabels: boolean,
): EditorBlock {
  return createTopLevelItem(items, createBlock(type, referenceId), sampleLabels);
}

export function createProductPick(
  items: EditorBlock[],
  productIds: readonly string[],
): EditorBlock {
  return createTopLevelItem(
    items,
    {
      ...NEW_BLOCKS.group,
      children: productIds.map((productId) => ({
        ...NEW_BLOCKS.product,
        productId,
        desktopSpan: 3,
        mobileSpan: 6,
      })),
    },
    false,
  );
}

function createTopLevelItem(
  items: EditorBlock[],
  block: Block,
  sampleLabels: boolean,
): EditorBlock {
  // 블록을 지운 뒤에는 같은 유형의 개수와 번호가 어긋날 수 있다. 키(와 이름)가 겹치지 않는 번호를 고른다
  let count = items.filter((item) => item.block.type === block.type).length + 1;
  let item = toEditorBlock(block, count, sampleLabels);
  while (items.some(({ key }) => key === item.key)) {
    item = toEditorBlock(block, ++count, sampleLabels);
  }
  return item;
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

/** `groupPath` 그룹 안에서만 순서를 바꾼다. 고정 키도 같이 옮겨 블록(과 중첩 블록)을 따라가게 한다 */
export function moveGroupBlock(
  items: EditorBlock[],
  key: string,
  groupPath: readonly number[],
  from: number,
  to: number,
): EditorBlock[] {
  const next = updateBlock(
    items,
    key,
    (block) => {
      if (block.type !== 'group' || from === to || from < 0 || to < 0) return block;
      if (from >= block.children.length || to >= block.children.length) return block;
      return { ...block, children: arrayMove(block.children, from, to) };
    },
    groupPath,
  );
  return next === items
    ? items
    : withChildKeys(items, next, key, groupPath, (siblings) => arrayMove([...siblings], from, to));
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

export function updateSpacerSize(
  items: EditorBlock[],
  key: string,
  size: PageDocumentSpacerSize,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) => (block.type === 'spacer' && block.size !== size ? { ...block, size } : block),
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
  const child = createBlock(type, referenceId);
  const next = updateBlock(
    items,
    key,
    (block) =>
      block.type === 'group' ? { ...block, children: [...block.children, child] } : block,
    path,
  );
  return next === items
    ? items
    : withChildKeys(items, next, key, path, (siblings) => [
        ...siblings,
        { key: newChildKey(), children: defaultChildKeys(child) },
      ]);
}

let childKeySeq = 0;

/** 새로 더한 하위 블록의 키. 위치 기본 키(`c0`…)와 겹치지 않고 다시 쓰지 않는다 */
function newChildKey(): string {
  childKeySeq += 1;
  return `n${childKeySeq}`;
}

function defaultChildKeys(block: Block): readonly ChildKey[] {
  return block.type === 'group'
    ? block.children.map((child, index) => ({
        key: `c${index}`,
        children: defaultChildKeys(child),
      }))
    : [];
}

/** 블록의 하위 키 나무. 아직 하위 구조를 바꾸지 않았으면 위치로 만든 기본 키다 */
export function childKeysOf(item: EditorBlock): readonly ChildKey[] {
  return item.childKeys ?? defaultChildKeys(item.block);
}

/** 키 경로를 지금 위치로 바꾼다. 그 사이에 지워졌으면 `null`. 위쪽 블록 자체는 빈 경로다 */
export function findChildPath(
  items: readonly EditorBlock[],
  key: string,
  keyPath: readonly string[] = [],
): number[] | null {
  const item = items.find((candidate) => candidate.key === key);
  if (!item) return null;
  const path: number[] = [];
  let siblings = childKeysOf(item);
  for (const childKey of keyPath) {
    const index = siblings.findIndex((node) => node.key === childKey);
    if (index < 0) return null;
    path.push(index);
    siblings = siblings[index]!.children;
  }
  return path;
}

/**
 * 구조를 바꾼 목록(`next`)에 `groupPath` 그룹의 하위 키 목록을 맞춘다. 키는 바꾸기 전 목록(`before`)에서 읽으므로,
 * 처음 바꿀 때는 그때까지 화면이 쓰던 위치 기본 키가 그대로 고정된다.
 */
function withChildKeys(
  before: readonly EditorBlock[],
  next: EditorBlock[],
  key: string,
  groupPath: readonly number[],
  edit: (siblings: readonly ChildKey[]) => readonly ChildKey[],
): EditorBlock[] {
  function visit(tree: readonly ChildKey[], depth: number): readonly ChildKey[] {
    if (depth === groupPath.length) return edit(tree);
    const index = groupPath[depth]!;
    const node = tree[index];
    if (!node) return tree;
    const next = [...tree];
    next[index] = { ...node, children: visit(node.children, depth + 1) };
    return next;
  }
  const original = before.find((item) => item.key === key);
  if (!original) return next;
  const childKeys = visit(childKeysOf(original), 0);
  return next.map((item) => (item.key === key ? { ...item, childKeys } : item));
}

function countBlocks(blocks: readonly Block[]): number {
  return blocks.reduce(
    (total, block) => total + 1 + (block.type === 'group' ? countBlocks(block.children) : 0),
    0,
  );
}

/** 위쪽 블록 `key`의 `path` 위치 블록. 없으면 `undefined` */
export function blockAt(
  items: readonly EditorBlock[],
  key: string,
  path: readonly number[] = [],
): Block | undefined {
  let block = items.find((item) => item.key === key)?.block;
  for (const index of path) {
    block = block?.type === 'group' ? block.children[index] : undefined;
  }
  return block;
}

/** 블록을 지우면 함께 사라지는 하위 블록 수(중첩 포함) */
export function descendantCount(block: Block): number {
  return block.type === 'group' ? countBlocks(block.children) : 0;
}

/**
 * 블록 삭제(FE-3). 빈 경로면 위쪽 블록을, 아니면 그 위치의 하위 블록을 지운다. 그룹을 지우면 하위 블록도 함께 사라진다.
 * 서버는 빈 루트 배열은 받지만 빈 그룹은 거절하므로(`backend/docs/page-document-guide.md` 문서 스키마 1),
 * 그룹의 마지막 하위 블록은 지우지 않고 그대로 돌려준다(편집기는 삭제 버튼에서 미리 막고 이유를 보인다).
 */
export function removeBlock(
  items: EditorBlock[],
  key: string,
  path: readonly number[] = [],
): EditorBlock[] {
  if (path.length === 0) {
    const next = items.filter((item) => item.key !== key);
    return next.length === items.length ? items : next;
  }
  const groupPath = path.slice(0, -1);
  const index = path.at(-1)!;
  const next = updateBlock(
    items,
    key,
    (block) =>
      block.type === 'group' && block.children.length > 1 && index < block.children.length
        ? { ...block, children: block.children.filter((_, position) => position !== index) }
        : block,
    groupPath,
  );
  return next === items
    ? items
    : withChildKeys(items, next, key, groupPath, (siblings) =>
        siblings.filter((_, position) => position !== index),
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

export function updateLocalizedTitle(
  items: EditorBlock[],
  key: string,
  locale: keyof PageDocumentHeroTitle,
  text: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) =>
      isLocalizedBlock(block) && block.title[locale] !== text
        ? { ...block, title: { ...block.title, [locale]: text } }
        : block,
    path,
  );
}

export function updateLocalizedBody(
  items: EditorBlock[],
  key: string,
  locale: keyof PageDocumentStoryBody,
  text: string,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) =>
      isLocalizedBlock(block) && block.type !== 'hero' && block.body[locale] !== text
        ? { ...block, body: { ...block.body, [locale]: text } }
        : block,
    path,
  );
}

export function updateLocalizedImage(
  items: EditorBlock[],
  key: string,
  image: ManagedImage | undefined,
  path?: readonly number[],
): EditorBlock[] {
  return updateBlock(
    items,
    key,
    (block) => {
      if (!isLocalizedBlock(block) || block.image?.assetId === image?.assetId) return block;
      if (image) return { ...block, image };
      const next = { ...block };
      delete next.image;
      return next;
    },
    path,
  );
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
    (block) =>
      block.type === 'image' ||
      (isLocalizedBlock(block) && block.image !== undefined) ||
      (block.type === 'group' && hasImage(block.children)),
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
  const blocks = items.map(({ block }) => toStoredBlock(block));
  return { schemaVersion: documentSchemaVersion(blocks, schemaVersion), blocks };
}

function toStoredBlock(block: Block): Block {
  if (block.type === 'group') return { ...block, children: block.children.map(toStoredBlock) };
  if (block.type === 'hero') return { ...block, title: omitEmptyEnglish(block.title) };
  if (block.type === 'story' || block.type === 'detail') {
    return { ...block, title: omitEmptyEnglish(block.title), body: omitEmptyEnglish(block.body) };
  }
  return block;
}

function omitEmptyEnglish({ ko, en }: { ko: string; en?: string }) {
  return en ? { ko, en } : { ko };
}
