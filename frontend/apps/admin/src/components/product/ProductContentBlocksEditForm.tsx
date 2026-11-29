'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import {
  BLOCKS_MAX,
  CONTENT_BLOCKS_VALIDATION,
  contentBlocksFormOf,
  contentBlocksRequest,
  contentBlocksSavedHref,
  emptyContentBlock,
  galleryImages,
  sameContentBlocks,
  type ContentBlockForm,
  type ContentBlocksSaved,
} from '@/lib/product/content-blocks';
import type { AdminProductDetail } from '@/lib/product/detail';
import { moveSlot, productContentBlocksPath, underAny } from '@/lib/product/section';
import { useSectionSave } from '@/lib/product/use-section-save';
import { ContentBlockFields } from './ContentBlockFields';
import { SectionEditHeader, SectionForm } from './SectionEditFrame';

/**
 * 어드민 상품 상세 콘텐츠 수정(#826 · BE #810) — 제작 공정 · 소재 · 체형별 착용 정보 블록 전체 교체(최대 `BLOCKS_MAX` 개).
 * 위에서부터 고객 상세에 보이고, 순서는 위 · 아래 버튼으로 바꾼다. 이미지는 이 상품의 추가 이미지에서 고른다(새로 올리지 않는다).
 * 저장하면 상세로 옮긴다. 본문을 정제했으면 상세가 한 번 알린다(`?sanitized=blocks`). 충돌 · 오류 처리는 다른 섹션 폼과 같다.
 */
export function ProductContentBlocksEditForm({
  product: initial,
}: {
  product: AdminProductDetail;
}) {
  const router = useRouter();
  const [product, setProduct] = useState(initial);
  const [form, setForm] = useState<ContentBlockForm[]>(() => contentBlocksFormOf(initial));
  const section = useSectionSave<ContentBlocksSaved>({
    product,
    keepBusyAfterSave: true,
    onSaved: (saved) => router.replace(contentBlocksSavedHref(saved)),
    onReloaded: (latest) => {
      setProduct(latest);
      setForm(contentBlocksFormOf(latest));
    },
    isField: underAny('blocks'),
    validation: CONTENT_BLOCKS_VALIDATION,
  });

  if (section.forbidden) return <AccessNotice denied="forbidden" />;

  const gallery = galleryImages(product);
  const patchBlock = (id: string, patch: Partial<ContentBlockForm>) =>
    setForm((blocks) => blocks.map((block) => (block.id === id ? { ...block, ...patch } : block)));

  return (
    <div className="flex max-w-4xl flex-col gap-8">
      <SectionEditHeader
        productId={product.productId}
        productName={product.name}
        title="상세 콘텐츠 수정"
      >
        제작 공정 · 소재 · 체형별 착용 정보를 상품 상세에 보여 줍니다. 위에서부터 차례로 보입니다.
        본문은 HTML 로 적을 수 있고, 저장할 때 허용되지 않은 태그 · 속성 · 주소는 빠집니다.
      </SectionEditHeader>
      <SectionForm
        section={section}
        unchanged={sameContentBlocks(form, contentBlocksFormOf(product))}
        cancelHref={`/products/${product.productId}`}
        onSave={() =>
          void section.save(
            (version) => contentBlocksRequest(form, version),
            (request) =>
              apiFetch<ContentBlocksSaved>(productContentBlocksPath(product.productId), {
                method: 'PUT',
                json: request,
              }),
          )
        }
      >
        <fieldset className="flex flex-col gap-4">
          <legend className="mb-2 text-sm font-medium">
            상세 콘텐츠 {form.length}개 ({BLOCKS_MAX}개까지)
          </legend>
          {form.length === 0 && (
            <p className="text-sm text-muted-fg">
              등록된 상세 콘텐츠가 없습니다. 저장하면 상품 상세는 지금처럼 기본 구성으로 보입니다.
            </p>
          )}
          {form.map((block, index) => (
            <ContentBlockFields
              key={block.id}
              productId={product.productId}
              block={block}
              index={index}
              count={form.length}
              gallery={gallery}
              errorsOf={section.errorsOf}
              onPatch={(patch) => patchBlock(block.id, patch)}
              // 칸 오류는 블록 순번(blocks.{index}.…)에 붙어 있어 순서를 바꾸거나 지우면 다른 블록을 가리킨다 — 비운다
              onMove={(offset) => {
                section.clearErrors();
                setForm((blocks) => moveSlot(blocks, index, offset));
              }}
              onRemove={() => {
                section.clearErrors();
                setForm((blocks) => blocks.filter((other) => other.id !== block.id));
              }}
            />
          ))}
          <Button
            variant="secondary"
            disabled={form.length >= BLOCKS_MAX}
            onClick={() => setForm((blocks) => [...blocks, emptyContentBlock(crypto.randomUUID())])}
            className="w-fit"
          >
            상세 콘텐츠 더하기
          </Button>
          <FieldError messages={section.errorsOf('blocks')} />
        </fieldset>
      </SectionForm>
    </div>
  );
}
