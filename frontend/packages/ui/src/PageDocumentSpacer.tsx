const heightBySize = {
  sm: 'h-4',
  md: 'h-8',
  lg: 'h-12',
};

export type PageDocumentSpacerSize = keyof typeof heightBySize;

export function isPageDocumentSpacerSize(value: unknown): value is PageDocumentSpacerSize {
  return typeof value === 'string' && Object.hasOwn(heightBySize, value);
}

export function PageDocumentSpacer({ size }: { size: PageDocumentSpacerSize }) {
  return <div aria-hidden="true" className={heightBySize[size]} />;
}
