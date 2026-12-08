import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { PREVIEW_WIDTHS, previewScale, type PreviewDevice } from '@/lib/display/preview';
import { readThemeTokens, type ThemeTokens } from '@/lib/store-theme/preview';

const VIEW_HEIGHT = 760;

function sampleDocument(candidate: unknown): string | undefined {
  const tokens = readThemeTokens(candidate);
  if (!tokens) return;
  // 이 문서에 들어가는 동적 값은 검증된 CSS 선언뿐이다.
  const declarations = Object.entries(tokens)
    .map(([name, value]) => `${name}:${value};`)
    .join('');
  return `<!doctype html>
<html lang="ko">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
  <title>테마 샘플</title>
  <style>
    :root { ${declarations} }
    *, *::before, *::after { box-sizing: border-box; }
    body {
      margin: 0;
      background: var(--cf-color-bg);
      color: var(--cf-color-fg);
      font: 16px/1.55 var(--cf-font-sans, system-ui, sans-serif);
    }
    h1, h2, h3, p, figure { margin: 0; }
    .bar {
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 16px;
      padding: 16px clamp(16px, 5vw, 64px);
      border-bottom: 1px solid var(--cf-color-border);
    }
    .brand { color: var(--cf-color-primary); font-weight: 700; }
    .quiet { color: var(--cf-color-muted-fg); }
    .hero {
      display: grid;
      justify-items: center;
      gap: 16px;
      padding: 54px 20px;
      background: var(--cf-color-accent);
      color: var(--cf-color-accent-fg);
      text-align: center;
    }
    h1 {
      font: 400 clamp(40px, 7vw, 80px)/1.05 var(--cf-font-display, Georgia, serif);
      overflow-wrap: anywhere;
    }
    .quote { font: 400 20px/1.5 var(--cf-font-serif, serif); }
    .action {
      display: inline-block;
      background: var(--cf-color-primary);
      color: var(--cf-color-primary-fg);
      padding: 11px 24px;
      font-size: 14px;
    }
    .collection { max-width: 1112px; margin: auto; padding: 30px clamp(16px, 4vw, 40px); }
    .collection h2 { margin-bottom: 14px; font-size: 20px; }
    .products { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
    .product { border: 1px solid var(--cf-color-border); }
    .product-art {
      display: grid;
      place-items: center;
      aspect-ratio: 3 / 2;
      max-height: 180px;
      background: var(--cf-color-muted);
    }
    .product-art::before {
      content: '';
      height: 60%;
      aspect-ratio: 1;
      border: 1px solid var(--cf-color-border);
      border-radius: 50%;
      background: var(--cf-color-accent);
    }
    .product:last-child .product-art::before { border-radius: 0; transform: rotate(18deg); }
    .product-info { padding: 12px; font-size: 14px; }
    .product-info h3 { font-size: 15px; }
    .stock {
      margin-top: 8px;
      background: var(--cf-color-muted);
      color: var(--cf-color-danger);
      padding: 3px 8px;
    }
    @media (max-width: 599px) {
      .bar { font-size: 14px; }
      .hero { padding-block: 42px; }
      .products { gap: 10px; }
    }
  </style>
</head>
<body>
  <header class="bar"><p class="brand">샘플 스토어</p><p class="quiet">신상품 · 컬렉션</p></header>
  <main>
    <section class="hero">
      <h1>Everyday Edit</h1>
      <p class="quote">매일 손이 가는 아름다움</p>
      <span class="action">컬렉션 보기</span>
    </section>
    <section class="collection">
      <h2>이번 시즌의 상품</h2>
      <div class="products">
        <article class="product">
          <div class="product-art" aria-hidden="true"></div>
          <div class="product-info"><h3>데일리 오브제</h3><p class="quiet">샘플 상품</p></div>
        </article>
        <article class="product">
          <div class="product-art" aria-hidden="true"></div>
          <div class="product-info"><h3>시즌 오브제</h3><p class="stock">재입고 준비 중</p></div>
        </article>
      </div>
    </section>
  </main>
</body>
</html>`;
}

export function StoreThemeSample({
  tokens,
  device,
  label,
}: {
  tokens: ThemeTokens;
  device: PreviewDevice;
  label: string;
}) {
  const container = useRef<HTMLDivElement>(null);
  const [boxWidth, setBoxWidth] = useState(0);
  const [originalSize, setOriginalSize] = useState(false);
  const viewportId = useId();

  useEffect(() => {
    const box = container.current;
    if (!box) return;
    const observer = new ResizeObserver(([entry]) => setBoxWidth(entry?.contentRect.width ?? 0));
    observer.observe(box);
    return () => observer.disconnect();
  }, []);

  const document = sampleDocument(tokens);
  if (!document) return null;
  const width = PREVIEW_WIDTHS[device];
  const fitScale = previewScale(width, boxWidth);
  const scale = originalSize ? 1 : fitScale;
  const canScroll = originalSize && fitScale < 1;

  return (
    <div className="grid min-w-0 gap-2">
      <div className="flex items-center justify-between gap-2">
        <span className="text-sm text-muted-fg">표시 배율 {Math.round(scale * 100)}%</span>
        <Button
          variant="secondary"
          aria-pressed={originalSize}
          aria-controls={viewportId}
          onClick={() => setOriginalSize((current) => !current)}
        >
          원본 크기
        </Button>
      </div>
      <div className="overflow-hidden rounded-md border border-border bg-muted">
        <div
          id={viewportId}
          ref={container}
          role={canScroll ? 'region' : undefined}
          aria-label={canScroll ? '원본 크기 미리보기 스크롤 영역' : undefined}
          tabIndex={canScroll ? 0 : undefined}
          className={
            canScroll
              ? 'overflow-x-auto focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-primary'
              : 'overflow-hidden'
          }
        >
          <div
            className={canScroll ? 'overflow-hidden' : 'mx-auto overflow-hidden'}
            style={{ width: width * scale, height: VIEW_HEIGHT * scale }}
          >
            <iframe
              title={`테마 샘플 · ${label}`}
              srcDoc={document}
              sandbox=""
              width={width}
              height={VIEW_HEIGHT}
              className="block max-w-none origin-top-left border-0"
              style={{ transform: scale < 1 ? `scale(${scale})` : undefined }}
            />
          </div>
        </div>
      </div>
    </div>
  );
}
