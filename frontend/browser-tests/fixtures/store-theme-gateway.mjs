import { once } from 'node:events';
import { createServer } from 'node:http';
import { isDeepStrictEqual } from 'node:util';

const LOOPBACK = '127.0.0.1';
const ADMIN_THEME_PATH = '/api/v1/admin/store/theme';
const PUBLICATION_PATH = ADMIN_THEME_PATH + '/publication';
const PUBLIC_THEME_PATH = '/api/v1/store/theme';
const ADMIN_TOKEN =
  'fixture.' +
  Buffer.from(JSON.stringify({ role: 'ADMIN', sub: '42' })).toString('base64url') +
  '.fixture';
const DRAFT_VERSION = 7;

// The backend's contrast-safe navy preset and allowed Arial stack.
const navy = {
  '--cf-color-bg': '#f8fafc',
  '--cf-color-fg': '#182438',
  '--cf-color-muted': '#eaf0f6',
  '--cf-color-muted-fg': '#405168',
  '--cf-color-border': '#65778e',
  '--cf-color-primary': '#173859',
  '--cf-color-primary-fg': '#ffffff',
  '--cf-color-danger': '#9c2339',
  '--cf-color-accent': '#dce9ff',
  '--cf-color-accent-fg': '#182438',
};
const fontPresets = {
  '--cf-font-sans': { 'system-sans': 'system-ui, sans-serif', arial: 'Arial, sans-serif' },
  '--cf-font-display': { georgia: 'Georgia, serif', 'system-sans': 'system-ui, sans-serif' },
  '--cf-font-serif': { 'system-serif': 'serif', georgia: 'Georgia, serif' },
};
const STORE_DRAFT = Object.freeze({
  ...navy,
  '--cf-font-sans': fontPresets['--cf-font-sans'].arial,
});

function send(res, status, dataBody = null, resultCode = null, headers = {}) {
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...headers,
  });
  res.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    }),
  );
}

function unauthorized(res) {
  return send(res, 401, null, 'SECURITY_001', { 'www-authenticate': 'Bearer' });
}

async function startThemeGateway({ readOnlyTheme } = {}) {
  let version = DRAFT_VERSION;
  let publishedRevision = null;
  let publishedTokens = {};
  let publicReadFails = false;
  const adminReads = [];
  const publicReads = [];
  const publications = [];
  const rejectedWrites = [];
  const detail = () => ({
    version,
    draft: readOnlyTheme?.draft() ?? STORE_DRAFT,
    publishedRevision,
    colorPresets: { navy },
    fontPresets,
  });

  const server = createServer(async (req, res) => {
    const authorized = req.headers.authorization === 'Bearer ' + ADMIN_TOKEN;
    if (req.method === 'GET' && req.url === PUBLIC_THEME_PATH) {
      const anonymous = req.headers.authorization === undefined && req.headers.cookie === undefined;
      const status = !anonymous ? 403 : publicReadFails ? 503 : 200;
      const publicTheme = readOnlyTheme?.publicTheme() ?? {
        revision: publishedRevision,
        tokens: publishedTokens,
      };
      const tokens = status === 200 ? publicTheme.tokens : null;
      publicReads.push({ anonymous, status, tokens });
      return status === 200
        ? send(res, status, { tokens }, null, {
            'cache-control': 'public, max-age=60',
            etag: 'W/"store-theme-' + (publicTheme.revision ?? 'none') + '"',
          })
        : send(res, status, null, 'FIXTURE_READ_FAILED');
    }
    if (req.method === 'GET' && req.url === ADMIN_THEME_PATH) {
      adminReads.push({ authorized });
      return authorized ? send(res, 200, detail()) : unauthorized(res);
    }
    if (req.method === 'GET' && req.url === '/api/v1/admin/onboarding/me') {
      if (!authorized) return unauthorized(res);
      return send(res, 200, {
        tours: [{ guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } }],
      });
    }
    if (readOnlyTheme && req.method !== 'GET' && req.url.startsWith(ADMIN_THEME_PATH)) {
      rejectedWrites.push({ method: req.method, path: req.url });
      return send(res, 405, null, 'FIXTURE_READ_ONLY');
    }
    if (req.method === 'POST' && req.url === PUBLICATION_PATH) {
      let body;
      try {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        body = JSON.parse(Buffer.concat(chunks).toString());
      } catch {
        body = null;
      }
      publications.push({ authorized, body });
      if (!authorized) return unauthorized(res);
      if (!isDeepStrictEqual(body, { expectedVersion: version })) {
        return send(res, 409, null, 'STORE_THEME_001');
      }
      if (publishedRevision === null) {
        publishedTokens = { ...STORE_DRAFT };
        publishedRevision = 1;
        version += 1;
      }
      return send(res, 200, detail());
    }
    return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
  });

  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: 'http://' + LOOPBACK + ':' + server.address().port,
    adminReads,
    publicReads,
    publications,
    rejectedWrites,
    failPublicReads() {
      publicReadFails = true;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}

export { ADMIN_TOKEN, DRAFT_VERSION, LOOPBACK, PUBLICATION_PATH, STORE_DRAFT, startThemeGateway };
