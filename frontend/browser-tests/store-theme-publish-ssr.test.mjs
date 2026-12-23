// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules node --test browser-tests/store-theme-publish-ssr.test.mjs
// Use external Playwright 1.48+ with its Chromium, or set CHROMIUM_EXECUTABLE to a system Chromium.
// The runner archives committed app source from HEAD and installs from the local pnpm store.
// The font cases also use Linux Fontconfig (fc-list) and installed Korean/Latin system fonts.
// Select the home font case with --test-name-pattern='localized storefront home'.
import assert from 'node:assert/strict';
import { execFile, execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify, stripVTControlCharacters } from 'node:util';
import {
  UNAPPROVED_FONT_URL,
  installFontProbe,
  observeFontTraffic,
  parseInlineTheme,
  platformFontsFor,
  readStorefrontFontProbe,
  withFontInspection,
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
  PUBLIC_THEME_PATH,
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

function themeAppEnv(frontend, gatewayOrigin) {
  return {
    PATH: process.env.PATH,
    NODE_OPTIONS: '--dns-result-order=ipv4first',
    NEXT_PUBLIC_SITE_URL: 'http://' + APP_HOST,
    XDG_CACHE_HOME: join(frontend, '.browser-test-cache'),
    GATEWAY_URL: loopbackOrigin(gatewayOrigin),
    NEXT_TELEMETRY_DISABLED: '1',
    FORCE_COLOR: '0',
  };
}

function startNext(frontend, app, gatewayOrigin) {
  const cwd = join(frontend, 'apps', app);
  const next = join(cwd, 'node_modules/next/dist/bin/next');
  return startApp(
    app,
    cwd,
    [next, 'dev', '--hostname', APP_HOST, '--port', '0'],
    themeAppEnv(frontend, gatewayOrigin),
  );
}

async function startStandalone(frontend, app, gatewayOrigin) {
  const cwd = join(frontend, 'apps', app);
  const next = join(cwd, 'node_modules/next/dist/bin/next');
  const env = themeAppEnv(frontend, gatewayOrigin);
  await promisify(execFile)(process.execPath, [next, 'build'], {
    cwd,
    env,
    timeout: 120_000,
  });

  const bundle = join(cwd, '.next/standalone/apps', app);
  await cp(join(cwd, '.next/static'), join(bundle, '.next/static'), { recursive: true });

  const listener = createServer().listen(0, LOOPBACK);
  await once(listener, 'listening');
  const port = listener.address().port;
  const closed = once(listener, 'close');
  listener.close();
  await closed;
  return startApp(app, bundle, ['server.js'], {
    ...env,
    HOSTNAME: APP_HOST,
    PORT: String(port),
  });
}

function startApp(app, cwd, args, env) {
  const child = spawn(process.execPath, args, {
    cwd,
    detached: true,
    stdio: ['ignore', 'pipe', 'pipe'],
    env,
  });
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

async function withApps(
  t,
  frontend,
  gateway,
  exercise,
  appNames = ['admin', 'storefront'],
  start = startNext,
) {
  const started = await Promise.allSettled(
    appNames.map((app) => start(frontend, app, gateway.origin)),
  );
  const apps = started.flatMap((result) => (result.status === 'fulfilled' ? [result.value] : []));
  try {
    const failed = started.find((result) => result.status === 'rejected');
    if (failed) throw failed.reason;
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

async function confirmThemeWrite(page, url, label, expectedVersion, status = 200) {
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) => response.url() === url && response.request().method() === 'POST',
    ),
    button(page, label).click(),
  ]);
  assert.equal(response.status(), status);
  assert.deepEqual(response.request().postDataJSON(), { expectedVersion });
}

function rgbFromHex(hex) {
  const channels = hex
    .slice(1)
    .match(/.{2}/g)
    .map((channel) => Number.parseInt(channel, 16));
  return 'rgb(' + channels.join(', ') + ')';
}

async function assertStorefrontDocumentTheme(page, response, url, tokens) {
  assert.equal(response.status(), 200);
  assert.equal(response.request().resourceType(), 'document');
  assert.equal(response.url(), url);
  assert.equal(page.url(), url);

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
    if (Object.hasOwn(tokens, '--cf-font-sans')) {
      assert.equal(theme.font, tokens['--cf-font-sans']);
    }
  }
  return theme;
}

async function readStorefront(openPage, origin, tokens) {
  return openPage(origin, { javaScriptEnabled: false }, async (page, context) => {
    assert.deepEqual(await context.cookies(), []);
    const url = origin + STOREFRONT_PATH;
    const response = await page.goto(url);
    await page.getByRole('search').waitFor();
    return assertStorefrontDocumentTheme(page, response, url, tokens);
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
  'Admin console saves its first theme, reconciles a lost publication response, and restores the earlier draft',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-console-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['admin']);
    const gateway = await startThemeGateway({ startWithoutDraft: true });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    const { ['--cf-font-sans']: neutralFont, ...neutralColors } = EARLIER_THEME;
    const { ['--cf-font-sans']: navyFont, ...navyColors } = STORE_DRAFT;
    const firstFonts = {
      '--cf-font-sans': 'system-sans',
      '--cf-font-display': 'georgia',
      '--cf-font-serif': 'system-serif',
    };
    const nextFonts = { '--cf-font-sans': 'arial', '--cf-font-serif': 'system-serif' };
    const firstDraft = {
      ...neutralColors,
      '--cf-font-sans': neutralFont,
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    };
    const nextDraft = {
      ...navyColors,
      '--cf-font-sans': navyFont,
      '--cf-font-serif': 'serif',
    };
    const nextPreview = { ...nextDraft, '--cf-font-display': '' };
    const restorationPath = HISTORY_PATH + '/1/restoration';

    await withApps(
      t,
      frontend,
      gateway,
      async (admin) => {
        await openPage(admin, {}, async (page, context) => {
          const save = button(page, '초안 저장');
          const publish = button(page, '테마 게시');
          const restore = button(page, '게시 번호 1 초안으로 복원');
          const reload = button(page, '최신 초안 다시 불러오기');
          const bodyFont = page.getByRole('combobox', { name: '본문 글꼴', exact: true });
          const titleFont = page.getByRole('combobox', { name: '영문 제목 글꼴', exact: true });
          const serifFont = page.getByRole('combobox', { name: '한글 문구 글꼴', exact: true });
          const readConsole = async () => ({
            root: await readTheme(page.locator('html'), Object.keys(firstDraft)),
            fontControl: await bodyFont.evaluate((element) => {
              const { backgroundColor, color, borderColor, fontFamily } = getComputedStyle(element);
              return { backgroundColor, color, borderColor, fontFamily };
            }),
          });
          const expectOptions = async (control, ids) => {
            const values = await control
              .locator('option')
              .evaluateAll((options) => options.map((option) => option.value));
            assert.deepEqual(values.sort(), ['', ...ids].sort());
          };
          const saveDraft = async (body) => {
            const [response] = await Promise.all([
              page.waitForResponse(
                (response) =>
                  response.url() === admin + ADMIN_THEME_PATH &&
                  response.request().method() === 'PUT',
              ),
              save.click(),
            ]);
            assert.equal(response.status(), 200);
            assert.deepEqual(response.request().postDataJSON(), body);
            await exactText(page, '초안을 저장했습니다.').waitFor();
          };

          await openAdminPreview(page, context, admin);
          await assertVersions(page, '미등록', '미게시');
          await exactText(page, '저장된 초안이 없습니다.').waitFor();
          assert.equal(await button(page, '중립').getAttribute('aria-pressed'), 'true');
          assert.equal(await publish.isDisabled(), true);
          await expectOptions(bodyFont, ['system-sans', 'arial']);
          await expectOptions(titleFont, ['georgia', 'system-sans']);
          await expectOptions(serifFont, ['system-serif', 'georgia']);
          await button(page, '게시 이력 보기').click();
          await exactText(page, '게시 이력이 없습니다.').waitFor();
          const neutralConsole = await readConsole();
          assert.equal(neutralConsole.root.inline, null);
          assert.equal(neutralConsole.root.tokens['--cf-color-primary'], '#111827');

          await bodyFont.selectOption(firstFonts['--cf-font-sans']);
          await titleFont.selectOption(firstFonts['--cf-font-display']);
          await serifFont.selectOption(firstFonts['--cf-font-serif']);
          assert.equal(await publish.isDisabled(), true);
          await saveDraft({
            expectedVersion: null,
            colors: neutralColors,
            fontPresets: firstFonts,
          });
          await assertVersions(page, 0, '미게시');
          await assertDraftFrame(page, firstDraft);

          await publish.click();
          await confirmThemeWrite(page, admin + PUBLICATION_PATH, '게시 확인', 0);
          await exactText(page, '테마를 게시했습니다.').waitFor();
          await assertVersions(page, 1, 1);
          assert.deepEqual(await readConsole(), neutralConsole);

          await button(page, '네이비').click();
          await bodyFont.selectOption(nextFonts['--cf-font-sans']);
          await titleFont.selectOption('default');
          assert.equal(await publish.isDisabled(), true);
          await saveDraft({ expectedVersion: 1, colors: navyColors, fontPresets: nextFonts });
          await assertVersions(page, 2, 1);
          await assertDraftFrame(page, nextPreview);
          await button(page, '게시 이력 다시 불러오기').click();
          await restore.waitFor();
          assert.equal(await restore.isEnabled(), true);

          const readsBeforePublication = gateway.adminReads.length;
          gateway.failNextPublicationResponse();
          await publish.click();
          await confirmThemeWrite(page, admin + PUBLICATION_PATH, '게시 확인', 2, 504);
          await page
            .getByRole('alert')
            .filter({ hasText: '테마 게시 결과를 확인하지 못했습니다.' })
            .waitFor();
          await assertVersions(page, 2, 1);
          assert.equal(await save.isDisabled(), true);
          assert.equal(await publish.isDisabled(), true);
          assert.equal(await restore.isDisabled(), true);
          assert.equal(await button(page, '게시 확인').count(), 0);
          assert.equal(await exactText(page, '테마를 게시했습니다.').count(), 0);
          await assertDraftFrame(page, nextPreview);
          assert.deepEqual(await readConsole(), neutralConsole);
          assert.equal(gateway.adminReads.length, readsBeforePublication);
          assert.equal(gateway.publications.length, 2);

          const [latest] = await Promise.all([
            page.waitForResponse(
              (response) =>
                response.url() === admin + ADMIN_THEME_PATH &&
                response.request().method() === 'GET',
            ),
            reload.click(),
          ]);
          assert.equal(latest.status(), 200);
          assert.equal(latest.headers()['cache-control'], 'no-store');
          assert.deepEqual((await latest.json()).dataBody.draft, nextDraft);
          await exactText(page, '현재 선택과 최신 초안이 같습니다.').waitFor();
          await assertVersions(page, 3, 2);
          assert.equal(gateway.adminReads.length, readsBeforePublication + 1);
          assert.equal(gateway.publications.length, 2);
          assert.deepEqual(await readConsole(), neutralConsole);

          await button(page, '게시 이력 다시 불러오기').click();
          await restore.click();
          await confirmThemeWrite(page, admin + restorationPath, '복원 확인', 3);
          await exactText(page, '게시 번호 1의 테마를 초안으로 복원했습니다.').waitFor();
          await assertVersions(page, 4, 2);
          await assertDraftFrame(page, firstDraft);
          assert.deepEqual(await readConsole(), neutralConsole);
        });
      },
      ['admin'],
    );
    assert.ok(gateway.adminReads.every(({ authorized }) => authorized));
    assert.deepEqual(gateway.draftSaves, [
      {
        authorized: true,
        method: 'PUT',
        path: ADMIN_THEME_PATH,
        body: { expectedVersion: null, colors: neutralColors, fontPresets: firstFonts },
      },
      {
        authorized: true,
        method: 'PUT',
        path: ADMIN_THEME_PATH,
        body: { expectedVersion: 1, colors: navyColors, fontPresets: nextFonts },
      },
    ]);
    assert.deepEqual(
      gateway.publications,
      [0, 2].map((expectedVersion) => ({
        authorized: true,
        method: 'POST',
        path: PUBLICATION_PATH,
        body: { expectedVersion },
      })),
    );
    assert.deepEqual(gateway.restorations, [
      { authorized: true, method: 'POST', path: restorationPath, body: { expectedVersion: 3 } },
    ]);
    assert.deepEqual(gateway.publicReads, []);
    assert.deepEqual(gateway.rejectedWrites, []);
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
  'admin theme viewport keeps device layout and isolates neutral controls at original size',
  { timeout: 120_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-viewport-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    const gateway = await startThemeGateway();
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (admin) => {
        await openPage(admin, { viewport: { width: 1280, height: 940 } }, async (page, context) => {
          await openAdminPreview(page, context, admin);
          await assertDraftFrame(page, STORE_DRAFT);
          const sample = page.getByRole('region', { name: '샘플 미리보기', exact: true });
          const iframe = sample.locator('iframe');
          const frame = iframe.contentFrame();
          const originalSize = button(page, '원본 크기');
          const bodyFont = page.getByRole('combobox', { name: '본문 글꼴', exact: true });
          const readStyle = (locator) =>
            locator.evaluate((element) => {
              const { backgroundColor, color, borderColor, fontFamily } = getComputedStyle(element);
              return { backgroundColor, color, borderColor, fontFamily };
            });
          const neutralTokens = [...TOKEN_NAMES, '--cf-font-display', '--cf-font-serif'];
          const neutralRoot = await readTheme(page.locator('html'), neutralTokens);
          const neutralFontControl = await readStyle(bodyFont);
          const heading = sample.getByRole('heading', { name: '샘플 미리보기', exact: true });
          const neutralHeading = await readStyle(heading);
          const adminReads = gateway.adminReads.length;
          assert.ok(adminReads > 0);
          assert.equal(neutralRoot.inline, null);
          assert.equal(neutralRoot.tokens['--cf-color-primary'], '#111827');
          assert.equal(await iframe.getAttribute('sandbox'), '');

          async function assertViewport(width, fitted) {
            await page.waitForFunction(
              ({ width, fitted }) => {
                const frame = document.querySelector('iframe[title^="테마 샘플"]');
                const viewport = frame?.parentElement?.parentElement;
                if (!frame || !viewport || !viewport.clientWidth) return false;
                const expected = fitted ? Math.min(width, viewport.clientWidth) : width;
                return Math.abs(frame.getBoundingClientRect().width - expected) <= 1;
              },
              { width, fitted },
            );
            const interior = await frame.locator('.products').evaluate((grid) => ({
              width: grid.ownerDocument.defaultView.innerWidth,
              narrow: grid.ownerDocument.defaultView.matchMedia('(max-width: 599px)').matches,
              gap: getComputedStyle(grid).gap,
            }));
            assert.deepEqual(interior, {
              width,
              narrow: width === 390,
              gap: width === 390 ? '10px' : '16px',
            });
          }

          await assertViewport(390, true);
          await button(page, 'PC 1440px').click();
          await assertViewport(1440, true);
          const fittedWidth = (await iframe.boundingBox()).width;
          assert.ok(fittedWidth < 1440);

          await button(page, '중립').click();
          await bodyFont.selectOption('system-sans');
          await page
            .getByRole('combobox', { name: '영문 제목 글꼴', exact: true })
            .selectOption('system-sans');
          await page
            .getByRole('combobox', { name: '한글 문구 글꼴', exact: true })
            .selectOption('georgia');
          const sampleTokens = {
            ...EARLIER_THEME,
            '--cf-font-display': 'system-ui, sans-serif',
            '--cf-font-serif': 'Georgia, serif',
          };
          await assertDraftFrame(page, sampleTokens);
          const consoleWidth = await page.locator('html').evaluate((root) => root.scrollWidth);

          await originalSize.click();
          assert.equal(await originalSize.getAttribute('aria-pressed'), 'true');
          await assertViewport(1440, false);
          assert.deepEqual(await readTheme(page.locator('html'), neutralTokens), neutralRoot);
          assert.deepEqual(await readStyle(heading), neutralHeading);
          assert.deepEqual(await readStyle(bodyFont), neutralFontControl);
          const scrollArea = sample.getByRole('region', { name: '원본 크기 미리보기 스크롤 영역' });
          assert.equal(await scrollArea.getAttribute('tabindex'), '0');
          assert.ok(await scrollArea.evaluate((area) => area.scrollWidth > area.clientWidth));
          assert.equal(
            await page.locator('html').evaluate((root) => root.scrollWidth),
            consoleWidth,
          );
          await scrollArea.focus();
          await page.keyboard.press('ArrowRight');
          await page.waitForFunction(() => document.activeElement?.scrollLeft > 0);

          await originalSize.click();
          assert.equal(await originalSize.getAttribute('aria-pressed'), 'false');
          await assertViewport(1440, true);
          await page.setViewportSize({ width: 760, height: 940 });
          await assertViewport(1440, true);
          assert.ok((await iframe.boundingBox()).width > 0);
          await button(page, '모바일 390px').click();
          assert.equal(await button(page, '모바일 390px').getAttribute('aria-pressed'), 'true');
          await assertViewport(390, true);
          await assertDraftFrame(page, sampleTokens);

          assert.deepEqual(await readTheme(page.locator('html'), neutralTokens), neutralRoot);
          assert.deepEqual(await readStyle(bodyFont), neutralFontControl);
          assert.equal(await button(page, '초안 저장').count(), 0);
          assert.equal(await button(page, '테마 게시').count(), 0);
          assert.equal(gateway.adminReads.length, adminReads);
          assert.deepEqual(gateway.publicReads, []);
          assert.deepEqual(gateway.draftSaves, []);
          assert.deepEqual(gateway.publications, []);
        });
      },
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

const HOME_HERO = 'main section[aria-labelledby="main-visual-title"]';
const HERO_CTA = HOME_HERO + ' a:first-child';
const HERO_TITLE = HOME_HERO + ' h1';
const HERO_SUBTITLE = HOME_HERO + ' p';
const HOME_SANS_ASSET = /^\/_next\/static\/media\/PretendardVariable\.subset\.\d+\.[\w-]+\.woff2?$/;
const HOME_DISPLAY_ASSET =
  /^\/_next\/static\/media\/cormorant-garamond-latin-(?:300-normal|400-(?:normal|italic))\.[\w-]+\.woff2?$/;
const HOME_TITLE_ASSET = /\/cormorant-garamond-latin-300-normal\./;
const HOME_SERIF_ASSET =
  /^\/_next\/static\/media\/noto-serif-kr-(?:\d+|latin)-400-normal\.[\w-]+\.woff2?$/;

async function assertHomeHeroFonts(page, fontsFor, tokens, useBundledFonts) {
  for (const [selector, role, family] of [
    [HERO_CTA, 'sans', 'Pretendard Variable'],
    [HERO_TITLE + ' span:nth-child(1)', 'display', 'Cormorant Garamond'],
    [HERO_TITLE + ' span:nth-child(2)', 'display', 'Cormorant Garamond'],
    [HERO_SUBTITLE, 'serif', 'Noto Serif KR'],
  ]) {
    const element = page.locator(selector);
    const { text, stack, weight } = await element.evaluate((node) => {
      const style = getComputedStyle(node);
      return { text: node.textContent, stack: style.fontFamily, weight: style.fontWeight };
    });
    const preset = tokens['--cf-font-' + role];
    if (preset) assert.equal(stack, preset);
    else assert.equal(stack.split(',')[0].replaceAll('"', ''), family);
    if (role === 'display') assert.equal(weight, '300', `${selector} uses weight 300`);

    const fonts = await fontsFor(selector);
    assert.ok(fonts.length, `${role} has rendered glyphs`);
    if (useBundledFonts && !preset) {
      assert.ok(
        fonts.every(
          (font) =>
            font.isCustomFont &&
            (font.familyName === family || font.familyName.startsWith(family + ' ')),
        ),
        `${role} uses ${family}: ${JSON.stringify(fonts)}`,
      );
    } else {
      assert.ok(
        fonts.every((font) => !font.isCustomFont),
        `${role} uses system glyphs`,
      );
      // A Korean CTA can mix Hangul and Latin digits across multiple installed faces.
      for (const character of new Set(text.match(/[\p{L}\p{N}]/gu))) {
        assert.ok(
          fonts.some((font) => platformFontsFor(character).has(font.familyName)),
          `${role} has system font coverage for ${character}: ${JSON.stringify(fonts)}`,
        );
      }
    }
  }
}

async function activateHomeCtaWithKeyboard(page, cta, destination) {
  // A synthetic 204 observes the real keyboard navigation without replacing the home document.
  await page.route(destination, (route) => route.fulfill({ status: 204 }));
  const isFocused = () => cta.evaluate((node) => node === document.activeElement);
  for (let tab = 0; tab < 20 && !(await isFocused()); tab++) {
    await page.keyboard.press('Tab');
  }
  assert.ok(await isFocused(), 'The home CTA is reachable by Tab');
  assert.ok(
    await cta.evaluate((node) => {
      const { outlineStyle, outlineWidth } = getComputedStyle(node);
      return (
        node.matches(':focus-visible') && outlineStyle !== 'none' && parseFloat(outlineWidth) > 0
      );
    }),
    'The home CTA has a visible keyboard focus indicator',
  );
  const home = page.url();
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) =>
        response.url() === destination &&
        response.request().isNavigationRequest() &&
        response.frame() === page.mainFrame(),
    ),
    page.keyboard.press('Enter'),
  ]);
  assert.equal(response.status(), 204);
  assert.equal(page.url(), home);
}

async function readFontTransfers(page, requests) {
  const transfers = await page.evaluate(() =>
    performance
      .getEntriesByType('resource')
      .filter(({ name }) => /\.woff2?$/.test(new URL(name).pathname))
      .map(({ name, transferSize, encodedBodySize }) => ({ name, transferSize, encodedBodySize })),
  );
  assert.deepEqual(transfers.map(({ name }) => name).sort(), [...requests].sort());
  for (const { name, transferSize, encodedBodySize } of transfers) {
    assert.ok(encodedBodySize > 0 && transferSize >= encodedBodySize, name + ' transferred bytes');
  }
  return {
    transferBytes: transfers.reduce((total, { transferSize }) => total + transferSize, 0),
    bodyBytes: transfers.reduce((total, { encodedBodySize }) => total + encodedBodySize, 0),
  };
}

async function readHomeFonts(page, context, origin, locale, tokens, { partial, keyboard = false }) {
  assert.deepEqual(await context.cookies(), []);
  const path = locale === 'ko' ? '/' : '/en';
  const traffic = observeFontTraffic(page);
  const releaseFonts = Promise.withResolvers();
  if (partial) {
    await page.route(origin + '/_next/static/media/**', async (route) => {
      if (/\.woff2?$/.test(new URL(route.request().url()).pathname)) await releaseFonts.promise;
      await route.fallback();
    });
  }

  try {
    const response = await page.goto(origin + path, { waitUntil: 'domcontentloaded' });
    assert.equal(response.status(), 200);
    assert.equal(response.url(), origin + path);
    assert.equal(response.request().resourceType(), 'document');
    const html = await response.text();
    const openingHtml = /<html\b[^>]*>/i.exec(html)?.[0];
    assert.ok(openingHtml, 'The original home response contains an opening <html> tag');
    assert.equal(/\slang="([^"]*)"/i.exec(openingHtml)?.[1], locale);
    assert.deepEqual(parseInlineTheme(/\sstyle="([^"]*)"/i.exec(openingHtml)?.[1]), tokens);
    assert.match(html, /<h1\b[^>]*\bid="main-visual-title"/);

    const cta = page.locator(HERO_CTA);
    const title = page.locator(HERO_TITLE);
    const subtitle = page.locator(HERO_SUBTITLE);
    assert.equal(await cta.getAttribute('href'), locale === 'ko' ? '/shop' : '/en/shop');
    for (const element of [cta, subtitle]) {
      const text = await element.textContent();
      assert.equal(/\p{Script=Hangul}/u.test(text), locale === 'ko', text);
      assert.match(text, /\p{L}/u);
    }
    await withFontInspection(page, context, async (fontsFor) => {
      if (partial) {
        await page.waitForFunction(
          (faces) =>
            faces.every(([family, weight]) =>
              [...document.fonts].some(
                (face) =>
                  face.family.includes(family) &&
                  face.weight === weight &&
                  face.status === 'loading' &&
                  face.display === 'swap',
              ),
            ),
          [
            ['Cormorant Garamond', '300'],
            ['Noto Serif KR', '400'],
          ],
        );
        await assertHomeHeroFonts(page, fontsFor, tokens, false);
        for (const element of [title, subtitle, cta]) {
          assert.ok(
            await element.evaluate((node, hero) => {
              const clip = node.closest(hero).getBoundingClientRect();
              const range = document.createRange();
              range.selectNodeContents(node);
              const lines = Array.from(range.getClientRects());
              return (
                node.checkVisibility({ opacityProperty: true, visibilityProperty: true }) &&
                lines.length > 0 &&
                lines.every(
                  ({ left, top, right, bottom, width, height }) =>
                    width > 0 &&
                    height > 0 &&
                    left >= Math.max(0, clip.left) &&
                    top >= Math.max(0, clip.top) &&
                    right <= Math.min(innerWidth, clip.right) &&
                    bottom <= Math.min(innerHeight, clip.bottom),
                )
              );
            }, HOME_HERO),
            'Fallback text is visible within the hero and viewport: ' + element,
          );
        }
        assert.deepEqual(traffic.responses, [], 'Fallback text is visible while fonts are held');
        if (keyboard) {
          await activateHomeCtaWithKeyboard(
            page,
            cta,
            new URL(await cta.getAttribute('href'), origin).href,
          );
          assert.deepEqual(traffic.responses, [], 'Enter activates the CTA while fonts are held');
          return;
        }
        releaseFonts.resolve();
      }
      await page.waitForLoadState('load');
      await page.evaluate(async () => {
        await document.fonts.ready;
      });
      await assertHomeHeroFonts(page, fontsFor, tokens, partial);
    });
  } finally {
    releaseFonts.resolve();
  }

  // Activating a link can interrupt document loading even when the destination returns 204.
  if (keyboard) return;

  const paths = traffic.requests.map((request) => {
    const url = new URL(request);
    assert.equal(url.origin, origin);
    assert.ok(
      HOME_DISPLAY_ASSET.test(url.pathname) || HOME_SERIF_ASSET.test(url.pathname),
      request,
    );
    return url.pathname;
  });
  assert.equal(new Set(paths).size, paths.length, 'No font asset is requested twice');
  if (partial) {
    assert.ok(
      paths.some((path) => HOME_TITLE_ASSET.test(path)),
      'Home title requests the Latin 300 face',
    );
    const subset =
      locale === 'ko' ? /\/noto-serif-kr-\d+-400-normal\./ : /\/noto-serif-kr-latin-400-normal\./;
    assert.ok(
      paths.some((path) => subset.test(path)),
      `${locale} home subtitle requests its serif subset`,
    );
    if (locale === 'en') {
      assert.ok(
        paths.every((path) => !/\/noto-serif-kr-\d+-400-normal\./.test(path)),
        'The English home does not transfer Korean-only serif subsets',
      );
    }
  } else {
    assert.deepEqual(paths, [], 'An all-system home requests no fonts');
  }
  assert.deepEqual(traffic.failures, []);
  for (const { url, status } of traffic.responses) assert.equal(status, 200, url);
  assert.deepEqual(traffic.responses.map(({ url }) => url).sort(), [...traffic.requests].sort());
  return { requests: paths.length, ...(await readFontTransfers(page, traffic.requests)) };
}

test(
  'localized storefront home uses published system presets and swaps omitted fonts',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-home-font-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['storefront']);

    const publications = [
      {
        revision: 1,
        tokens: {
          ...EARLIER_THEME,
          '--cf-font-display': 'system-ui, sans-serif',
          '--cf-font-serif': 'serif',
        },
        partial: false,
      },
      { revision: 2, tokens: STORE_DRAFT, partial: true },
    ];
    let publication = publications[0];
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => STORE_DRAFT, publicTheme: () => publication },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront) => {
        for (publication of publications) {
          const { revision, tokens, partial } = publication;
          for (const locale of ['ko', 'en']) {
            const before = gateway.publicReads.length;
            const contextOptions = {
              javaScriptEnabled: false,
              viewport: { width: 1440, height: 900 },
            };
            const { requests, transferBytes, bodyBytes } = await openPage(
              storefront,
              contextOptions,
              (page, context) =>
                readHomeFonts(page, context, storefront, locale, tokens, { partial }),
            );
            if (partial) {
              await openPage(storefront, contextOptions, (page, context) =>
                readHomeFonts(page, context, storefront, locale, tokens, {
                  partial,
                  keyboard: true,
                }),
              );
            }
            const reads = gateway.publicReads.slice(before);
            assert.ok(reads.length > 0, `${locale} home reads the public theme`);
            for (const read of reads) {
              assert.deepEqual(read, {
                anonymous: true,
                status: 200,
                tokens,
                etag: `W/"store-theme-${revision}"`,
              });
            }
            t.diagnostic(
              `${locale} home, ${partial ? 'partial, held then released' : 'all-system'}: ${requests} font requests, ${bodyBytes} encoded body bytes, ${transferBytes} Resource Timing transfer bytes`,
            );
          }
        }
      },
      ['storefront'],
      startStandalone,
    );
  },
);

async function readStandaloneFontDocument(page, url, locale, tokens, unavailableFont) {
  const traffic = observeFontTraffic(page);
  const response = await page.goto(url);
  const theme = await assertStorefrontDocumentTheme(page, response, url, tokens);
  const html = await response.text();
  const openingHtml = /<html\b[^>]*>/i.exec(html)?.[0];
  assert.equal(/\slang="([^"]*)"/i.exec(openingHtml)?.[1], locale);
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  assert.doesNotMatch(html, /<link\b(?=[^>]*\brel="preload")(?=[^>]*\bas="font")[^>]*>/i);
  assert.equal(await page.locator('link[rel~="preload" i][as="font" i]').count(), 0);

  const links = (await response.headerValues('link')).flatMap((header) =>
    header.split(/,\s*(?=<)/),
  );
  for (const link of links) {
    const relation = /;\s*rel\s*=\s*(?:"([^"]*)"|([^;\s]+))/i.exec(link);
    const types = (relation?.[1] ?? relation?.[2] ?? '').toLowerCase().split(/\s+/);
    if (types.includes('preload')) {
      assert.doesNotMatch(link, /;\s*as\s*=\s*"?font"?(?:\s*;|\s*$)/i);
    }
  }

  await page.evaluate(async () => {
    await document.fonts.ready;
  });
  // Chromium can report requestfailed after receiving a font response with status 404.
  assert.deepEqual(
    traffic.failures.filter((request) => !unavailableFont?.test(new URL(request).pathname)),
    [],
  );
  const origin = new URL(url).origin;
  const assets = traffic.requests.map((request) => {
    const asset = new URL(request);
    assert.equal(asset.origin, origin);
    assert.match(asset.pathname, /^\/_next\/static\/media\/[^/]+\.woff2?$/);
    return asset.pathname;
  });
  for (const { status, url } of traffic.responses) {
    const expected = unavailableFont?.test(new URL(url).pathname) ? 404 : 200;
    assert.equal(status, expected, url);
  }
  assert.deepEqual(traffic.responses.map(({ url }) => url).sort(), [...traffic.requests].sort());
  return { theme, assets: assets.sort() };
}

test(
  'standalone release storefront uses only bundled fonts across locale entry routes',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-font-release-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    // Use the unmodified release source, with a different valid publication waiting on the gateway.
    const frontend = installWorkspace(scratch);
    const publication = {
      revision: 1,
      tokens: {
        ...EARLIER_THEME,
        '--cf-font-display': 'Georgia, serif',
        '--cf-font-serif': 'serif',
      },
    };
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => STORE_DRAFT, publicTheme: () => publication },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront) => {
        for (const [locale, path] of [
          ['ko', '/'],
          ['en', '/en'],
          ['ko', '/search'],
          ['en', '/en/search'],
        ]) {
          const { theme, assets } = await openPage(
            storefront,
            { javaScriptEnabled: false },
            (page) => readStandaloneFontDocument(page, storefront + path, locale),
          );
          assert.match(theme.font, /Pretendard Variable/);
          const allowed = [HOME_SANS_ASSET, HOME_DISPLAY_ASSET, HOME_SERIF_ASSET];
          for (const asset of assets) {
            assert.ok(
              allowed.some((pattern) => pattern.test(asset)),
              path + ' loaded ' + asset,
            );
          }
          assert.ok(
            assets.some((asset) => HOME_SANS_ASSET.test(asset)),
            path,
          );
          if (path === '/' || path === '/en') {
            assert.ok(
              assets.some((asset) => HOME_DISPLAY_ASSET.test(asset)),
              path,
            );
            assert.ok(
              assets.some((asset) => HOME_SERIF_ASSET.test(asset)),
              path,
            );
          }
          t.diagnostic(path + ': bundled font responses ' + assets.length + ', font preloads 0');
        }
      },
      ['storefront'],
      startStandalone,
    );
    assert.deepEqual(
      gateway.publicReads,
      [],
      'The release storefront does not read the publication',
    );
    assert.deepEqual(gateway.adminReads, []);
    assert.deepEqual(gateway.rejectedWrites, []);
  },
);

test(
  'standalone storefront initial HTML keeps the published font allowlist across locales',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-font-allowlist-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['storefront']);

    const systemPresets = [
      {
        ...EARLIER_THEME,
        '--cf-font-display': 'system-ui, sans-serif',
        '--cf-font-serif': 'Georgia, serif',
      },
      {
        ...STORE_DRAFT,
        '--cf-font-display': 'Georgia, serif',
        '--cf-font-serif': 'serif',
      },
    ];
    const rejectedFonts = [
      'pretendard',
      'url(' + UNAPPROVED_FONT_URL + '), sans-serif',
      'url(/fonts/unapproved-theme-font.woff2), sans-serif',
    ];
    let publication = { revision: null, tokens: {} };
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => STORE_DRAFT, publicTheme: () => publication },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront) => {
        for (const locale of ['ko', 'en']) {
          const url = storefront + (locale === 'en' ? '/en' : '/');
          async function readDocument(
            revision,
            tokens,
            applied,
            { address = url, inspectHome = false, unavailableFont } = {},
          ) {
            publication = { revision, tokens };
            const before = gateway.publicReads.length;
            const result = await openPage(
              storefront,
              { javaScriptEnabled: false },
              async (page, context) => {
                if (unavailableFont) {
                  await page.route(
                    (asset) => asset.origin === storefront && unavailableFont.test(asset.pathname),
                    (route) => route.fulfill({ status: 404 }),
                  );
                }
                const document = await readStandaloneFontDocument(
                  page,
                  address,
                  locale,
                  applied,
                  unavailableFont,
                );
                if (inspectHome) {
                  await withFontInspection(page, context, (fontsFor) =>
                    assertHomeHeroFonts(page, fontsFor, applied, !unavailableFont),
                  );
                }
                return document;
              },
            );
            const reads = gateway.publicReads.slice(before);
            assert.ok(reads.length > 0, address + ' reads the selected publication');
            for (const read of reads) {
              assert.deepEqual(read, {
                anonymous: true,
                status: 200,
                tokens,
                etag: 'W/"store-theme-' + (revision ?? 'none') + '"',
              });
            }
            return result;
          }

          const fallback = await readDocument(null, {});
          assert.ok(fallback.assets.some((asset) => /PretendardVariable\.subset\./.test(asset)));
          assert.ok(fallback.assets.some((asset) => HOME_DISPLAY_ASSET.test(asset)));
          assert.ok(fallback.assets.some((asset) => HOME_SERIF_ASSET.test(asset)));
          for (const [index, tokens] of systemPresets.entries()) {
            const { assets } = await readDocument(index + 1, tokens, tokens);
            assert.deepEqual(assets, [], locale + ' requests no assets for approved system fonts');
          }
          const search = locale === 'ko' ? '/search' : '/en/search';
          const preset = systemPresets[0];
          const { assets } = await readDocument(1, preset, preset, {
            address: storefront + search,
          });
          assert.deepEqual(assets, [], search + ' requests no assets for approved system fonts');
          for (const [index, value] of rejectedFonts.entries()) {
            const tokens = { ...systemPresets[0], '--cf-font-sans': value };
            assert.deepEqual(
              await readDocument(index + 3, tokens),
              fallback,
              locale + ' falls back to the same local assets for ' + value,
            );
          }
          const bundledAssets = {
            '--cf-font-sans': HOME_SANS_ASSET,
            '--cf-font-display': HOME_DISPLAY_ASSET,
            '--cf-font-serif': HOME_SERIF_ASSET,
          };
          for (const [index, [slot, assetPattern]] of Object.entries(bundledAssets).entries()) {
            const tokens = { ...systemPresets[1] };
            delete tokens[slot];
            const { assets } = await readDocument(index + 6, tokens, tokens, { inspectHome: true });
            assert.ok(assets.length > 0, locale + ' requests a bundled asset for ' + slot);
            assert.ok(
              assets.every((asset) => assetPattern.test(asset)),
              locale + ' only requests bundled assets for ' + slot + ': ' + assets.join(', '),
            );
            t.diagnostic(locale + ' ' + slot + ': ' + assets.length + ' bundled font responses');

            if (slot === '--cf-font-display') {
              const { assets: fallbackAssets } = await readDocument(index + 6, tokens, tokens, {
                inspectHome: true,
                unavailableFont: HOME_TITLE_ASSET,
              });
              assert.ok(fallbackAssets.some((asset) => HOME_TITLE_ASSET.test(asset)));
              assert.ok(fallbackAssets.every((asset) => HOME_DISPLAY_ASSET.test(asset)));
              t.diagnostic(locale + ' home title renders system glyphs after a synthetic font 404');
            }
          }
        }
      },
      ['storefront'],
      startStandalone,
    );
    assert.deepEqual(gateway.adminReads, []);
    assert.deepEqual(gateway.rejectedWrites, []);
  },
);

function observeFirstHomePaint({ title, subtitle, action }) {
  const frames = [];
  let firstContentfulPaint;
  let nextFrame;
  function sample(at) {
    if (document.body) {
      const body = getComputedStyle(document.body);
      const heading = document.querySelector(title);
      const lead = document.querySelector(subtitle);
      const cta = document.querySelector(action);
      const heroSection = heading?.closest('section');
      const frame = {
        background: body.backgroundColor,
        foreground: body.color,
        sans: body.fontFamily,
        hero:
          heroSection && lead && cta
            ? {
                background: getComputedStyle(heroSection).backgroundColor,
                foreground: getComputedStyle(heroSection).color,
                display: getComputedStyle(heading).fontFamily,
                serif: getComputedStyle(lead).fontFamily,
                actionBackground: getComputedStyle(cta).backgroundColor,
                actionForeground: getComputedStyle(cta).color,
              }
            : null,
      };
      if (JSON.stringify(frames.at(-1)?.frame) !== JSON.stringify(frame)) {
        frames.push({ at, frame });
      }
    }
    nextFrame = requestAnimationFrame(sample);
  }
  const observer = new PerformanceObserver((list) => {
    const entry = list.getEntriesByName('first-contentful-paint')[0];
    if (!entry) return;
    firstContentfulPaint = entry.startTime;
    observer.disconnect();
  });
  observer.observe({ type: 'paint', buffered: true });
  // Sample before Chromium reports paint, which can arrive after a late style change.
  nextFrame = requestAnimationFrame(sample);
  window.homeThemePaint = {
    get firstContentfulPaint() {
      return firstContentfulPaint;
    },
    frames,
    finish() {
      cancelAnimationFrame(nextFrame);
      return frames;
    },
  };
}

async function checkHomePaint(page, context, origin, locale, navigate, tokens) {
  await page.bringToFront();
  const url = origin + (locale === 'ko' ? '/' : '/en');
  const menuLabel = locale === 'ko' ? '전체 메뉴 열기' : 'Open menu';
  const menu = button(page, menuLabel);
  const fontRequests = [];
  const externalStylesheets = [];
  const recordThemeAsset = (request) => {
    const resource = new URL(request.url());
    if (request.resourceType() === 'font' || /\.woff2?$/.test(resource.pathname)) {
      fontRequests.push(request.url());
    }
    if (request.resourceType() === 'stylesheet' && resource.origin !== origin) {
      externalStylesheets.push(request.url());
    }
  };
  page.on('request', recordThemeAsset);
  const releaseScripts = Promise.withResolvers();
  let heldScripts = 0;
  const scriptChunk = (url) =>
    url.origin === origin &&
    url.pathname.startsWith('/_next/static/') &&
    url.pathname.endsWith('.js');
  const holdScript = async (route) => {
    if (route.request().resourceType() === 'script') {
      heldScripts++;
      await releaseScripts.promise;
    }
    await route.fallback();
  };
  await page.route(scriptChunk, holdScript);
  try {
    const response = await navigate(url);
    await page.locator(HERO_TITLE).waitFor();
    await page.waitForFunction(() => {
      const paint = window.homeThemePaint;
      return (
        paint?.firstContentfulPaint !== undefined && paint.frames.some(({ frame }) => frame.hero)
      );
    });
    const firstPaintFrame = await page.evaluate(() => {
      const { firstContentfulPaint, frames } = window.homeThemePaint;
      return frames.findLastIndex(({ at }) => at <= firstContentfulPaint);
    });
    assert.notEqual(firstPaintFrame, -1, 'A style sample precedes first contentful paint');
    await page.waitForFunction(
      (first) => window.homeThemePaint.frames.slice(first).some(({ frame }) => frame.hero),
      firstPaintFrame,
    );
    assert.ok(heldScripts > 0, 'Next client scripts are held at first contentful paint');
    assert.equal(await menu.getAttribute('aria-expanded'), 'false');
    assert.equal(await page.getByRole('dialog').count(), 0);
    await assertStorefrontDocumentTheme(page, response, url, tokens);
    assert.equal(await page.locator('html').getAttribute('lang'), locale);
    await withFontInspection(page, context, (fontsFor) =>
      assertHomeHeroFonts(page, fontsFor, tokens, false),
    );

    releaseScripts.resolve();
    await page.waitForLoadState('load');
    // showModal and the ARIA state require the real React menu handler.
    await page.waitForFunction((label) => {
      const control = [...document.querySelectorAll('button[aria-haspopup="dialog"]')].find(
        (button) => button.getAttribute('aria-label') === label,
      );
      if (control?.getAttribute('aria-expanded') === 'true') return true;
      control?.click();
      return false;
    }, menuLabel);
    await page.getByRole('dialog').waitFor();
    await page.keyboard.press('Escape');
    await page.getByRole('dialog').waitFor({ state: 'hidden' });
    await page.waitForFunction((label) => {
      const control = [...document.querySelectorAll('button[aria-haspopup="dialog"]')].find(
        (button) => button.getAttribute('aria-label') === label,
      );
      return control?.getAttribute('aria-expanded') === 'false';
    }, menuLabel);
    await withFontInspection(page, context, (fontsFor) =>
      assertHomeHeroFonts(page, fontsFor, tokens, false),
    );
    await assertStorefrontDocumentTheme(page, response, url, tokens);
    const frames = await page.evaluate(() => window.homeThemePaint.finish());
    const hero = {
      background: rgbFromHex(tokens['--cf-color-accent']),
      foreground: rgbFromHex(tokens['--cf-color-accent-fg']),
      display: tokens['--cf-font-display'],
      serif: tokens['--cf-font-serif'],
      actionBackground: rgbFromHex(tokens['--cf-color-primary']),
      actionForeground: rgbFromHex(tokens['--cf-color-primary-fg']),
    };
    for (const { frame } of frames.slice(firstPaintFrame)) {
      assert.deepEqual(
        frame,
        {
          background: rgbFromHex(tokens['--cf-color-bg']),
          foreground: rgbFromHex(tokens['--cf-color-fg']),
          sans: tokens['--cf-font-sans'],
          hero: frame.hero === null ? null : hero,
        },
        locale + ' styles from first contentful paint through the hydrated menu',
      );
    }
    assert.equal(await page.locator('link[rel~="preload" i][as="font" i]').count(), 0);
    assert.deepEqual(fontRequests, [], 'Published system presets need no webfont requests');
    assert.deepEqual(externalStylesheets, [], 'No external stylesheet is requested');
    assert.deepEqual(await context.cookies(), [], 'The storefront reader stays anonymous');
  } finally {
    releaseScripts.resolve();
    await page.unroute(scriptChunk, holdScript);
    page.removeListener('request', recordThemeAsset);
  }
}

test(
  'keeps the published storefront theme from first paint through hydration on anonymous reload',
  { timeout: 300_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-first-paint-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend);
    const gateway = await startThemeGateway({ startWithoutDraft: true });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);
    const first = {
      ...EARLIER_THEME,
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    };
    const next = {
      ...STORE_DRAFT,
      '--cf-font-display': 'system-ui, sans-serif',
      '--cf-font-serif': 'Georgia, serif',
    };

    await withApps(
      t,
      frontend,
      gateway,
      async (admin, storefront) => {
        await openPage(admin, {}, async (adminPage, context) => {
          await openAdminPreview(adminPage, context, admin);
          await assertVersions(adminPage, '미등록', '미게시');
          const save = async (palette, tokens, [body, display, serif], expectedVersion) => {
            await button(adminPage, palette).click();
            await adminPage
              .getByRole('combobox', { name: '본문 글꼴', exact: true })
              .selectOption(body);
            await adminPage
              .getByRole('combobox', { name: '영문 제목 글꼴', exact: true })
              .selectOption(display);
            await adminPage
              .getByRole('combobox', { name: '한글 문구 글꼴', exact: true })
              .selectOption(serif);
            const [response] = await Promise.all([
              adminPage.waitForResponse(
                (response) =>
                  response.url() === admin + ADMIN_THEME_PATH &&
                  response.request().method() === 'PUT',
              ),
              button(adminPage, '초안 저장').click(),
            ]);
            assert.equal(response.status(), 200);
            assert.equal(response.request().postDataJSON().expectedVersion, expectedVersion);
            assert.deepEqual((await response.json()).dataBody.draft, tokens);
            await exactText(adminPage, '초안을 저장했습니다.').waitFor();
          };
          const publish = async (version, revision) => {
            await button(adminPage, '테마 게시').click();
            await confirmThemeWrite(adminPage, admin + PUBLICATION_PATH, '게시 확인', version);
            await exactText(adminPage, '테마를 게시했습니다.').waitFor();
            await assertVersions(adminPage, version + 1, revision);
          };

          await save('중립', first, ['system-sans', 'georgia', 'system-serif'], null);
          await publish(0, 1);
          await save('네이비', next, ['arial', 'system-sans', 'georgia'], 1);
          await assertVersions(adminPage, 2, 1);
          await assertDraftFrame(adminPage, next);
          assert.equal(gateway.publications.length, 1);

          await openPage(storefront, {}, async (ko, koContext) => {
            await openPage(storefront, {}, async (en, enContext) => {
              const readers = [
                [ko, koContext, 'ko'],
                [en, enContext, 'en'],
              ];
              const check = async (tokens, revision, reload) => {
                for (const [page, context, locale] of readers) {
                  if (!reload) {
                    await page.addInitScript(observeFirstHomePaint, {
                      title: HERO_TITLE + ' span:nth-child(1)',
                      subtitle: HERO_SUBTITLE,
                      action: HERO_CTA,
                    });
                  }
                  const before = gateway.publicReads.length;
                  await checkHomePaint(
                    page,
                    context,
                    storefront,
                    locale,
                    (url) =>
                      reload
                        ? page.reload({ waitUntil: 'commit' })
                        : page.goto(url, { waitUntil: 'commit' }),
                    tokens,
                  );
                  const reads = gateway.publicReads.slice(before);
                  assert.ok(reads.length > 0, locale + ' read the public theme');
                  for (const read of reads) {
                    assert.deepEqual(read, {
                      anonymous: true,
                      status: 200,
                      tokens,
                      etag: 'W/"store-theme-' + revision + '"',
                    });
                  }
                }
              };
              await check(first, 1, false);
              await check(first, 1, true);
              await publish(2, 2);
              await check(next, 2, true);
            });
          });
        });
      },
      ['admin', 'storefront'],
      startStandalone,
    );

    assert.equal(gateway.draftSaves.length, 2);
    assert.deepEqual(
      gateway.publications.map(({ authorized, body }) => [authorized, body.expectedVersion]),
      [
        [true, 0],
        [true, 2],
      ],
    );
    assert.deepEqual(gateway.rejectedWrites, []);
  },
);

test(
  'localized storefront home reloads the latest theme and falls back on failure or empty publication',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-home-theme-cache-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['storefront']);

    const unpublished = { revision: null, tokens: {} };
    const earlier = { revision: 1, tokens: EARLIER_THEME };
    const latest = { revision: 2, tokens: STORE_DRAFT };
    let publication = unpublished;
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => STORE_DRAFT, publicTheme: () => publication },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront) => {
        for (const locale of ['ko', 'en']) {
          publication = unpublished;
          const url = storefront + (locale === 'en' ? '/en' : '/');
          await openPage(storefront, { javaScriptEnabled: false }, async (page, context) => {
            assert.deepEqual(await context.cookies(), []);
            const navigate = async (action, { status, tokens, etag }) => {
              const before = gateway.publicReads.length;
              const response = await action();
              await page.locator(HERO_TITLE).waitFor();
              assert.equal(await page.locator('html').getAttribute('lang'), locale);
              const theme = await assertStorefrontDocumentTheme(
                page,
                response,
                url,
                status === 200 && Object.keys(tokens).length ? tokens : undefined,
              );
              const reads = gateway.publicReads.slice(before);
              assert.ok(reads.length > 0, locale + ' document must read the current public theme');
              for (const read of reads) {
                assert.deepEqual(read, { anonymous: true, status, tokens, etag });
              }
              return theme;
            };
            const reload = (expected) => navigate(() => page.reload(), expected);
            const empty = { status: 200, tokens: {}, etag: 'W/"store-theme-none"' };
            const first = { status: 200, tokens: earlier.tokens, etag: 'W/"store-theme-1"' };
            const next = { status: 200, tokens: latest.tokens, etag: 'W/"store-theme-2"' };
            const failed = { status: 503, tokens: null, etag: null };

            const baseline = await navigate(() => page.goto(url), empty);
            assert.equal(baseline.tokens['--cf-color-bg'], '#f7f3ef');
            assert.equal(baseline.background, 'rgb(247, 243, 239)');
            assert.match(baseline.font, /Pretendard Variable/);
            publication = earlier;
            await reload(first);

            // Probe the public conditional GET separately. SSR always reads without a validator.
            const conditionalRead = (etag) =>
              fetch(gateway.origin + PUBLIC_THEME_PATH, {
                headers: { 'if-none-match': etag },
                signal: AbortSignal.timeout(3000),
              });
            const unchanged = await conditionalRead(first.etag);
            assert.equal(unchanged.status, 304);
            assert.equal(unchanged.headers.get('etag'), first.etag);
            assert.deepEqual(unchanged.headers.get('cache-control')?.split(/,\s*/).sort(), [
              'max-age=60',
              'public',
            ]);
            assert.equal(await unchanged.text(), '');
            await reload(first);

            publication = latest;
            const changed = await conditionalRead(first.etag);
            assert.equal(changed.status, 200);
            assert.equal(changed.headers.get('etag'), next.etag);
            assert.deepEqual(changed.headers.get('cache-control')?.split(/,\s*/).sort(), [
              'max-age=60',
              'public',
            ]);
            assert.deepEqual((await changed.json()).dataBody, { tokens: latest.tokens });
            await reload(next);

            gateway.failPublicReads();
            assert.deepEqual(await reload(failed), baseline);
            gateway.failPublicReads(false);
            await reload(next);

            // Simulate an empty backend installation, without any Admin writes.
            publication = unpublished;
            assert.deepEqual(await reload(empty), baseline);
          });
        }
        assert.deepEqual(gateway.adminReads, []);
        assert.deepEqual(gateway.draftSaves, []);
        assert.deepEqual(gateway.publications, []);
        assert.deepEqual(gateway.restorations, []);
        assert.deepEqual(gateway.rejectedWrites, []);
      },
      ['storefront'],
      startStandalone,
    );
  },
);

test(
  'localized storefront entry keeps approved system-font hero title in the text column',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-narrow-entry-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend, ['storefront']);
    let tokens = {
      ...EARLIER_THEME,
      '--cf-font-display': 'system-ui, sans-serif',
      '--cf-font-serif': 'serif',
    };
    const gateway = await startThemeGateway({
      readOnlyTheme: { draft: () => STORE_DRAFT, publicTheme: () => ({ revision: 1, tokens }) },
    });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront) => {
        for (const display of ['system-ui, sans-serif', 'Georgia, serif']) {
          tokens = { ...tokens, '--cf-font-display': display };
          for (const locale of ['ko', 'en']) {
            for (const [width, height] of [
              [320, 740],
              [375, 812],
              [390, 844],
              [1024, 900],
              [1440, 900],
            ]) {
              await openPage(
                storefront,
                { javaScriptEnabled: false, viewport: { width, height } },
                async (page) => {
                  const url = storefront + (locale === 'ko' ? '/' : '/en');
                  const response = await page.goto(url);
                  await assertStorefrontDocumentTheme(page, response, url, tokens);
                  const title = page.locator(HERO_TITLE);
                  const result = await title.evaluate((heading) => {
                    const section = heading.closest('section');
                    const hero = section.getBoundingClientRect();
                    const media = section.firstElementChild.getBoundingClientRect();
                    const right = media.left > hero.left ? media.left : hero.right;
                    const lines = Array.from(heading.children).flatMap((span) => {
                      const range = document.createRange();
                      range.selectNodeContents(span);
                      return Array.from(range.getClientRects(), ({ left, right, top, bottom }) => ({
                        left,
                        right,
                        top,
                        bottom,
                      }));
                    });

                    return {
                      visible: heading.checkVisibility({
                        opacityProperty: true,
                        visibilityProperty: true,
                      }),
                      font: getComputedStyle(heading).fontFamily,
                      lines,
                      fits: lines.every(
                        (line) =>
                          line.left >= hero.left &&
                          line.right <= right &&
                          line.top >= hero.top &&
                          line.bottom <= Math.min(innerHeight, hero.bottom),
                      ),
                      textColumnRight: right,
                    };
                  });
                  assert.equal(result.font, display);
                  assert.equal(result.visible, true);
                  assert.ok(result.lines.length >= 2);
                  assert.equal(
                    result.fits,
                    true,
                    JSON.stringify({ locale, width, height, display, ...result }),
                  );
                },
              );
            }
          }
        }
      },
      ['storefront'],
      startStandalone,
    );
  },
);

test(
  'admin font preset recovery reconciles mismatched save and lost publication against the storefront',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-theme-preset-recovery-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    await enableTestGates(frontend);

    const { ['--cf-font-sans']: initialSans, ...colors } = EARLIER_THEME;
    const initial = {
      ...colors,
      '--cf-font-sans': initialSans,
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    };
    const selected = {
      ...colors,
      '--cf-font-sans': 'Arial, sans-serif',
      '--cf-font-display': 'system-ui, sans-serif',
    };
    const preview = { ...selected, '--cf-font-serif': '' };
    const gateway = await startThemeGateway({ publishedThemes: [initial] });
    t.after(() => gateway.close());
    const openPage = await openThemeBrowser(t, gateway);

    await withApps(
      t,
      frontend,
      gateway,
      async (storefront, admin) => {
        await openPage(admin, {}, async (page, context) => {
          const save = button(page, '초안 저장');
          const publish = button(page, '테마 게시');
          const reload = button(page, '최신 초안 다시 불러오기');
          const sans = page.getByRole('combobox', { name: '본문 글꼴', exact: true });
          const title = page.getByRole('combobox', { name: '영문 제목 글꼴', exact: true });
          const quote = page.getByRole('combobox', { name: '한글 문구 글꼴', exact: true });
          await openAdminPreview(page, context, admin);
          await assertVersions(page, DRAFT_VERSION, 1);
          await assertDraftFrame(page, initial);
          await readStorefront(openPage, storefront, initial);

          await sans.selectOption('arial');
          await title.selectOption('system-sans');
          await quote.selectOption('default');
          await assertDraftFrame(page, preview);
          assert.equal(await publish.isDisabled(), true);

          const beforeSave = gateway.adminReads.length;
          gateway.reportPreviousDraftOnNextSave();
          const [saveResponse] = await Promise.all([
            page.waitForResponse(
              (response) =>
                response.url() === admin + ADMIN_THEME_PATH &&
                response.request().method() === 'PUT',
            ),
            save.click(),
          ]);
          assert.equal(saveResponse.status(), 200);
          assert.deepEqual((await saveResponse.json()).dataBody.draft, initial);
          assert.deepEqual(saveResponse.request().postDataJSON(), {
            expectedVersion: DRAFT_VERSION,
            colors,
            fontPresets: { '--cf-font-sans': 'arial', '--cf-font-display': 'system-sans' },
          });
          await page
            .getByRole('alert')
            .filter({ hasText: '초안 저장 결과를 확인하지 못했습니다.' })
            .waitFor();
          await assertVersions(page, DRAFT_VERSION, 1);
          await assertDraftFrame(page, preview);
          assert.equal(await sans.inputValue(), 'arial');
          assert.equal(await title.inputValue(), 'system-sans');
          assert.equal(await quote.inputValue(), 'default');
          assert.equal(await save.isDisabled(), true);
          assert.equal(await publish.isDisabled(), true);
          assert.equal(gateway.adminReads.length, beforeSave);
          assert.deepEqual(gateway.publications, []);
          await readStorefront(openPage, storefront, initial);

          const reloadDraft = async () => {
            const [response] = await Promise.all([
              page.waitForResponse(
                (result) =>
                  result.url() === admin + ADMIN_THEME_PATH && result.request().method() === 'GET',
              ),
              reload.click(),
            ]);
            assert.equal(response.status(), 200);
            assert.equal(response.headers()['cache-control'], 'no-store');
            assert.deepEqual((await response.json()).dataBody.draft, selected);
            await exactText(page, '현재 선택과 최신 초안이 같습니다.').waitFor();
            await assertDraftFrame(page, preview);
          };
          await reloadDraft();
          await assertVersions(page, DRAFT_VERSION + 1, 1);
          assert.equal(gateway.adminReads.length, beforeSave + 1);
          await readStorefront(openPage, storefront, initial);

          gateway.failNextPublicationResponse();
          await publish.click();
          await confirmThemeWrite(
            page,
            admin + PUBLICATION_PATH,
            '게시 확인',
            DRAFT_VERSION + 1,
            504,
          );
          await page
            .getByRole('alert')
            .filter({ hasText: '테마 게시 결과를 확인하지 못했습니다.' })
            .waitFor();
          await assertVersions(page, DRAFT_VERSION + 1, 1);
          assert.equal(await publish.isDisabled(), true);
          assert.equal(gateway.adminReads.length, beforeSave + 1);
          await readStorefront(openPage, storefront, selected);

          await reloadDraft();
          await assertVersions(page, DRAFT_VERSION + 2, 2);
          await exactText(page, '저장된 초안이 현재 게시본과 같습니다.').waitFor();
          assert.equal(await publish.isDisabled(), true);
          assert.equal(await exactText(page, '테마를 게시했습니다.').count(), 0);
          assert.equal(gateway.adminReads.length, beforeSave + 2);
          assert.equal(gateway.draftSaves.length, 1);
          assert.equal(gateway.publications.length, 1);
          assert.deepEqual(gateway.rejectedWrites, []);
        });
      },
      ['storefront', 'admin'],
      startStandalone,
    );
  },
);
