'use client';

import { useDictionary } from '@/components/i18n/LocaleProvider';
import { Link } from '@/components/i18n/Link';

// 서버 컴포넌트가 예상치 못하게 throw 하면 Next 기본 화면(영문 고정) 대신 언어 레이아웃 안에서 사전 문구로 그린다.
// [locale]/layout.tsx 는 이 경계 바깥이라 LocaleProvider · 헤더 · 푸터가 그대로 남는다.
// error.message · digest 는 보이지 않는다 — 서버 국문 문구 · 내부 정보를 영문 화면 · 고객에게 노출하지 않는다.
export default function RouteError({ retry }: { error: unknown; retry: () => void }) {
  const t = useDictionary().routeError;
  return (
    <main className="mx-auto flex max-w-xl flex-col items-center gap-4 px-4 py-24 text-center">
      <h1 className="font-serif text-xl">{t.title}</h1>
      <p className="text-sm text-muted-fg">{t.body}</p>
      <div className="mt-4 flex items-center gap-6 text-sm">
        <button
          type="button"
          onClick={() => retry()}
          className="underline underline-offset-4 hover:text-primary"
        >
          {t.retry}
        </button>
        <Link href="/" className="underline underline-offset-4 hover:text-primary">
          {t.home}
        </Link>
      </div>
    </main>
  );
}
