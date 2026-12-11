import { ApiError, apiFetch, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { isPositiveLong, isRecord } from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  REFERENCE_NAMES,
  type ReferenceType,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { FORBIDDEN_INLINE, LOAD_FAILED } from '@/lib/api-errors';
import { LOOKS_PATH, type LookList } from '@/lib/look/types';
import {
  DEFAULT_QUERY,
  KEYWORD_MAX,
  productsApiPath,
  type ProductListItem,
} from '@/lib/product/query';

type CatalogOption = { id: string; label: string; visible: boolean };
type CatalogPage = { options: CatalogOption[]; totalPages: number };
type CatalogResponse = PageResponse<ProductListItem> | LookList;
type Query = { keyword: string; page: number };
type Load = { query: Query } & ({ page: CatalogPage } | { error: string });

function readCatalogPage(data: unknown, type: ReferenceType): CatalogPage {
  const product = type === 'product';
  if (!isRecord(data)) throw new Error('Invalid catalog response');
  const contents = product ? data.contents : data.looks;
  const totalPages = product ? data.totalPages : 0;
  if (
    !Array.isArray(contents) ||
    typeof totalPages !== 'number' ||
    !Number.isSafeInteger(totalPages) ||
    totalPages < 0
  ) {
    throw new Error('Invalid catalog response');
  }
  const options = contents.map((row: unknown): CatalogOption => {
    if (!isRecord(row)) throw new Error('Invalid catalog row');
    const id = product ? row.productId : row.lookId;
    const label = product ? row.name : row.title;
    if (!isPositiveLong(id) || typeof label !== 'string' || typeof row.visible !== 'boolean') {
      throw new Error('Invalid catalog row');
    }
    return { id, label, visible: row.visible };
  });
  return { options, totalPages };
}

function loadError(cause: unknown): string {
  if (cause instanceof ApiError && cause.status === 401) {
    return '목록을 보려면 새 탭에서 어드민에 다시 로그인한 뒤 다시 시도해 주세요.';
  }
  if (cause instanceof ApiError && cause.status === 403) return FORBIDDEN_INLINE;
  return LOAD_FAILED;
}

type PickerProps = {
  type: ReferenceType;
  fetchImpl: typeof fetch;
  onClose: () => void;
  onSelect: (id: string) => void;
};

export function ReferenceCatalogPicker({ type, fetchImpl, onClose, onSelect }: PickerProps) {
  const panelId = useId();
  const [open, setOpen] = useState(false);

  function close() {
    setOpen(false);
    onClose();
  }

  return (
    <div
      className="grid gap-2"
      onKeyDown={(event) => {
        if (!open || event.key !== 'Escape' || event.defaultPrevented) return;
        event.preventDefault();
        event.stopPropagation();
        close();
      }}
    >
      <div>
        <Button
          variant="secondary"
          className="h-11! rounded-none!"
          aria-controls={open ? panelId : undefined}
          aria-expanded={open}
          onClick={() => (open ? close() : setOpen(true))}
        >
          {REFERENCE_NAMES[type]} 목록에서 찾기
        </Button>
      </div>
      {open && (
        <CatalogPanel
          id={panelId}
          type={type}
          fetchImpl={fetchImpl}
          onClose={close}
          onSelect={(id) => {
            onSelect(id);
            close();
          }}
        />
      )}
    </div>
  );
}

function CatalogPanel({ id, type, fetchImpl, onClose, onSelect }: PickerProps & { id: string }) {
  const product = type === 'product';
  const name = REFERENCE_NAMES[type];
  const searchInput = useRef<HTMLInputElement>(null);
  const [keyword, setKeyword] = useState('');
  const [query, setQuery] = useState<Query>({ keyword: '', page: 0 });
  const [load, setLoad] = useState<Load | null>(null);
  const current = load?.query === query ? load : null;
  const page = current && 'page' in current ? current.page : null;
  const titleFilter = keyword.trim().toLocaleLowerCase('ko-KR');
  const options = product
    ? page?.options
    : page?.options.filter(({ label }) => label.toLocaleLowerCase('ko-KR').includes(titleFilter));

  useLayoutEffect(() => {
    searchInput.current?.focus();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const path = product ? productsApiPath({ ...DEFAULT_QUERY, ...query }) : LOOKS_PATH;
    // 개발 모드의 effect 재실행으로 취소된 첫 조회는 보내지 않는다.
    queueMicrotask(async () => {
      if (controller.signal.aborted) return;
      try {
        const data = await apiFetch<CatalogResponse>(
          path,
          { method: 'GET', cache: 'no-store', signal: controller.signal },
          fetchImpl,
        );
        if (!controller.signal.aborted) setLoad({ query, page: readCatalogPage(data, type) });
      } catch (cause) {
        if (!controller.signal.aborted) setLoad({ query, error: loadError(cause) });
      }
    });
    return () => controller.abort();
  }, [fetchImpl, product, query, type]);

  function requestPage(page: number) {
    searchInput.current?.focus();
    setQuery({ ...query, page });
  }

  const searchField = (
    <div className="grid min-w-0 flex-1 gap-1">
      <label htmlFor={`${id}-search`} className="text-sm font-medium">
        {product ? '상품명 검색' : '룩 제목 필터'}
      </label>
      <input
        ref={searchInput}
        id={`${id}-search`}
        type="search"
        maxLength={product ? KEYWORD_MAX : undefined}
        value={keyword}
        className="h-11 w-full min-w-0 border border-border bg-bg px-2 text-sm"
        onChange={(event) => setKeyword(event.currentTarget.value)}
      />
    </div>
  );

  return (
    <section
      id={id}
      aria-label={`${name} 카탈로그`}
      className="grid gap-2 border border-border p-3"
    >
      {product ? (
        <form
          className="flex items-end gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            setQuery({ keyword: keyword.trim().slice(0, KEYWORD_MAX).trim(), page: 0 });
          }}
        >
          {searchField}
          <Button type="submit" variant="secondary" className="h-11! rounded-none!">
            검색
          </Button>
        </form>
      ) : (
        searchField
      )}
      <p role="status" className="empty:hidden text-sm text-muted-fg">
        {!current
          ? '목록을 불러오는 중입니다.'
          : options?.length === 0
            ? '검색 결과가 없습니다.'
            : ''}
      </p>
      {current && 'error' in current && (
        <div className="space-y-2">
          <p role="alert" className="text-sm text-danger">
            {current.error}
          </p>
          <Button
            variant="secondary"
            className="h-11! rounded-none!"
            onClick={() => requestPage(query.page)}
          >
            다시 시도
          </Button>
        </div>
      )}
      {options && options.length > 0 && (
        <ul className="grid max-h-64 gap-1 overflow-y-auto">
          {options.map(({ id, label, visible }) => (
            <li key={id} className="min-w-0">
              <Button
                variant="secondary"
                className="h-auto! min-h-11 w-full justify-start! rounded-none! py-2 text-left whitespace-normal"
                onClick={() => onSelect(id)}
              >
                <span className="min-w-0 wrap-anywhere">
                  <span className="block">{label}</span>
                  <span className="block text-xs text-muted-fg">
                    ID {id} · {visible ? '공개' : '숨김'}
                  </span>
                </span>
              </Button>
            </li>
          ))}
        </ul>
      )}
      {product && (query.page > 0 || (page && page.totalPages > 1)) && (
        <div className="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            className="h-11! rounded-none!"
            disabled={query.page === 0}
            onClick={() => requestPage(query.page - 1)}
          >
            이전 상품 페이지
          </Button>
          <span className="text-sm text-muted-fg">{query.page + 1} 페이지</span>
          <Button
            variant="secondary"
            className="h-11! rounded-none!"
            disabled={!page || query.page + 1 >= page.totalPages}
            onClick={() => requestPage(query.page + 1)}
          >
            다음 상품 페이지
          </Button>
        </div>
      )}
      <div>
        <Button variant="secondary" className="h-11! rounded-none!" onClick={onClose}>
          목록 닫기
        </Button>
      </div>
    </section>
  );
}
