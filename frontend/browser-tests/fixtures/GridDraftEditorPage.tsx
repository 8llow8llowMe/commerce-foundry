'use client';

import { useState } from 'react';
import { GridDraftEditor } from '@/app/grid-preview-prototype/GridPreviewPrototype';
import { DRAFT_PAGE_ID } from '@/app/grid-preview-prototype/grid-preview-draft';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';

declare global {
  interface Window {
    gridDraftExchanges?: {
      path: string;
      method: string | undefined;
      requestBody: RequestInit['body'];
      status: number;
      responseBody: unknown;
    }[];
  }
}

export default function GridDraftEditorPage({
  publicationMode = false,
}: {
  publicationMode?: boolean;
}) {
  const [fetchImpl] = useState(() => {
    const syntheticFetch = createSyntheticDraftFetch(publicationMode ? [] : undefined);
    const observeDraftExchange: typeof fetch = async (input, init) => {
      const response = await syntheticFetch(input, init);
      void response
        .clone()
        .json()
        .then((responseBody: unknown) => {
          (window.gridDraftExchanges ??= []).push({
            path: String(input),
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
