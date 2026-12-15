'use client';

import { Button } from '@cf/ui';
import { globalErrorCopy } from '@/lib/i18n/global-error-copy';
import './globals.css';

const ko = globalErrorCopy.ko;
const en = globalErrorCopy.en;
const withoutPeriod = (text: string) => text.replace(/\.$/, '');

// 루트 레이아웃([locale]/layout.tsx — 브랜드 · 메뉴 · 푸터 읽기)이 throw 하면 Next 기본 화면(영문 고정) 대신 이 화면이 문서 전체를 대신한다.
// 언어를 알 수 없다(언어 호스트면 경로에 /en 이 없고 LocaleProvider 도 없다) — 국문 · 영문을 함께 보인다.
// 레이아웃이 없으니 <html> · <body> · 전역 스타일(토큰 · 브랜드 테마)을 직접 둔다. metadata 대신 React <title> 이다.
// error.message · digest 는 보이지 않는다 — 서버 국문 문구 · 내부 정보를 고객에게 노출하지 않는다.
export default function GlobalError({ retry }: { error: unknown; retry: () => void }) {
  return (
    <html lang="ko">
      <body className="flex min-h-dvh flex-col bg-bg font-sans text-fg antialiased">
        <title>{`${withoutPeriod(ko.title)} / ${withoutPeriod(en.title)}`}</title>
        <main className="mx-auto flex max-w-xl flex-1 flex-col items-center justify-center gap-6 px-4 py-24 text-center">
          <div className="flex flex-col gap-2">
            <h1 className="font-serif text-xl">{ko.title}</h1>
            <p className="text-sm text-muted-fg">{ko.body}</p>
          </div>
          <div lang="en" className="flex flex-col gap-2">
            <p className="font-serif text-xl">{en.title}</p>
            <p className="text-sm text-muted-fg">{en.body}</p>
          </div>
          <div className="mt-2 flex items-center gap-6 text-sm">
            <Button variant="secondary" onClick={() => retry()}>
              {ko.retry} / <span lang="en">{en.retry}</span>
            </Button>
            {/* 레이아웃이 깨진 상태라 클라이언트 이동(i18n Link) 대신 전체 새로 고침으로 레이아웃을 다시 받는다 */}
            {/* eslint-disable-next-line @next/next/no-html-link-for-pages -- 의도한 전체 새로 고침 */}
            <a href="/" className="underline underline-offset-4 hover:text-primary">
              {ko.home} / <span lang="en">{en.home}</span>
            </a>
          </div>
        </main>
      </body>
    </html>
  );
}
