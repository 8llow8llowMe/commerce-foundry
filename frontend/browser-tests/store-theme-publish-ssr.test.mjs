// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules node --test browser-tests/store-theme-publish-ssr.test.mjs
//   For the font-only probe, pass --test-name-pattern='storefront theme font preset boundary'.
// Use external Playwright 1.48+ with its Chromium, or set CHROMIUM_EXECUTABLE to a system Chromium.
// The runner archives committed app source from HEAD and installs from the local pnpm store.
// Select the font-only case with --test-name-pattern='storefront theme font preset boundary'.
// The font-only case also uses Linux Fontconfig (fc-list) and installed Korean/Latin system fonts.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';
import {
  UNAPPROVED_FONT_URL,
  installFontProbe,
  observeFontTraffic,
  parseInlineTheme,
  readStorefrontFontProbe,
} from './fixtures/store-theme-font-probe.mjs';
import {
  ADMIN_THEME_PATH,
  ADMIN_TOKEN,
  DRAFT_VERSION,
  EARLIER_THEME,
  HISTORY_PATH,
  LOOPBACK,
  LOW_CONTRAST_DRAFT,
  PUBLICATION_PATH,
  STORE_DRAFT,
  startThemeGateway,
} from './fixtures/store-theme-gateway.mjs';

const loadExternal = createRequire(import.meta.url);
const { chromium } = loadExternal('playwright');

// Next normalizes loopback addresses to localhost when constructing proxy rewrite URLs.
const APP_HOST = 'localhost';
const ADMIN_PATH = '/store/theme/preview';
const STOREFRONT_PATH = '/search';
const TOKEN_NAMES = Object.keys(STORE_DRAFT);

function loopbackOrigin(value) {
  const url = new URL(value);
  assert.ok(url.hostname === LOOPBACK || url.hostname === APP_HOST);
  assert.equal(url.protocol, 'http:');
  assert.equal(value, url.origin);
  assert.ok(url.port);
  return url.origin;
}

function installWorkspace(scratch) {
  const archive = execFileSync('git', ['archive', 'HEAD', 'frontend'], {
    cwd: join(import.meta.dirname, '../..'),
    maxBuffer: 32 * 1024 * 1024,
    timeout: 15_000,
  });
  execFileSync('tar', ['-xf', '-', '-C', scratch], { input: archive, timeout: 15_000 });
  const frontend = join(scratch, 'frontend');
  execFileSync('corepack', ['pnpm', 'install', '--offline', '--frozen-lockfile'], {
    cwd: frontend,
    env: { ...process.env, CI: '1', COREPACK_ENABLE_NETWORK: '0' },
    stdio: 'inherit',
    timeout: 90_000,
  });
  return frontend;
}

async function enableTestGates(frontend, apps = ['admin', 'storefront']) {
  const gates = {
    admin: [
      'apps/admin/src/app/(console)/store/theme/preview/page.tsx',
      'const THEME_DRAFT_SAVE_ENABLED = false;',
      'const THEME_DRAFT_SAVE_ENABLED = true;',
    ],
    storefront: [
      'apps/storefront/src/app/[locale]/layout.tsx',
      'loadStoreThemeStyle(false)',
      'loadStoreThemeStyle(true)',
    ],
  };
  for (const app of apps) {
    const [file, off, on] = gates[app];
    const path = join(frontend, file);
    const source = await readFile(path, 'utf8');
    assert.equal(source.split(off).length, 2, 'Expected the single default-off gate in ' + file);
    await writeFile(path, source.replace(off, on));
  }
}

function startNext(frontend, app, gatewayOrigin) {
  const cwd = join(frontend, 'apps', app);
  const child = spawn(
    process.execPath,
    [join(cwd, 'node_modules/next/dist/bin/next'), 'dev', '--hostname', APP_HOST, '--port', '0'],
    {
      cwd,
      detached: true,
      stdio: ['ignore', 'pipe', 'pipe'],
      env: {
        PATH: process.env.PATH,
        NODE_OPTIONS: '--dns-result-order=ipv4first',
        NEXT_PUBLIC_SITE_URL: 'http://' + APP_HOST,
        XDG_CACHE_HOME: join(frontend, '.browser-test-cache'),
        GATEWAY_URL: loopbackOrigin(gatewayOrigin),
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
    },
  );
  let output = '';
  const ready = new Promise((resolve, reject) => {
    const append = (chunk) => {
      output = (output + chunk).slice(-12_000);
      const local = /Local:\s+(http:\/\/localhost:\d+)(?=\s)/.exec(output);
      if (local) resolve(local[1]);
    };
    child.stdout.on('data', append);
    child.stderr.on('data', append);
    child.once('error', reject);
    child.once('exit', (code, signal) => reject(new Error(app + ' exited: ' + (signal ?? code))));
  });
  const closed = new Promise((resolve) => child.once('close', resolve));

  function signalGroup(signal) {
    if (!child.pid) return;
    try {
      process.kill(-child.pid, signal);
    } catch (error) {
      if (error.code !== 'ESRCH') throw error;
    }
  }
  return {
    async origin() {
      const timer = new AbortController();
      try {
        const origin = await Promise.race([
          ready,
          delay(35_000, undefined, { signal: timer.signal }),
        ]);
        assert.ok(origin, app + ' did not start in 35 seconds');
        return loopbackOrigin(origin);
      } finally {
        timer.abort();
      }
    },
    async close() {
      signalGroup('SIGTERM');
      const timer = new AbortController();
      try {
        await Promise.race([closed, delay(5_000, undefined, { signal: timer.signal })]);
      } finally {
        timer.abort();
        signalGroup('SIGKILL');
        await closed;
      }
    },
    logs: () => output,
  };
}

async function withApps(t, frontend, gateway, exercise, appNames = ['admin', 'storefront']) {
  const apps = appNames.map((app) => startNext(frontend, app, gateway.origin));
  try {
    const origins = await Promise.all(apps.map((app) => app.origin()));
    await exercise(...origins);
  } catch (error) {
    t.diagnostic(stripVTControlCharacters(apps.map((app) => app.logs()).join('\n')));
    throw error;
  } finally {
    await Promise.all(apps.map((app) => app.close()));
  }
}

async function withPage(browser, gatewayOrigin, origin, options, exercise) {
  const appHost = new URL(loopbackOrigin(origin)).host;
  const context = await browser.newContext({
    serviceWorkers: 'block',
    // Remove Chromium's implicit loopback bypass and allow this app's exact port.
    proxy: { server: gatewayOrigin, bypass: '<-loopback>,' + appHost },
    ...options,
  });
  try {
    await context.route('**/*', (route) => {
      const url = new URL(route.request().url());
      // The image optimizer can make its own outbound request.
      if (url.origin !== origin || url.pathname === '/_next/image') return route.abort();
      return route.continue();
    });
    await context.routeWebSocket('**/*', (route) => {
      const url = new URL(route.url());
      if (url.protocol === 'ws:' && url.host === appHost) route.connectToServer();
      else return route.close();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(12_000);
    page.setDefaultNavigationTimeout(45_000);
    return await exercise(page, context);
  } finally {
    await context.close();
  }
}

async function openThemeBrowser(t, gateway) {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_EXECUTABLE,
    // Route browser-level traffic through the fixture, which never forwards requests.
    proxy: { server: gateway.origin, bypass: '<-loopback>' },
    timeout: 25_000,
  });
  t.after(() => browser.close());
  return (origin, options, exercise) =>
    withPage(browser, gateway.origin, origin, options, exercise);
}

function readTheme(html, tokens = TOKEN_NAMES) {
  return html.evaluate((root, keys) => {
    const computed = getComputedStyle(root);
    const body = getComputedStyle(root.ownerDocument.body);
    return {
      inline: root.getAttribute('style'),
      tokens: Object.fromEntries(keys.map((key) => [key, computed.getPropertyValue(key).trim()])),
      background: body.backgroundColor,
      foreground: body.color,
      font: body.fontFamily,
    };
  }, tokens);
}

function exactText(page, text) {
  return page.getByText(text, { exact: true });
}

function button(page, name) {
  return page.getByRole('button', { name, exact: true });
}

async function assertVersions(page, version, revision) {
  for (const [label, value] of [
    ['초안 버전', version],
    ['게시 번호', revision],
  ]) {
    await exactText(page, label).waitFor();
    const term = page.locator('dt').and(exactText(page, label));
    assert.equal(await term.locator('xpath=following-sibling::dd[1]').textContent(), String(value));
  }
}

async function assertDraftFrame(page, tokens) {
  const frame = page.frameLocator('iframe[title^="테마 샘플"]');
  await exactText(frame, '샘플 스토어').waitFor();
  const theme = await readTheme(frame.locator('html'), Object.keys(tokens));
  assert.deepEqual(theme.tokens, tokens);
}

async function openAdminPreview(page, context, origin) {
  await context.addCookies([
    { name: 'cf_admin_at', value: ADMIN_TOKEN, url: origin, httpOnly: true },
  ]);
  const response = await page.goto(origin + ADMIN_PATH);
  assert.equal(response.status(), 200);
  assert.equal(page.url(), origin + ADMIN_PATH);
  return response;
}

async function withAdmin(openPage, origin, exercise) {
  return openPage(origin, {}, async (page, context) => {
    await openAdminPreview(page, context, origin);
    await assertVersions(page, DRAFT_VERSION, '미게시');
    await assertDraftFrame(page, STORE_DRAFT);
    return exercise(page);
  });
}

async function confirmThemeWrite(page, url, label, expectedVersion) {
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) => response.url() === url && response.request().method() === 'POST',
    ),
    button(page, label).click(),
  ]);
  assert.equal(response.status(), 200);
  assert.deepEqual(response.request().postDataJSON(), { expectedVersion });
}

function rgbFromHex(hex) {
  const channels = hex
    .slice(1)
    .match(/.{2}/g)
    .map((channel) => Number.parseInt(channel, 16));
  return 'rgb(' + channels.join(', ') + ')';
}

async function readStorefront(openPage, origin, tokens) {
  return openPage(origin, { javaScriptEnabled: false }, async (page, context) => {
    assert.deepEqual(await context.cookies(), []);
    const response = await page.goto(origin + STOREFRONT_PATH);
    assert.equal(response.status(), 200);
    assert.equal(response.request().resourceType(), 'document');
    assert.equal(response.url(), origin + STOREFRONT_PATH);
    await page.getByRole('search').waitFor();

    // Inspect the response bytes before looking at the browser's computed styles.
    const openingHtml = /<html\b[^>]*>/i.exec(await response.text())?.[0];
    assert.ok(openingHtml, 'The storefront document has an opening <html> tag');
    const inline = /\sstyle="([^"]*)"/i.exec(openingHtml);
    if (tokens) {
      assert.ok(inline, 'Published tokens must be on the original <html style> attribute');
      assert.deepEqual(parseInlineTheme(inline[1]), tokens);
    } else {
      assert.equal(inline, null, 'The storefront falls back to its bundled CSS');
    }
    const theme = await readTheme(page.locator('html'), tokens && Object.keys(tokens));
    if (tokens) {
      assert.deepEqual(theme.tokens, tokens);
      assert.equal(theme.background, rgbFromHex(tokens['--cf-color-bg']));
      assert.equal(theme.foreground, rgbFromHex(tokens['--cf-color-fg']));
      assert.equal(theme.font, tokens['--cf-font-sans']);
    }
    return theme;
  });
}

test(
  'publishes a stored theme through Admin BFF and applies it in anonymous storefront SSR',
  {
    timeout: 240_000,
  },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-ssr-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    const gateway = await startThemeGateway();
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    let baseline;
    let neutral;
    await withApps(t, frontend, gateway, async (admin, storefront) => {
      await withAdmin(openPage, admin, async (page) => {
        assert.equal(await button(page, '테마 게시').count(), 0);
        assert.equal(await button(page, '초안 저장').count(), 0);
        neutral = await readTheme(page.locator('html'));
        assert.equal(neutral.inline, null);
        assert.match(neutral.tokens['--cf-color-bg'], /^#(?:fff|ffffff)$/);
        assert.equal(neutral.tokens['--cf-color-fg'], '#111827');
        assert.match(neutral.tokens['--cf-font-sans'], /^ui-sans-serif,\s*system-ui,/);
        assert.equal(neutral.background, 'rgb(255, 255, 255)');
        assert.equal(neutral.foreground, 'rgb(17, 24, 39)');
        assert.match(neutral.font, /^ui-sans-serif,\s*system-ui,/);
      });
      baseline = await readStorefront(openPage, storefront);
      assert.equal(baseline.tokens['--cf-color-bg'], '#f7f3ef');
      assert.match(baseline.font, /Pretendard Variable/);
      assert.ok(gateway.adminReads.length > 0, 'The stored draft was read through the Admin BFF');
      assert.ok(gateway.adminReads.every(({ authorized }) => authorized));
      assert.deepEqual(gateway.publicReads, []);
      assert.deepEqual(gateway.publications, []);
      t.diagnostic('Default gates: 0 public theme GETs and 0 publication POSTs.');
    });

    // Restart both actual Next apps after changing only the two gate arguments in the scratch copy.
    await enableTestGates(frontend);
    await withApps(t, frontend, gateway, async (admin, storefront) => {
      assert.deepEqual(await readStorefront(openPage, storefront), baseline);
      assert.ok(gateway.publicReads.length > 0);
      assert.ok(
        gateway.publicReads.every(
          ({ anonymous, status, tokens }) =>
            anonymous && status === 200 && Object.keys(tokens).length === 0,
        ),
        'The public theme starts empty and is read without credentials',
      );

      const emptyReads = gateway.publicReads.length;

      await withAdmin(openPage, admin, async (page) => {
        assert.deepEqual(await readTheme(page.locator('html')), neutral);
        assert.equal(await button(page, '테마 게시').isEnabled(), true);
        await button(page, '테마 게시').click();
        await exactText(page, '초안 버전 ' + DRAFT_VERSION + ' 게시 확인').waitFor();
        assert.deepEqual(gateway.publications, [], 'Opening confirmation does not publish');

        await confirmThemeWrite(page, admin + PUBLICATION_PATH, '게시 확인', DRAFT_VERSION);
        assert.deepEqual(gateway.publications, [
          {
            authorized: true,
            method: 'POST',
            path: PUBLICATION_PATH,
            body: { expectedVersion: DRAFT_VERSION },
          },
        ]);
        await exactText(page, '테마를 게시했습니다.').waitFor();
        await assertVersions(page, DRAFT_VERSION + 1, 1);
        await assertDraftFrame(page, STORE_DRAFT);
        assert.deepEqual(await readTheme(page.locator('html')), neutral);
      });

      const beforePublished = gateway.publicReads.length;
      await readStorefront(openPage, storefront, STORE_DRAFT);
      const published = gateway.publicReads.slice(beforePublished);
      assert.ok(published.length > 0, 'The fresh storefront document read the publication');
      for (const read of published) {
        assert.deepEqual(read, {
          anonymous: true,
          status: 200,
          tokens: STORE_DRAFT,
          etag: 'W/"store-theme-1"',
        });
      }

      gateway.failPublicReads();
      const beforeFailure = gateway.publicReads.length;
      assert.deepEqual(await readStorefront(openPage, storefront), baseline);
      const failed = gateway.publicReads.slice(beforeFailure);
      assert.ok(failed.length > 0, 'The fallback document attempted a public theme read');
      for (const read of failed) {
        assert.deepEqual(read, { anonymous: true, status: 503, tokens: null, etag: null });
      }
      assert.equal(gateway.publications.length, 1);
      t.diagnostic(
        'Enabled gates: 1 authorized publication POST. Anonymous public theme GETs: ' +
          emptyReads +
          ' empty, ' +
          published.length +
          ' published, ' +
          failed.length +
          ' unavailable.',
      );
    });
  },
);

test(
  'restores a published theme to the draft before explicitly republishing it in anonymous storefront SSR',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-restore-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend);
    const gateway = await startThemeGateway({ publishedThemes: [EARLIER_THEME, STORE_DRAFT] });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(t, frontend, gateway, async (admin, storefront) => {
      const assertPublishedTheme = async (revision, tokens) => {
        const before = gateway.publicReads.length;
        await readStorefront(openPage, storefront, tokens);
        const reads = gateway.publicReads.slice(before);
        assert.ok(reads.length > 0, 'The fresh storefront document read the publication');
        for (const read of reads) {
          assert.deepEqual(read, {
            anonymous: true,
            status: 200,
            tokens,
            etag: `W/"store-theme-${revision}"`,
          });
        }
      };

      await assertPublishedTheme(2, STORE_DRAFT);

      const historyPath = HISTORY_PATH + '?page=0&size=20';
      const restorationPath = HISTORY_PATH + '/1/restoration';
      const restoredVersion = DRAFT_VERSION + 1;
      await openPage(admin, {}, async (page, context) => {
        await openAdminPreview(page, context, admin);
        await assertVersions(page, DRAFT_VERSION, 2);
        await assertDraftFrame(page, STORE_DRAFT);
        assert.deepEqual(gateway.historyReads, []);

        const [history] = await Promise.all([
          page.waitForResponse(
            (response) =>
              response.url() === admin + historyPath && response.request().method() === 'GET',
          ),
          button(page, '게시 이력 보기').click(),
        ]);
        assert.equal(history.status(), 200);
        assert.deepEqual(gateway.historyReads, [
          { authorized: true, method: 'GET', path: historyPath },
        ]);
        await exactText(page, '현재 게시 중').waitFor();

        await button(page, '게시 번호 1 초안으로 복원').click();
        await exactText(page, `게시 번호 1 → 초안 버전 ${DRAFT_VERSION} 복원 확인`).waitFor();
        assert.deepEqual(gateway.restorations, [], 'Opening confirmation does not restore');
        assert.deepEqual(gateway.publications, []);
        assert.deepEqual(gateway.rejectedWrites, []);

        await confirmThemeWrite(page, admin + restorationPath, '복원 확인', DRAFT_VERSION);
        await exactText(page, '게시 번호 1의 테마를 초안으로 복원했습니다.').waitFor();
        await assertVersions(page, restoredVersion, 2);
        await assertDraftFrame(page, EARLIER_THEME);
        assert.deepEqual(gateway.publications, [], 'Restoring the draft does not publish');
        await assertPublishedTheme(2, STORE_DRAFT);

        await button(page, '테마 게시').click();
        await exactText(page, `초안 버전 ${restoredVersion} 게시 확인`).waitFor();
        assert.deepEqual(gateway.publications, [], 'Opening confirmation does not publish');
        await confirmThemeWrite(page, admin + PUBLICATION_PATH, '게시 확인', restoredVersion);
        await exactText(page, '테마를 게시했습니다.').waitFor();
        await assertVersions(page, restoredVersion + 1, 3);
        await assertDraftFrame(page, EARLIER_THEME);
      });

      await assertPublishedTheme(3, EARLIER_THEME);
      assert.deepEqual(gateway.restorations, [
        {
          authorized: true,
          method: 'POST',
          path: restorationPath,
          body: { expectedVersion: DRAFT_VERSION },
        },
      ]);
      assert.deepEqual(gateway.publications, [
        {
          authorized: true,
          method: 'POST',
          path: PUBLICATION_PATH,
          body: { expectedVersion: restoredVersion },
        },
      ]);
      assert.deepEqual(gateway.rejectedWrites, []);
    });
  },
);

test(
  'Admin theme contrast guard blocks saving and publishing a low-contrast draft',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-contrast-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['admin']);
    const gateway = await startThemeGateway({ contrastGuard: true });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      (admin) =>
        openPage(admin, {}, async (page, context) => {
          const browserWrites = [];
          page.on('request', (request) => {
            const { pathname } = new URL(request.url());
            if (
              pathname.startsWith(ADMIN_THEME_PATH) &&
              !['GET', 'HEAD'].includes(request.method())
            ) {
              browserWrites.push({ method: request.method(), url: request.url() });
            }
          });
          await openAdminPreview(page, context, admin);
          await assertVersions(page, DRAFT_VERSION, '미게시');

          const save = button(page, '초안 저장');
          const publish = button(page, '테마 게시');
          const selectedDraft = page.getByRole('button', {
            name: '저장된 초안',
            exact: true,
            pressed: true,
          });
          const publication = page.getByRole('region', { name: '테마 게시', exact: true });
          const confirmation = publication.getByRole('group', {
            name: /^초안 버전 \d+ 게시 확인$/,
          });
          const warning = page.getByRole('status').filter({
            has: exactText(page, 'WCAG AA 4.5:1에 미달하는 색상 조합이 있습니다.'),
          });
          const passing = page.getByRole('status').filter({
            has: exactText(page, '일반 텍스트 대비 조합 11개가 WCAG AA 4.5:1 기준을 충족합니다.'),
          });
          const assertNoPublication = async () => {
            assert.equal(await publish.getAttribute('aria-expanded'), 'false');
            assert.equal(await confirmation.count(), 0);
            assert.deepEqual(gateway.publications, []);
            assert.deepEqual(gateway.restorations, []);
            assert.deepEqual(gateway.rejectedWrites, []);
          };
          const assertBlockedDraft = async () => {
            await selectedDraft.waitFor();
            await exactText(page, '현재 미리보기는 저장된 초안과 같습니다.').waitFor();
            await assertDraftFrame(page, LOW_CONTRAST_DRAFT);
            await warning.waitFor();
            await exactText(warning, '경고 글자 / 기본 배경 4.49:1').waitFor();
            for (const control of [save, publish]) {
              assert.ok(
                await control.evaluate(
                  (node) => node instanceof HTMLButtonElement && node.disabled,
                ),
              );
              // A native DOM click respects disabled without Playwright's actionability wait.
              await control.evaluate((node) => node.click());
            }
            await assertNoPublication();
            assert.deepEqual(browserWrites, []);
            assert.deepEqual(gateway.draftSaves, []);
          };

          await assertBlockedDraft();
          await button(page, '중립').click();
          await passing.waitFor();
          assert.equal(await warning.count(), 0);
          assert.equal(await save.isEnabled(), true);
          assert.equal(await publish.isDisabled(), true);
          await button(page, '저장된 초안').click();
          await assertBlockedDraft();

          await button(page, '네이비').click();
          await passing.waitFor();
          assert.equal(await warning.count(), 0);
          await assertDraftFrame(page, STORE_DRAFT);
          assert.equal(await save.isEnabled(), true);
          assert.equal(await publish.isDisabled(), true);
          await exactText(
            page,
            '현재 미리보기를 게시하려면 먼저 초안으로 저장해 주세요.',
          ).waitFor();
          assert.deepEqual(browserWrites, []);
          assert.deepEqual(gateway.draftSaves, []);

          const saveUrl = admin + ADMIN_THEME_PATH;
          const [response] = await Promise.all([
            page.waitForResponse(
              (response) => response.url() === saveUrl && response.request().method() === 'PUT',
            ),
            save.click(),
          ]);
          const colors = Object.fromEntries(
            Object.entries(STORE_DRAFT).filter(([key]) => key.startsWith('--cf-color-')),
          );
          const body = {
            expectedVersion: DRAFT_VERSION,
            colors,
            fontPresets: { '--cf-font-sans': 'arial' },
          };
          assert.equal(response.status(), 200);
          assert.deepEqual(response.request().postDataJSON(), body);
          await exactText(page, '초안을 저장했습니다.').waitFor();
          await assertVersions(page, DRAFT_VERSION + 1, '미게시');
          await assertDraftFrame(page, STORE_DRAFT);
          await selectedDraft.waitFor();
          assert.equal(await save.isEnabled(), true);
          assert.equal(await publish.isEnabled(), true);

          await publish.click();
          await exactText(confirmation, `초안 버전 ${DRAFT_VERSION + 1} 게시 확인`).waitFor();
          assert.equal(await button(confirmation, '게시 확인').isEnabled(), true);
          await button(confirmation, '취소').click();
          await confirmation.waitFor({ state: 'detached' });
          await assertNoPublication();
          assert.deepEqual(browserWrites, [{ method: 'PUT', url: saveUrl }]);
          assert.deepEqual(gateway.draftSaves, [
            { authorized: true, method: 'PUT', path: ADMIN_THEME_PATH, body },
          ]);
          assert.ok(gateway.adminReads.length > 0);
          assert.ok(gateway.adminReads.every(({ authorized }) => authorized));
          assert.deepEqual(gateway.publicReads, []);
        }),
      ['admin'],
    );
  },
);

test(
  'storefront theme font preset boundary resolves rendered fonts in Chromium',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-font-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await installFontProbe(frontend);

    const named = {
      ...STORE_DRAFT,
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    };
    const system = {
      ...named,
      '--cf-font-sans': 'system-ui, sans-serif',
      '--cf-font-display': 'system-ui, sans-serif',
      '--cf-font-serif': 'Georgia, serif',
    };
    const rejected = {
      ...named,
      '--cf-font-sans': `url(${UNAPPROVED_FONT_URL}), sans-serif`,
    };
    const scenarios = [
      { label: 'unpublished defaults', revision: null, tokens: {}, applied: {} },
      { label: 'Arial, Georgia and serif', revision: 1, tokens: named, applied: named },
      { label: 'system sans and Georgia', revision: 2, tokens: system, applied: system },
      {
        label: 'omitted display and serif presets',
        revision: 3,
        tokens: STORE_DRAFT,
        applied: STORE_DRAFT,
      },
      { label: 'unapproved font URL', revision: 4, tokens: rejected, applied: {} },
      {
        label: 'bundled fonts unavailable',
        revision: null,
        tokens: {},
        applied: {},
        failLocalFonts: true,
      },
    ];
    let scenario = scenarios[0];
    let adminDraft = named;
    const adminWrites = [];
    const watchAdminWrites = (page) => {
      page.on('request', (request) => {
        const { pathname } = new URL(request.url());
        if (
          pathname.startsWith('/api/v1/admin/store/theme') &&
          !['GET', 'HEAD'].includes(request.method())
        ) {
          adminWrites.push({ method: request.method(), pathname });
        }
      });
    };
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => adminDraft, publicTheme: () => scenario },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(t, frontend, gateway, async (admin, storefront) => {
      await openPage(admin, {}, async (page, context) => {
        watchAdminWrites(page);
        const traffic = observeFontTraffic(page, (request) => request.frame() !== page.mainFrame());
        await openAdminPreview(page, context, admin);
        await assertVersions(page, DRAFT_VERSION, '미게시');
        await assertDraftFrame(page, named);
        const iframe = page.locator('iframe[title^="테마 샘플"]');
        assert.equal(await iframe.getAttribute('sandbox'), '');
        assert.ok(await iframe.getAttribute('srcdoc'));
        const frame = iframe.contentFrame();
        await frame.locator('html').evaluate(async (root) => {
          await root.ownerDocument.fonts.ready;
        });
        for (const [locator, key] of [
          [frame.locator('body'), '--cf-font-sans'],
          [exactText(frame, 'Everyday Edit'), '--cf-font-display'],
          [exactText(frame, '매일 손이 가는 아름다움'), '--cf-font-serif'],
        ]) {
          assert.equal(
            await locator.evaluate((node) => getComputedStyle(node).fontFamily),
            named[key],
          );
        }
        assert.deepEqual(traffic.requests, [], 'The Admin preview iframe requests no fonts');
        assert.equal(await button(page, '테마 게시').count(), 0);
        assert.equal(await button(page, '초안 저장').count(), 0);
        t.diagnostic('Admin sandbox: Arial body, Georgia title, serif quote, 0 font requests.');
      });

      adminDraft = rejected;
      await openPage(admin, {}, async (page, context) => {
        watchAdminWrites(page);
        const traffic = observeFontTraffic(page, (request) => request.frame() !== page.mainFrame());
        const response = await openAdminPreview(page, context, admin);
        await exactText(page, '테마 응답 형식이 올바르지 않습니다.').waitFor();
        assert.equal(await page.locator('iframe[title^="테마 샘플"]').count(), 0);
        assert.ok(!(await response.text()).includes(UNAPPROVED_FONT_URL));
        assert.deepEqual(traffic.requests, []);
        t.diagnostic('Admin rejected draft: format error, 0 sample iframes and 0 font requests.');
      });
      assert.ok(gateway.adminReads.length > 0);
      assert.ok(gateway.adminReads.every(({ authorized }) => authorized));
      assert.deepEqual(gateway.publicReads, []);

      for (const entry of scenarios) {
        scenario = entry;
        for (const locale of ['ko', 'en']) {
          const before = gateway.publicReads.length;
          const result = await openPage(storefront, { javaScriptEnabled: false }, (page, context) =>
            readStorefrontFontProbe(page, context, storefront, locale, entry.applied, {
              failLocalFonts: entry.failLocalFonts,
            }),
          );
          const reads = gateway.publicReads.slice(before);
          assert.ok(reads.length > 0, `${scenario.label}, ${locale}: anonymous theme GET`);
          for (const read of reads) {
            assert.deepEqual(read, {
              anonymous: true,
              status: 200,
              tokens: scenario.tokens,
              etag: `W/"store-theme-${scenario.revision ?? 'none'}"`,
            });
          }
          t.diagnostic(`${scenario.label}, ${locale}: ${JSON.stringify(result)}`);
        }
      }
      assert.deepEqual(adminWrites, []);
      assert.deepEqual(gateway.rejectedWrites, []);
      assert.deepEqual(gateway.publications, []);
    });
  },
);
