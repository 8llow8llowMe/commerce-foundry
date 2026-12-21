// Build the storefront in frontend/, then run:
// node --test browser-tests/withdrawal-eligibility-refresh.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createServer as createPortProbe } from 'node:net';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const PREVIEW = '/api/v1/members/me/withdrawal';
const REISSUE = '/api/v1/auth/token/reissue';

function envelope(response, status, dataBody = null, resultCode = null) {
  response.writeHead(status, { 'content-type': 'application/json' });
  response.end(
    JSON.stringify({
      dataHeader: { success: status === 200, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    }),
  );
}

test('a standalone storefront refreshes once and returns the uncached eligibility response', async (t) => {
  const dataBody = { withdrawable: true, blockers: [], socialProviders: [] };
  const calls = [];
  const gateway = createServer(async (request, response) => {
    const { url, method, headers } = request;
    if (url === PREVIEW && method === 'GET') {
      if (headers.cookie) return envelope(response, 400, null, 'FIXTURE_COOKIE_FORWARDING');
      if (headers.authorization === 'Bearer fixture-expired') {
        calls.push('preview-unauthorized');
        return envelope(response, 401, null, 'SECURITY_001');
      }
      if (headers.authorization === 'Bearer fixture-renewed') {
        calls.push('preview-renewed');
        return envelope(response, 200, dataBody);
      }
    }
    if (url === REISSUE && method === 'POST') {
      const chunks = [];
      for await (const chunk of request) chunks.push(chunk);
      const payload = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      if (payload.refreshToken === 'fixture-refresh') {
        calls.push('reissue');
        return envelope(response, 200, {
          accessToken: 'fixture-renewed',
          refreshToken: 'fixture-rotated',
        });
      }
    }
    return envelope(response, 404, null, 'FIXTURE_NOT_FOUND');
  });
  gateway.listen(0, '127.0.0.1');
  await once(gateway, 'listening');
  t.after(async () => {
    gateway.closeAllConnections();
    await gateway[Symbol.asyncDispose]();
  });

  const next = join(import.meta.dirname, '../apps/storefront/.next');
  const runtime = await mkdtemp(join(next, 'withdrawal-refresh-'));
  let child;
  let closed;
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true });
    }
  });
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });

  const probe = createPortProbe();
  probe.listen(0, 'localhost');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));

  child = spawn(process.execPath, ['server.js'], {
    cwd: join(runtime, 'apps/storefront'),
    env: {
      PATH: process.env.PATH,
      NODE_ENV: 'production',
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      GATEWAY_URL: 'http://127.0.0.1:' + gateway.address().port,
      HOSTNAME: 'localhost',
      PORT: String(port),
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  closed = once(child, 'close');
  void closed.catch(() => {});
  child.stderr.resume();
  const ready = Promise.withResolvers();
  child.stdout.on('data', (chunk) => {
    if (chunk.toString().includes('Ready in')) ready.resolve();
  });
  child.once('error', ready.reject);
  child.once('exit', (code) =>
    ready.reject(new Error('Storefront exited before startup: ' + code)),
  );
  await Promise.race([
    ready.promise,
    delay(15_000, null, { ref: false }).then(() => assert.fail('Storefront startup timed out')),
  ]);

  // The two GETs must finish even when Next's production fetch instrumentation is enabled.
  const response = await fetch('http://localhost:' + port + PREVIEW + '?memberId=fixture-ignored', {
    headers: { cookie: 'cf_at=fixture-expired; cf_rt=fixture-refresh' },
    signal: AbortSignal.timeout(8000),
  });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('cache-control'), 'private, no-store');
  const cookies = response.headers.getSetCookie();
  assert.equal(cookies.length, 2);
  assert.ok(cookies.some((cookie) => /^cf_at=fixture-renewed;.*HttpOnly/.test(cookie)));
  assert.ok(cookies.some((cookie) => /^cf_rt=fixture-rotated;.*HttpOnly/.test(cookie)));
  assert.deepEqual(await response.json(), {
    dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody,
  });
  assert.deepEqual(calls, ['preview-unauthorized', 'reissue', 'preview-renewed']);
});
