import { expect, it } from 'vitest';
import { memberIdOfAccessToken } from './access-token';

const token = (claims: unknown) =>
  `header.${Buffer.from(JSON.stringify(claims)).toString('base64url')}.signature`;

it('payload 의 sub 를 글자 그대로 읽는다', () => {
  expect(memberIdOfAccessToken(token({ sub: '9007199254740993', name: '시험 회원' }))).toBe(
    '9007199254740993',
  );
});

it.each([
  ['없음', null],
  ['JWT 가 아님', 'opaque-token'],
  ['깨진 payload', 'header.%%%.signature'],
  ['null payload', token(null)],
  ['sub 없음', token({ role: 'CUSTOMER' })],
  ['숫자 sub', token({ sub: 1935 })],
  ['숫자가 아닌 글자', token({ sub: '1935 ' })],
])('읽을 수 없으면 null 이다 (%s)', (_case, value) => {
  expect(memberIdOfAccessToken(value)).toBeNull();
});
