import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const PROFILE_API = '/api/v1/members/me';
export const LINKS_API = PROFILE_API + '/social-accounts';
export const EMAIL_LOGIN_API = '/api/v1/auth/login';
export const LOGOUT_API = '/api/v1/auth/logout';
export const PROVIDER_ORIGIN = 'https://oauth-provider.test';
export const GATEWAY_DETAIL = 'Synthetic upstream detail for the fixture';
export const CUSTOMER = {
  memberId: '35601',
  name: 'Continuity fixture member',
  email: 'continuity@example.test',
  phone: null,
  marketingAgreed: false,
};
export const PASSWORD = 'FixturePassword356';

const OTHER_MEMBER = {
  ...CUSTOMER,
  memberId: '35602',
  name: 'Other fixture member',
  email: 'other-continuity@example.test',
};
const members = new Map([CUSTOMER, OTHER_MEMBER].map((member) => [member.memberId, member]));
const providers = ['kakao', 'naver'];
const generateProof = () => randomBytes(32).toString('base64url');
const identityKey = (provider, subject) => provider + '/' + subject;

function envelope(response, status, dataBody = null, resultCode = null) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  response.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode,
        resultMessage: resultCode ? GATEWAY_DETAIL : null,
        fieldErrors: null,
      },
      dataBody,
    }),
  );
}

async function readBody(request, fields) {
  const chunks = [];
  for await (const chunk of request) chunks.push(chunk);
  const body = JSON.parse(Buffer.concat(chunks).toString());
  assert.ok(
    body && Object.keys(body).sort().join(',') === fields.toSorted().join(','),
    'Unexpected fixture request fields',
  );
  return body;
}

export async function startSocialConnectionGateway() {
  const calls = [];
  const problems = [];
  const sessions = new Map();
  const grants = new Map();
  const owners = new Map();
  const linkedProviders = (member) =>
    providers.filter((provider) =>
      ['customer', 'other'].some(
        (subject) => owners.get(identityKey(provider, subject)) === member,
      ),
    );

  function resetOwners() {
    owners.clear();
    for (const provider of providers)
      owners.set(identityKey(provider, 'other'), OTHER_MEMBER.memberId);
  }
  resetOwners();

  function issueSession(member) {
    const accessToken = generateProof();
    const refreshToken = generateProof();
    sessions.set(accessToken, { member, refreshToken });
    return { accessToken, refreshToken };
  }

  function issueGrant(provider, purpose, member) {
    const state = generateProof();
    const verifier = generateProof();
    const authorize = new URL('/' + provider + '/authorize', PROVIDER_ORIGIN);
    authorize.searchParams.set('state', state);
    grants.set(state, { provider, purpose, member, verifier, codes: new Map() });
    return { authorizeUrl: authorize.href, state, verifier };
  }

  function validateGrant(body, provider, purpose, member) {
    const grant = grants.get(body.state);
    const subject = grant?.codes.get(body.code);
    if (
      !subject ||
      grant.provider !== provider ||
      grant.purpose !== purpose ||
      grant.member !== member ||
      grant.verifier !== body.verifier
    ) {
      return null;
    }
    grants.delete(body.state);
    return subject;
  }

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    try {
      assert.ok(
        headers.authorization === undefined || headers.authorization.startsWith('Bearer '),
        'Gateway authorization must use Bearer',
      );
      const access = headers.authorization?.slice('Bearer '.length);
      const session = sessions.get(access);
      const member = session?.member ?? null;
      const record = (kind, status, provider = null) =>
        calls.push({ kind, status, provider, member });
      assert.equal(headers.cookie === undefined, true, 'Gateway received a browser cookie');

      if (method === 'POST' && url === EMAIL_LOGIN_API) {
        const body = await readBody(request, ['email', 'password']);
        assert.ok(body.email === CUSTOMER.email && body.password === PASSWORD);
        assert.equal(headers.authorization === undefined, true);
        record('email-login', 200);
        return envelope(response, 200, issueSession(CUSTOMER.memberId));
      }

      if (method === 'POST' && url === LOGOUT_API) {
        const { refreshToken } = await readBody(request, ['refreshToken']);
        assert.ok(session && session.refreshToken === refreshToken, 'Logout had no active session');
        record('logout', 200);
        sessions.delete(access);
        return envelope(response, 200);
      }

      if (method === 'GET' && (url === PROFILE_API || url === LINKS_API)) {
        const profile = url === PROFILE_API;
        const account = members.get(member);
        const status = account ? 200 : 401;
        record(profile ? 'profile' : 'providers', status);
        if (!account) return envelope(response, status, null, 'SECURITY_001');
        return envelope(
          response,
          status,
          profile ? account : { passwordEnabled: true, providers: linkedProviders(member) },
        );
      }

      const link =
        /^\/api\/v1\/members\/me\/social-accounts\/(kakao|naver)(\/authorize-url)?$/.exec(url);
      if (link && method === 'POST') {
        const [, provider, authorizing] = link;
        if (!member) return envelope(response, 401, null, 'SECURITY_001');
        if (authorizing) {
          const { currentPassword } = await readBody(request, ['currentPassword']);
          assert.ok(currentPassword === PASSWORD, 'Fixture password recheck did not receive input');
          record('link-authorize', 200, provider);
          return envelope(response, 200, issueGrant(provider, 'link', member));
        }
        const body = await readBody(request, ['code', 'state', 'verifier']);
        const subject = validateGrant(body, provider, 'link', member);
        if (!subject) {
          record('link', 400, provider);
          return envelope(response, 400, null, 'AUTH_052');
        }
        const key = identityKey(provider, subject);
        const owner = owners.get(key);
        if ((owner && owner !== member) || (!owner && linkedProviders(member).includes(provider))) {
          record('link', 409, provider);
          return envelope(response, 409, null, 'AUTH_057');
        }
        owners.set(key, member);
        record('link', 200, provider);
        return envelope(response, 200, {
          passwordEnabled: true,
          providers: linkedProviders(member),
        });
      }

      const oauth = /^\/api\/v1\/auth\/oauth\/(kakao|naver)\/(authorize-url|login)$/.exec(url);
      if (oauth) {
        const [, provider, action] = oauth;
        assert.equal(headers.authorization === undefined, true, 'Guest OAuth sent authorization');
        if (action === 'authorize-url' && method === 'GET') {
          record('login-authorize', 200, provider);
          return envelope(response, 200, issueGrant(provider, 'login', null));
        }
        assert.ok(action === 'login' && method === 'POST', 'Unexpected fixture OAuth method');
        const body = await readBody(request, ['code', 'state', 'verifier']);
        const subject = validateGrant(body, provider, 'login', null);
        if (!subject) {
          record('login', 400, provider);
          return envelope(response, 400, null, 'AUTH_052');
        }
        if (subject === 'unavailable') {
          record('login', 503, provider);
          return envelope(response, 503, null, 'FIXTURE_UPSTREAM_FAILURE');
        }
        const owner = owners.get(identityKey(provider, subject));
        if (!owner) {
          record('login', 409, provider);
          return envelope(response, 409, null, 'AUTH_002');
        }
        record('login', 200, provider);
        return envelope(response, 200, issueSession(owner));
      }

      // The storefront shell also makes public read requests for optional content.
      assert.equal(method, 'GET', 'Unexpected fixture mutation');
      return envelope(response, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    } catch {
      problems.push('Unexpected gateway contract for ' + method + ' ' + url.split('?')[0]);
      return envelope(response, 500, null, 'FIXTURE_UNEXPECTED_REQUEST');
    }
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    calls,
    reset() {
      calls.length = 0;
      sessions.clear();
      grants.clear();
      resetOwners();
    },
    providerCallbacks(authorize, storefrontOrigin) {
      assert.ok(authorize.origin === PROVIDER_ORIGIN);
      assert.ok(
        [...authorize.searchParams.keys()].join(',') === 'state',
        'Unexpected provider URL fields',
      );
      const state = authorize.searchParams.get('state');
      const grant = grants.get(state);
      assert.ok(grant && authorize.pathname === '/' + grant.provider + '/authorize');
      const callback = new URL('/login/oauth/' + grant.provider, storefrontOrigin);
      callback.searchParams.set('state', state);
      const callbacks = {};
      const subjects =
        grant.purpose === 'login' ? ['customer', 'other', 'unavailable'] : ['customer', 'other'];
      for (const subject of subjects) {
        const code = generateProof();
        grant.codes.set(code, subject);
        callback.searchParams.set('code', code);
        callbacks[subject] = callback.href;
      }
      callback.searchParams.delete('code');
      callback.searchParams.set('error', 'access_denied');
      callbacks.cancel = callback.href;
      return callbacks;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, []);
    },
  };
}
