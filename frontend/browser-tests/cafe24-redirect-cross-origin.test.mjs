import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { test } from 'node:test';

import { validateMappings } from '../scripts/cafe24-redirect-validation/validate-mappings.ts';

const { chromium } = createRequire(import.meta.url)('playwright');
const LOOPBACK = '127.0.0.1';
const LEGACY_QUERY = '?utm_source=synthetic&next=%2Fignored&tag=1&tag=2';
const FRAGMENT = '#synthetic-details';

// The destination pages are fixed independently of the approved redirect mappings.
const pages = [
  { locale: 'ko', legacyPath: '/legacy/catalog/101', canonicalPath: '/products/9001' },
  { locale: 'en', legacyPath: '/legacy/en/catalog/101', canonicalPath: '/en/products/9001' },
];

function approvedRedirects(targetOrigin) {
  const fixture = new URL('../scripts/cafe24-redirect-validation/valid.json', import.meta.url);
  const mappings = JSON.parse(readFileSync(fixture, 'utf8'));
  const report = validateMappings(mappings);
  assert.deepEqual(report.issues, []);

  const redirects = new Map(
    mappings.map(({ legacyPath, target }) => {
      const url = new URL(target, targetOrigin);
      assert.equal(url.origin, targetOrigin);
      return [legacyPath, url.href];
    }),
  );
  assert.equal(redirects.size, report.accepted);
  return redirects;
}

async function listen(t, server) {
  const listening = once(server, 'listening');
  server.listen(0, LOOPBACK);
  await listening;
  t.after(() => {
    const closed = server[Symbol.asyncDispose]();
    server.closeAllConnections();
    return closed;
  });
  return `http://${LOOPBACK}:${server.address().port}`;
}

function isFixtureGet(req) {
  return req.method === 'GET' && req.headers.host === `${LOOPBACK}:${req.socket.localPort}`;
}

for (const { locale, legacyPath, canonicalPath } of pages) {
  test(`Chromium follows one cross-origin 301 to the ${locale} canonical page`, async (t) => {
    const executablePath = process.env.CHROMIUM_EXECUTABLE;
    assert.ok(executablePath, 'Set CHROMIUM_EXECUTABLE to a local Chromium executable');

    const requests = [];
    const targetOrigin = await listen(
      t,
      createServer((req, res) => {
        requests.push({ server: 'target', method: req.method, url: req.url });
        const page = pages.find(({ canonicalPath }) => canonicalPath === req.url);
        if (!isFixtureGet(req) || !page) {
          res.writeHead(404).end();
          return;
        }

        const canonical = targetOrigin + page.canonicalPath;
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }).end(`<!doctype html>
<html lang="${page.locale}">
<head>
  <title>Synthetic product</title>
  <link rel="canonical" href="${canonical}">
  <link rel="icon" href="data:,">
</head>
<body><h1 id="synthetic-details">Synthetic product</h1></body>
</html>`);
      }),
    );

    const redirects = approvedRedirects(targetOrigin);
    const legacyOrigin = await listen(
      t,
      createServer((req, res) => {
        requests.push({ server: 'legacy', method: req.method, url: req.url });
        const path = req.url?.split('?', 1)[0];
        const location = redirects.get(path);
        if (!isFixtureGet(req) || !location) {
          res.writeHead(404).end();
          return;
        }
        res.writeHead(301, { Location: location }).end();
      }),
    );
    assert.notEqual(legacyOrigin, targetOrigin);

    const denyProxy = createServer((_req, res) => res.writeHead(403).end());
    denyProxy.on('connect', (_req, socket) => socket.destroy());
    const proxyOrigin = await listen(t, denyProxy);

    const browser = await chromium.launch({
      executablePath,
      // Enforce the allowlist at browser level, including requests after a redirect.
      proxy: {
        server: proxyOrigin,
        bypass: `<-loopback>,${new URL(legacyOrigin).host},${new URL(targetOrigin).host}`,
      },
      timeout: 15_000,
    });
    try {
      const context = await browser.newContext({
        javaScriptEnabled: false,
        serviceWorkers: 'block',
      });
      const page = await context.newPage();
      page.setDefaultTimeout(10_000);

      const legacyRequestTarget = legacyPath + LEGACY_QUERY;
      const canonical = targetOrigin + canonicalPath;
      const destination = await page.goto(legacyOrigin + legacyRequestTarget + FRAGMENT);
      assert.ok(destination);
      assert.equal(destination.status(), 200);
      const firstRequest = destination.request().redirectedFrom();
      assert.ok(firstRequest);
      assert.equal(firstRequest.redirectedFrom(), null);

      const firstResponse = await firstRequest.response();
      assert.ok(firstResponse);
      assert.equal(firstResponse.status(), 301);
      assert.equal(await firstResponse.headerValue('location'), canonical);

      assert.equal(await page.locator('html').getAttribute('lang'), locale);
      assert.equal(await page.locator('link[rel="canonical"]').getAttribute('href'), canonical);
      assert.equal(page.url(), canonical + FRAGMENT);
      assert.deepEqual(requests, [
        { server: 'legacy', method: 'GET', url: legacyRequestTarget },
        { server: 'target', method: 'GET', url: canonicalPath },
      ]);
    } finally {
      await browser.close();
    }
  });
}
