'use client';

import { errorEnvelope } from '@cf/api-client';
import { useState } from 'react';
import { GridDraftEditor } from '@/app/grid-preview-prototype/GridPreviewPrototype';
import { DRAFT_PAGE_ID, DRAFT_PATH } from '@/app/grid-preview-prototype/grid-preview-draft';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';
import { LOOKS_PATH } from '@/lib/look/types';
import { ADMIN_PRODUCTS_PATH } from '@/lib/product/query';

declare global {
  interface Window {
    gridCatalogRequests?: string[];
    gridRejectNextDraftWrite?: boolean;
    gridDraftExchanges?: {
      path: string;
      method: string | undefined;
      requestBody: RequestInit['body'];
      status: number;
      responseBody: unknown;
    }[];
  }
}

function catalogResult(path: string) {
  if (path === LOOKS_PATH) {
    return {
      looks: [
        { lookId: '45', title: '여름 룩', visible: true },
        {
          lookId: '9223372036854775807',
          title: '합성 룩',
          visible: true,
          image: { url: 'https://example.invalid/look.png' },
        },
      ],
    };
  }
  if (!path.startsWith(`${ADMIN_PRODUCTS_PATH}?`)) return null;
  const keyword = new URLSearchParams(path.split('?')[1]).get('keyword');
  const contents =
    keyword === '합성 상품'
      ? [
          {
            productId: '9007199254740993',
            name: '합성 상품',
            visible: false,
            thumbnailUrl: 'https://example.invalid/product.png',
          },
        ]
      : [];
  return {
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length,
  };
}

export default function GridDraftEditorPage({
  publicationMode = false,
}: {
  publicationMode?: boolean;
}) {
  const [fetchImpl] = useState(() => {
    const syntheticFetch = createSyntheticDraftFetch(publicationMode ? [] : undefined);
    const observeDraftExchange: typeof fetch = async (input, init) => {
      const path = String(input);
      const result = init?.method === 'GET' ? catalogResult(path) : null;
      if (result) {
        (window.gridCatalogRequests ??= []).push(path);
        return Response.json({
          dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
          dataBody: result,
        });
      }
      const rejected =
        path === DRAFT_PATH && init?.method === 'PUT' && window.gridRejectNextDraftWrite;
      if (rejected) window.gridRejectNextDraftWrite = false;
      const response = rejected
        ? Response.json(errorEnvelope('SECURITY_005', '합성 권한 오류'), { status: 403 })
        : await syntheticFetch(input, init);
      void response
        .clone()
        .json()
        .then((responseBody: unknown) => {
          (window.gridDraftExchanges ??= []).push({
            path,
            method: init?.method,
            requestBody: init?.body,
            status: response.status,
            responseBody,
          });
        });
      return response;
    };
    return observeDraftExchange;
  });

  return (
    <GridDraftEditor
      fetchImpl={fetchImpl}
      publicationPageId={publicationMode ? DRAFT_PAGE_ID : undefined}
    />
  );
}
