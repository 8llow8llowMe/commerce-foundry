import { once } from 'node:events';
import { createServer } from 'node:http';
import { isDeepStrictEqual } from 'node:util';

const LOOPBACK = '127.0.0.1';
const ADMIN_THEME_PATH = '/api/v1/admin/store/theme';
const HISTORY_PATH = ADMIN_THEME_PATH + '/history';
const RESTORATION_PATH_PATTERN = new RegExp('^' + HISTORY_PATH + '/(\\d+)/restoration$');
const PUBLICATION_PATH = ADMIN_THEME_PATH + '/publication';
const PUBLIC_THEME_PATH = '/api/v1/store/theme';
const PUBLIC_THEME_CACHE_CONTROL = 'max-age=60, public';
const ADMIN_TOKEN =
  'fixture.' +
  Buffer.from(JSON.stringify({ role: 'ADMIN', sub: '42' })).toString('base64url') +
  '.fixture';
const DRAFT_VERSION = 7;

// The backend's contrast-safe color presets and approved font stacks.
const neutral = {
  '--cf-color-bg': '#ffffff',
  '--cf-color-fg': '#1b1b1b',
  '--cf-color-muted': '#f0f0f0',
  '--cf-color-muted-fg': '#505050',
  '--cf-color-border': '#767676',
  '--cf-color-primary': '#252525',
  '--cf-color-primary-fg': '#ffffff',
  '--cf-color-danger': '#a02020',
  '--cf-color-accent': '#e3e3e3',
  '--cf-color-accent-fg': '#1b1b1b',
};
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
const EARLIER_THEME = Object.freeze({
  ...neutral,
  '--cf-font-sans': fontPresets['--cf-font-sans']['system-sans'],
});
// Injected in GET to exercise the browser guard. The real PUT rejects this contrast.
const LOW_CONTRAST_DRAFT = Object.freeze({
  ...neutral,
  '--cf-color-danger': '#77767c',
  '--cf-font-sans': fontPresets['--cf-font-sans'].arial,
});

function snapshot(revision, tokens) {
  return {
    revision,
    tokens,
    publishedBy: '42',
    publishedAt: new Date(Date.UTC(2026, 0, revision)).toISOString(),
  };
}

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

async function startThemeGateway({
  readOnlyTheme,
  publishedThemes = [],
  contrastGuard = false,
  startWithoutDraft = false,
} = {}) {
  const history = publishedThemes.map((tokens, index) => snapshot(index + 1, tokens)).reverse();
  const initialDraft = contrastGuard ? LOW_CONTRAST_DRAFT : (history[0]?.tokens ?? STORE_DRAFT);
  let version = startWithoutDraft ? null : DRAFT_VERSION;
  let draft = startWithoutDraft ? {} : initialDraft;
  let publicReadFails = false;
  let failPublicationResponse = false;
  let reportPreviousDraft = false;
  const adminReads = [];
  const historyReads = [];
  const publicReads = [];
  const draftSaves = [];
  const publications = [];
  const restorations = [];
  const rejectedWrites = [];
  const detail = () => ({
    version,
    draft: readOnlyTheme?.draft() ?? draft,
    publishedRevision: history[0]?.revision ?? null,
    colorPresets: { neutral, navy },
    fontPresets,
  });

  const server = createServer(async (req, res) => {
    const { method, url: path } = req;
    const authorized = req.headers.authorization === 'Bearer ' + ADMIN_TOKEN;
    if (method === 'GET' && path === PUBLIC_THEME_PATH) {
      const anonymous = req.headers.authorization === undefined && req.headers.cookie === undefined;
      const publicTheme = readOnlyTheme?.publicTheme() ??
        history[0] ?? { revision: null, tokens: {} };
      const etag =
        anonymous && !publicReadFails
          ? 'W/"store-theme-' + (publicTheme.revision ?? 'none') + '"'
          : null;
      const ifNoneMatch = req.headers['if-none-match'];
      const status = !anonymous ? 403 : publicReadFails ? 503 : ifNoneMatch === etag ? 304 : 200;
      const tokens = status === 200 ? publicTheme.tokens : null;
      publicReads.push({
        anonymous,
        status,
        tokens,
        etag,
        ...(ifNoneMatch === undefined ? {} : { ifNoneMatch }),
      });
      if (status === 304) {
        res.writeHead(status, { 'cache-control': PUBLIC_THEME_CACHE_CONTROL, etag });
        return res.end();
      }
      if (status === 200) {
        return send(res, status, { tokens }, null, {
          'cache-control': PUBLIC_THEME_CACHE_CONTROL,
          etag,
        });
      }
      return send(res, status, null, 'FIXTURE_READ_FAILED');
    }
    if (method === 'GET' && path === ADMIN_THEME_PATH) {
      adminReads.push({ authorized });
      return authorized ? send(res, 200, detail()) : unauthorized(res);
    }
    const [pathname, query] = path.split('?');
    if (method === 'GET' && pathname === HISTORY_PATH) {
      historyReads.push({ authorized, method, path });
      if (!authorized) return unauthorized(res);
      const params = new URLSearchParams(query);
      const page = Number(params.get('page') ?? 0);
      const size = Number(params.get('size') ?? 20);
      const offset = page * size;
      if (
        !Number.isInteger(page) ||
        page < 0 ||
        !Number.isInteger(size) ||
        size < 1 ||
        size > 100 ||
        offset > 2_147_483_647
      ) {
        return send(res, 400, null, 'STORE_THEME_102');
      }
      return send(res, 200, {
        contents: history.slice(offset, offset + size),
        page,
        size,
        totalElements: history.length,
        totalPages: Math.ceil(history.length / size),
      });
    }
    if (method === 'GET' && path === '/api/v1/admin/onboarding/me') {
      if (!authorized) return unauthorized(res);
      return send(res, 200, {
        tours: [{ guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } }],
      });
    }
    const restoration = RESTORATION_PATH_PATTERN.exec(path);
    const savingDraft =
      (contrastGuard || startWithoutDraft || reportPreviousDraft) &&
      method === 'PUT' &&
      path === ADMIN_THEME_PATH;
    if (
      !readOnlyTheme &&
      (savingDraft || (method === 'POST' && (path === PUBLICATION_PATH || restoration)))
    ) {
      let body;
      try {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        body = JSON.parse(Buffer.concat(chunks).toString());
      } catch {
        body = null;
      }
      const writes = savingDraft ? draftSaves : restoration ? restorations : publications;
      writes.push({ authorized, method, path, body });
      if (!authorized) return unauthorized(res);
      if (savingDraft) {
        if (!body || (body.expectedVersion ?? null) !== version) {
          return send(res, 409, null, 'STORE_THEME_001');
        }
        const colors = [neutral, navy].find((palette) => isDeepStrictEqual(palette, body.colors));
        if (!colors) return send(res, 400, null, 'FIXTURE_UNEXPECTED_DRAFT_SAVE');
        const selectedFonts = Object.entries(body.fontPresets ?? {});
        const resolvedFonts = {};
        for (const [key, id] of selectedFonts) {
          if (!Object.hasOwn(fontPresets, key) || !Object.hasOwn(fontPresets[key], id)) {
            return send(res, 400, null, 'STORE_THEME_003');
          }
          resolvedFonts[key] = fontPresets[key][id];
        }
        const previousDraft = draft;
        const nextDraft = { ...colors, ...resolvedFonts };
        if (!isDeepStrictEqual(draft, nextDraft)) {
          draft = nextDraft;
          version = version === null ? 0 : version + 1;
        }
        if (reportPreviousDraft) {
          reportPreviousDraft = false;
          return send(res, 200, { ...detail(), draft: previousDraft });
        }
        return send(res, 200, detail());
      }
      if (version === null) return send(res, 409, null, 'STORE_THEME_005');
      if (!isDeepStrictEqual(body, { expectedVersion: version })) {
        return send(res, 409, null, 'STORE_THEME_001');
      }
      if (restoration) {
        const revision = Number(restoration[1]);
        const previous = history.find((entry) => entry.revision === revision);
        if (!previous) return send(res, 404, null, 'STORE_THEME_004');
        if (!isDeepStrictEqual(draft, previous.tokens)) {
          draft = previous.tokens;
          version += 1;
        }
      } else if (!isDeepStrictEqual(draft, history[0]?.tokens)) {
        history.unshift(snapshot((history[0]?.revision ?? 0) + 1, draft));
        version += 1;
        if (failPublicationResponse) {
          // The write committed, but the operator receives a gateway timeout.
          failPublicationResponse = false;
          return send(res, 504, null, 'FIXTURE_PUBLICATION_RESPONSE_LOST');
        }
      }
      return send(res, 200, detail());
    }
    if (method !== 'GET' && path.startsWith(ADMIN_THEME_PATH)) {
      rejectedWrites.push({ method, path });
      return send(res, 405, null, readOnlyTheme ? 'FIXTURE_READ_ONLY' : 'FIXTURE_ROUTE_NOT_FOUND');
    }
    return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
  });

  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: 'http://' + LOOPBACK + ':' + server.address().port,
    adminReads,
    historyReads,
    publicReads,
    draftSaves,
    publications,
    restorations,
    rejectedWrites,
    reportPreviousDraftOnNextSave() {
      reportPreviousDraft = true;
    },
    failNextPublicationResponse() {
      failPublicationResponse = true;
    },
    failPublicReads(failing = true) {
      publicReadFails = failing;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}

export {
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
};
