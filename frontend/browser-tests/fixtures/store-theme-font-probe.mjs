import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdir, writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const FONT_PROBE_PATH = '/theme-font-probe.test';
export const UNAPPROVED_FONT_URL = 'https://fonts.example.test/unapproved-theme-font.woff2';

const PRETENDARD_ASSET =
  /^\/_next\/static\/media\/PretendardVariable\.subset\.\d+\.[\w-]+\.woff2?$/;
const BUNDLED_FONTS = {
  sans: {
    family: 'Pretendard Variable',
    ko: PRETENDARD_ASSET,
    en: PRETENDARD_ASSET,
  },
  display: {
    family: 'Cormorant Garamond',
    en: /^\/_next\/static\/media\/cormorant-garamond-latin-400-normal\.[\w-]+\.woff2?$/,
  },
  serif: {
    family: 'Noto Serif KR',
    ko: /^\/_next\/static\/media\/noto-serif-kr-\d+-400-normal\.[\w-]+\.woff2?$/,
    en: /^\/_next\/static\/media\/noto-serif-kr-latin-400-normal\.[\w-]+\.woff2?$/,
  },
};

const platformCoverage = new Map();

export function platformFontsFor(text) {
  if (!platformCoverage.has(text)) {
    // CDP counts .notdef glyphs too. Fontconfig proves the selected Linux face covers the sample.
    const charset = Array.from(text, (character) => character.codePointAt(0).toString(16)).join(
      ' ',
    );
    const families = execFileSync('fc-list', [':charset=' + charset, '-f', '%{family}\n'], {
      encoding: 'utf8',
    })
      .split(/[,\n]/)
      .map((family) => family.trim())
      .filter(Boolean);
    assert.ok(families.length, 'No installed system font covers the probe: ' + text);
    platformCoverage.set(text, new Set(families));
  }
  return platformCoverage.get(text);
}

export function parseInlineTheme(style) {
  const declarations = [];
  for (const text of style?.split(';') ?? []) {
    if (!text.trim()) continue;
    const separator = text.indexOf(':');
    assert.ok(separator > 0, 'Invalid SSR theme declaration: ' + text);
    declarations.push([text.slice(0, separator).trim(), text.slice(separator + 1).trim()]);
  }
  return Object.fromEntries(declarations);
}

export async function installFontProbe(frontend) {
  // The extension bypasses the locale proxy. An isolated root keeps the storefront shell's
  // own font traffic out of the measurement while sharing the real stylesheet and loader.
  const route = join(frontend, 'apps/storefront/src/app', FONT_PROBE_PATH.slice(1), '[locale]');
  await mkdir(route, { recursive: true });
  await Promise.all([
    writeFile(
      join(route, 'layout.tsx'),
      `import '@/app/globals.css';
import type { ReactNode } from 'react';
import { loadStoreThemeStyle } from '@/lib/store-theme';

export default async function FontProbeLayout({
  children,
  params,
}: {
  children: ReactNode;
  params: Promise<{ locale: string }>;
}) {
  const { locale } = await params;
  const style = await loadStoreThemeStyle(true);
  return <html lang={locale} style={style}><body>{children}</body></html>;
}
`,
    ),
    writeFile(
      join(route, 'page.tsx'),
      `export default async function FontProbe({ params }: { params: Promise<{ locale: string }> }) {
  const { locale } = await params;
  const text = locale === 'ko' ? '한국어글꼴' : 'Market';
  return (
    <main>
      <p id="font-sans" className="font-sans">{text}</p>
      <p id="font-display" className="font-display">{text}</p>
      <p id="font-serif" className="font-serif">{text}</p>
    </main>
  );
}
`,
    ),
  ]);
}

export function observeFontTraffic(page, include = () => true) {
  const requests = [];
  const responses = [];
  const failures = [];
  const isFont = (request) =>
    (request.resourceType() === 'font' || /\.woff2?$/.test(new URL(request.url()).pathname)) &&
    include(request);
  page.on('request', (request) => {
    if (isFont(request)) requests.push(request.url());
  });
  page.on('response', (response) => {
    if (isFont(response.request())) {
      responses.push({ url: response.url(), status: response.status() });
    }
  });
  page.on('requestfailed', (request) => {
    if (isFont(request)) failures.push(request.url());
  });
  return { requests, responses, failures };
}

export async function withFontInspection(page, context, inspect) {
  const cdp = await context.newCDPSession(page);
  try {
    await cdp.send('DOM.enable');
    await cdp.send('CSS.enable');
    const { root } = await cdp.send('DOM.getDocument');
    return await inspect(async (selector) => {
      const { nodeId } = await cdp.send('DOM.querySelector', { nodeId: root.nodeId, selector });
      assert.ok(nodeId, 'No DOM node for ' + selector);
      const { fonts } = await cdp.send('CSS.getPlatformFontsForNode', { nodeId });
      return fonts.filter(({ glyphCount }) => glyphCount > 0);
    });
  } finally {
    await cdp.detach();
  }
}

async function readRenderedProbeFonts(page, context, locale, tokens, failLocalFonts) {
  await page.evaluate(async () => {
    await document.fonts.ready;
  });
  return withFontInspection(page, context, async (fontsFor) => {
    const actual = {};
    for (const [role, bundled] of Object.entries(BUNDLED_FONTS)) {
      const selector = '#font-' + role;
      const probe = page.locator(selector);
      const text = await probe.textContent();
      assert.match(text, locale === 'ko' ? /^[가-힣]+$/ : /^[A-Za-z]+$/);

      const preset = tokens['--cf-font-' + role];
      const stack = await probe.evaluate((element) => getComputedStyle(element).fontFamily);
      if (preset) assert.equal(stack, preset);
      else assert.equal(stack.split(',')[0].replaceAll('"', ''), bundled.family);

      const rendered = await fontsFor(selector);
      assert.equal(
        rendered.reduce((count, font) => count + font.glyphCount, 0),
        text.length,
        selector + ' has a rendered glyph for every probe character',
      );
      const usesBundledFont = !failLocalFonts && !preset && Boolean(bundled[locale]);
      for (const font of rendered) {
        assert.equal(font.isCustomFont, usesBundledFont, selector + ' ' + JSON.stringify(font));
        if (usesBundledFont) {
          // Chromium can include the face's subfamily in its reported family name.
          assert.ok(
            font.familyName === bundled.family || font.familyName.startsWith(bundled.family + ' '),
            'Unexpected custom font ' + font.familyName,
          );
        } else {
          assert.ok(
            platformFontsFor(text).has(font.familyName),
            'The selected system font must cover the probe: ' + font.familyName,
          );
        }
      }
      actual[role] = { stack, rendered };
    }
    return actual;
  });
}

export async function readStorefrontFontProbe(
  page,
  context,
  origin,
  locale,
  tokens,
  { failLocalFonts = false } = {},
) {
  assert.deepEqual(await context.cookies(), []);
  const traffic = observeFontTraffic(page);
  const defaults = Object.entries(BUNDLED_FONTS)
    .filter(([role]) => !tokens['--cf-font-' + role])
    .map(([, bundled]) => bundled);
  // Chromium may fetch a Latin face for line metrics on a Korean-only node. A failed face
  // can also trigger another registered subset. CDP verifies the actual rendered glyphs.
  const allowed = defaults.flatMap((bundled) =>
    [bundled[locale], bundled.en, failLocalFonts && bundled.ko].filter(Boolean),
  );
  const expected = defaults.map((bundled) => bundled[locale]).filter(Boolean);
  if (failLocalFonts) {
    await page.route(origin + '/_next/static/media/**', (route) =>
      allowed.some((asset) => asset.test(new URL(route.request().url()).pathname))
        ? route.abort('failed')
        : route.fallback(),
    );
  }
  const url = origin + FONT_PROBE_PATH + '/' + locale;
  const response = await page.goto(url);
  assert.equal(response.status(), 200);
  assert.equal(response.url(), url);
  const html = await response.text();
  const openingHtml = /<html\b[^>]*>/i.exec(html)?.[0];
  assert.ok(openingHtml, 'The response contains an opening <html> tag');
  assert.ok(!html.includes(UNAPPROVED_FONT_URL), 'The rejected URL is absent from the HTML');
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  const inline = /\sstyle="([^"]*)"/i.exec(openingHtml)?.[1];
  assert.equal(inline === undefined, Object.keys(tokens).length === 0);
  assert.deepEqual(parseInlineTheme(inline), tokens);

  const probes = await readRenderedProbeFonts(page, context, locale, tokens, failLocalFonts);
  assert.ok(
    !traffic.requests.includes(UNAPPROVED_FONT_URL),
    'The browser never requested the rejected URL',
  );
  const paths = traffic.requests.map((request) => {
    const fontUrl = new URL(request);
    assert.equal(fontUrl.origin, origin);
    assert.ok(
      allowed.some((asset) => asset.test(fontUrl.pathname)),
      'Unexpected font ' + request,
    );
    return fontUrl.pathname;
  });
  for (const asset of expected) {
    assert.ok(
      paths.some((path) => asset.test(path)),
      'Missing font ' + asset,
    );
  }
  if (failLocalFonts) {
    assert.deepEqual(traffic.responses, [], 'Blocked bundled fonts must receive no response');
    assert.deepEqual([...traffic.failures].sort(), [...traffic.requests].sort());
  } else {
    assert.deepEqual(traffic.failures, []);
    for (const response of traffic.responses) assert.equal(response.status, 200, response.url);
    assert.deepEqual(traffic.responses.map(({ url }) => url).sort(), [...traffic.requests].sort());
  }
  return { probes, fontPaths: paths };
}
