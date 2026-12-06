import type { ReactNode } from 'react';
import '../globals.css';

export default function GridDraftRendererLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="ko">
      <body>{children}</body>
    </html>
  );
}
