import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LINKS_API = '/api/v1/members/me/social-accounts';
export const LOGIN_API = '/api/v1/auth/login';
export const LOGOUT_API = '/api/v1/auth/logout';
const REISSUE_API = '/api/v1/auth/token/reissue';
/** 화면에 나오면 안 되는 서버 문구 */
export const GATEWAY_DETAIL = '화면에 보이면 안 되는 서버 문구';
export const PASSWORD = 'FixturePassword1896';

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

/**
 * 소셜 계정 목록 · 해제 계약(BE #1895)을 흉내 내는 게이트웨이. 해제하면 실제처럼 그 회원의 refresh 는 모두 거절되고,
 * 그 전에 받은 access 는 해제 API 에서만 거절된다 — 목록 같은 일반 API 에서는 로그아웃하거나 만료될 때까지 된다.
 * 시나리오마다 `addMember` 로 회원을 따로 만들어 동시에 돌린다.
 */
export async function startUnlinkGateway() {
  /** 받은 요청 전부. 비밀번호가 해제 · 로그인 본문 밖으로 나갔는지 훑는다 */
  const received = [];
  const problems = [];
  const members = new Map();
  const access = new Map();
  const refresh = new Map();
  /** 해제 전에 받은 access */
  const outdated = new Set();

  function issue(member) {
    const pair = {
      accessToken: randomBytes(24).toString('base64url'),
      refreshToken: randomBytes(24).toString('base64url'),
    };
    access.set(pair.accessToken, member);
    refresh.set(pair.refreshToken, member);
    return pair;
  }

  function forget(tokens, member) {
    for (const [token, owner] of tokens) if (owner === member) tokens.delete(token);
  }

  function revoke(member) {
    for (const [token, owner] of access) if (owner === member) outdated.add(token);
    forget(refresh, member);
  }

  function disconnect(request, response, member, provider, body) {
    assert.deepEqual(Object.keys(body), ['currentPassword']);
    if (member.failure === 'drop') {
      // 처리는 끝났는데 응답이 오지 않는다
      member.providers = member.providers.filter((item) => item !== provider);
      revoke(member);
      return request.socket.destroy();
    }
    if (member.failure) return envelope(response, member.failure[0], null, member.failure[1]);
    if (!member.passwordEnabled) return envelope(response, 409, null, 'AUTH_070');
    if (body.currentPassword !== PASSWORD) return envelope(response, 400, null, 'AUTH_058');
    const sessionsRevoked = member.providers.includes(provider);
    if (sessionsRevoked) {
      member.providers = member.providers.filter((item) => item !== provider);
      revoke(member);
    }
    const { passwordEnabled, providers } = member;
    return envelope(response, 200, { passwordEnabled, providers, sessionsRevoked });
  }

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    const raw = Buffer.concat(chunks).toString();
    const token = headers.authorization?.slice('Bearer '.length);
    const member = access.get(token) ?? null;
    received.push({ method, url, headers: JSON.stringify(headers), body: raw, token });
    try {
      assert.equal(headers.cookie, undefined, 'Gateway received a browser cookie');

      if (method === 'POST' && url === LOGIN_API) {
        const body = JSON.parse(raw);
        const found = members.get(body.email);
        if (!found?.passwordEnabled || body.password !== PASSWORD) {
          return envelope(response, 400, null, 'AUTH_001');
        }
        return envelope(response, 200, issue(found));
      }

      if (method === 'POST' && url === REISSUE_API) {
        const { refreshToken } = JSON.parse(raw);
        const owner = refresh.get(refreshToken);
        if (!owner) return envelope(response, 401, null, 'AUTH_012');
        refresh.delete(refreshToken);
        return envelope(response, 200, issue(owner));
      }

      if (method === 'POST' && url === LOGOUT_API) {
        if (!member) return envelope(response, 401, null, 'AUTH_011');
        access.delete(token);
        refresh.delete(JSON.parse(raw).refreshToken);
        return envelope(response, 200);
      }

      if (method === 'GET' && url === LINKS_API) {
        if (!member) return envelope(response, 401, null, 'AUTH_011');
        const { passwordEnabled, providers } = member;
        return envelope(response, 200, { passwordEnabled, providers });
      }

      const unlink = /^\/api\/v1\/members\/me\/social-accounts\/(kakao|naver)\/disconnection$/.exec(
        url,
      );
      if (method === 'POST' && unlink) {
        if (!member || outdated.has(token)) return envelope(response, 401, null, 'AUTH_011');
        return disconnect(request, response, member, unlink[1], JSON.parse(raw));
      }

      assert.equal(method, 'GET', 'Unexpected fixture mutation');
      return envelope(response, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    } catch (cause) {
      problems.push(method + ' ' + url.split('?')[0] + ' ' + cause.message);
      return envelope(response, 500, null, 'FIXTURE_UNEXPECTED_REQUEST');
    }
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    received,
    /** 계약에 없는 요청 — 시험 끝에 비어 있어야 한다 */
    problems,
    /** `failure`: 해제 요청에 줄 `[status, code]` 또는 'drop'(처리한 뒤 응답 없이 끊기) */
    addMember({ providers, passwordEnabled = true, failure = null }) {
      const email = 'unlink-' + randomBytes(6).toString('hex') + '@example.test';
      const member = { email, providers, passwordEnabled, failure };
      members.set(email, member);
      return member;
    },
    signIn: issue,
    /** 일반 API 에서 아직 통하는 access 인지 */
    accepts: (token) => access.has(token),
    /** access 만 끊는다 — refresh 로 다시 받을 수 있다 */
    expireAccess: (member) => forget(access, member),
    /** 다른 기기에서 해제해 모든 로그인이 끊겼다 */
    unlinkElsewhere(member, provider) {
      member.providers = member.providers.filter((item) => item !== provider);
      revoke(member);
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
