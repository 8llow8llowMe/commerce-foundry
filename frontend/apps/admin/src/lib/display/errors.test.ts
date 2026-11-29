import { ApiError, type ApiErrorKind, type FieldErrorItem } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { SAVE_FAILED, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import {
  BUSY,
  CHECK_FIELDS,
  DELETE_FAILED,
  ITEM_NOT_ALLOWED,
  LEGACY_LOOK_TOGGLE,
  MEDIA_STORAGE_UNAVAILABLE,
  ORDER_CHANGED_NOTICE,
  orderFailure,
  PREVIEW_CHECK_INPUT,
  previewCooldownSec,
  PREVIEW_FAILED,
  PREVIEW_FORBIDDEN,
  previewFailure,
  PREVIEW_MEDIA_STORAGE,
  PREVIEW_MEDIA_URL,
  PREVIEW_TITLE_MAX,
  PRODUCT_MISSING,
  rowFailure,
  SESSION_EXPIRED_ON_PREVIEW,
  saveFailure,
  SECTION_GONE_NOTICE,
  SECTION_LIMIT,
  TOGGLE_FAILED,
  UNKNOWN_OUTCOME_NOTICE,
} from './errors';
import {
  LINK_RULE,
  lookCountMessage,
  LOOK_DUPLICATED,
  LOOK_MISSING,
  MEDIA_URL_NOT_STORAGE,
  MEDIA_URL_REQUIRED,
  mediaCountMessage,
  PERIOD_ORDER,
  productCountMessage,
  SINGLE_LINE_ONLY,
  TOO_LONG,
  VIDEO_URL_REQUIRED,
} from './form';

const apiError = (
  kind: ApiErrorKind,
  status: number | null,
  code: string | null,
  message: string | null = null,
  fieldErrors: FieldErrorItem[] = [],
) => new ApiError(kind, status, code, message, fieldErrors);

const pick = { type: 'PRODUCT_PICK' as const, mediaCount: 0 };
const hero = { type: 'HERO' as const, mediaCount: 2 };

describe('saveFailure', () => {
  it('401 은 폼을 지키고 다시 로그인을 안내한다, 403 은 권한 안내다', () => {
    expect(saveFailure(apiError('unauthorized', 401, 'SECURITY_002'), pick)).toEqual({
      kind: 'errors',
      errors: { form: [SESSION_EXPIRED_ON_SAVE] },
    });
    expect(saveFailure(apiError('forbidden', 403, 'SECURITY_005'), pick)).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });

  it('섹션 없음(404) · 결과 모름(502 · 504)은 목록을 다시 읽는다', () => {
    expect(saveFailure(apiError('notFound', 404, 'PRODUCT_046'), pick)).toEqual({
      kind: 'reload',
      notice: SECTION_GONE_NOTICE,
    });
    expect(saveFailure(apiError('unknownOutcome', 504, null), pick)).toEqual({
      kind: 'reload',
      notice: UNKNOWN_OUTCOME_NOTICE,
    });
  });

  it('400 fieldErrors 는 해당 칸에 업무 문구로 붙인다(서버 원문을 보이지 않는다)', () => {
    const failure = saveFailure(
      apiError('validation', 400, 'PRODUCT_141', 'title 은 200자 이하여야 합니다.', [
        { code: 'PRODUCT_141', field: 'title', message: 'title 은 200자 이하여야 합니다.' },
        { code: 'PRODUCT_164', field: 'linkLabel', message: '문구에는 제어 문자를…' },
        { code: 'PRODUCT_154', field: 'items[1].media.altText', message: 'altText 는…' },
        { code: 'PRODUCT_165', field: 'periodInRange', message: 'startAt · endAt 은…' },
        { code: 'PRODUCT_146', field: 'visible', message: 'visible 은 필수입니다.' },
      ]),
      hero,
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: {
        title: [TOO_LONG.title],
        linkLabel: [SINGLE_LINE_ONLY],
        'media.1.altText': [TOO_LONG.altText],
        period: [expect.stringContaining('0001년')],
        form: [CHECK_FIELDS],
      },
    });
  });

  it('칸 오류만 있으면 요약 문구를 폼 전체 자리에 둔다, 상품 아이템 오류는 상품 칸이다', () => {
    const failure = saveFailure(
      apiError('validation', 400, 'PRODUCT_155', null, [
        { code: 'PRODUCT_155', field: 'items[0].productId', message: 'productId 는 양수여야…' },
      ]),
      pick,
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: { products: [CHECK_FIELDS], form: [CHECK_FIELDS] },
    });
  });

  it('섹션 규칙 오류는 칸 · 폼 전체에 업무 문구로', () => {
    const errorsFor = (code: string, context: typeof pick | typeof hero = pick) => {
      const failure = saveFailure(apiError('server', 400, code, '서버 원문'), context);
      return failure.kind === 'errors' ? failure.errors : null;
    };
    expect(errorsFor('PRODUCT_047')).toEqual({ form: [ITEM_NOT_ALLOWED] });
    expect(errorsFor('PRODUCT_048')).toEqual({
      products: [productCountMessage('PRODUCT_PICK')],
      form: [CHECK_FIELDS],
    });
    expect(errorsFor('PRODUCT_048', hero)?.media).toEqual([mediaCountMessage('HERO')]);
    expect(errorsFor('PRODUCT_050')).toEqual({ products: [PRODUCT_MISSING], form: [CHECK_FIELDS] });
    expect(errorsFor('PRODUCT_051')).toEqual({ period: [PERIOD_ORDER], form: [CHECK_FIELDS] });
    expect(errorsFor('PRODUCT_052')).toEqual({ linkUrl: [LINK_RULE], form: [CHECK_FIELDS] });
    // 히어로도 주소로 넣으므로(#71) 054 는 넣은 주소가 저장소 밖이라는 뜻이다
    expect(errorsFor('PRODUCT_054', hero)).toEqual({
      media: [MEDIA_URL_NOT_STORAGE],
      form: [CHECK_FIELDS],
    });
  });

  it('룩(룩 참조, BE #372): 048 은 룩 수 범위, DISPLAY_001 · 002 는 룩 칸, 아이템 칸 오류도 룩 칸에 붙는다', () => {
    const look = { type: 'LOOK' as const, mediaCount: 0 };
    const errorsFor = (code: string, status = 400) => {
      const failure = saveFailure(apiError('server', status, code, '서버 원문'), look);
      return failure.kind === 'errors' ? failure.errors : null;
    };
    expect(errorsFor('PRODUCT_048')).toEqual({
      looks: [lookCountMessage('LOOK')],
      form: [CHECK_FIELDS],
    });
    expect(errorsFor('DISPLAY_001')).toEqual({ looks: [LOOK_MISSING], form: [CHECK_FIELDS] });
    expect(errorsFor('DISPLAY_002')).toEqual({ looks: [LOOK_DUPLICATED], form: [CHECK_FIELDS] });
    const field = saveFailure(
      apiError('validation', 400, null, null, [
        { field: 'items[0].lookShapeValid', code: 'DISPLAY_102', message: '원문' },
      ]),
      look,
    );
    expect(field).toEqual({
      kind: 'errors',
      errors: { looks: [CHECK_FIELDS], form: [CHECK_FIELDS] },
    });
  });

  it('미디어 주소 칸 오류는 그 미디어의 주소 칸에 업무 문구로 붙는다', () => {
    const failure = saveFailure(
      apiError('validation', 400, null, null, [
        { field: 'items[1].media.pcUrl', code: 'PRODUCT_152', message: 'pcUrl 은 필수입니다.' },
        { field: 'items[0].media.pcUrl', code: 'PRODUCT_153', message: '원문' },
        { field: 'items[2].productId', code: 'PRODUCT_155', message: '원문' },
      ]),
      hero,
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: {
        'media.1.url': [MEDIA_URL_REQUIRED],
        'media.0.url': [TOO_LONG.mediaUrl],
        products: [CHECK_FIELDS],
        form: [CHECK_FIELDS],
      },
    });
  });

  it('영상 줄의 주소 칸 오류(152 · 153)는 영상 문구이고, 같은 코드라도 이미지 줄은 이미지 문구다(#71)', () => {
    const failure = saveFailure(
      apiError('validation', 400, null, null, [
        { field: 'items[0].media.pcUrl', code: 'PRODUCT_152', message: '원문' },
        { field: 'items[1].media.pcUrl', code: 'PRODUCT_153', message: '원문' },
        { field: 'items[2].media.pcUrl', code: 'PRODUCT_152', message: '원문' },
        { field: 'items[2].media.pcPosterUrl', code: 'PRODUCT_153', message: '원문' },
      ]),
      { type: 'HERO', mediaCount: 3, videoIndexes: [0, 1] },
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: {
        'media.0.url': [VIDEO_URL_REQUIRED],
        'media.1.url': [TOO_LONG.videoUrl],
        'media.2.url': [MEDIA_URL_REQUIRED],
        'media.2.posterUrl': [TOO_LONG.posterUrl],
        form: [CHECK_FIELDS],
      },
    });
    expect(VIDEO_URL_REQUIRED).not.toContain('이미지');
    expect(TOO_LONG.videoUrl).not.toContain('이미지');
  });

  it('054(저장소 밖 주소)는 영상 줄이 있어도 이미지 · 영상 중립 문구다(#71)', () => {
    const failure = saveFailure(apiError('server', 400, 'PRODUCT_054', '서버 원문'), {
      type: 'HERO',
      mediaCount: 1,
      videoIndexes: [0],
    });
    expect(failure).toEqual({
      kind: 'errors',
      errors: { media: [MEDIA_URL_NOT_STORAGE], form: [CHECK_FIELDS] },
    });
    expect(MEDIA_URL_NOT_STORAGE).toContain('이미지 · 영상');
    expect(MEDIA_URL_NOT_STORAGE).not.toContain('이미지 저장소');
  });

  it('모바일 주소 · 설명 칸 오류는 그 미디어의 칸에 붙는다(#71)', () => {
    const failure = saveFailure(
      apiError('validation', 400, null, null, [
        { field: 'items[0].media.mobileUrl', code: 'PRODUCT_153', message: '원문' },
        { field: 'items[1].caption', code: 'PRODUCT_156', message: '원문' },
      ]),
      hero,
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: {
        'media.0.mobileUrl': [TOO_LONG.mediaUrl],
        'media.1.caption': [TOO_LONG.caption],
        form: [CHECK_FIELDS],
      },
    });
  });

  it('영상 대표 사진 주소 칸 오류는 그 영상의 대표 사진 칸에 붙는다(#71)', () => {
    const failure = saveFailure(
      apiError('validation', 400, null, null, [
        { field: 'items[1].media.pcPosterUrl', code: 'PRODUCT_153', message: '원문' },
      ]),
      hero,
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: { 'media.1.posterUrl': [TOO_LONG.posterUrl], form: [CHECK_FIELDS] },
    });
  });

  it('409 섹션 상한 · 잠금 대기, 503 저장소 미설정은 폼 전체 문구다', () => {
    const formOf = (error: ApiError) => {
      const failure = saveFailure(error, hero);
      return failure.kind === 'errors' ? failure.errors.form : null;
    };
    expect(formOf(apiError('conflict', 409, 'PRODUCT_056'))).toEqual([SECTION_LIMIT]);
    expect(formOf(apiError('conflict', 409, 'PRODUCT_058'))).toEqual([BUSY]);
    expect(formOf(apiError('unavailable', 503, 'PRODUCT_055'))).toEqual([
      MEDIA_STORAGE_UNAVAILABLE,
    ]);
  });

  it('요청 제한은 기본 안내, 그 밖 · 연결 실패는 일반 저장 실패 문구다', () => {
    const formOf = (error: unknown) => {
      const failure = saveFailure(error, pick);
      return failure.kind === 'errors' ? failure.errors.form : null;
    };
    expect(formOf(apiError('rateLimited', 429, 'GATEWAY_006'))?.[0]).toContain('요청이 너무');
    expect(formOf(apiError('server', 500, 'PRODUCT_999', '내부 원문'))).toEqual([SAVE_FAILED]);
    expect(formOf(apiError('network', null, null))).toEqual([SAVE_FAILED]);
    expect(formOf(new Error('x'))).toEqual([SAVE_FAILED]);
  });
});

describe('rowFailure', () => {
  it('401 · 403 은 권한 상태(읽기처럼 로그인 화면으로), 섹션 없음 · 결과 모름은 다시 읽는다', () => {
    expect(rowFailure(apiError('unauthorized', 401, null), DELETE_FAILED)).toEqual({
      kind: 'access',
      denied: 'unauthorized',
    });
    expect(rowFailure(apiError('notFound', 404, 'PRODUCT_046'), DELETE_FAILED)).toEqual({
      kind: 'reload',
      notice: SECTION_GONE_NOTICE,
    });
    expect(rowFailure(apiError('unknownOutcome', 502, null), DELETE_FAILED).kind).toBe('reload');
  });

  it('노출 바꾸기의 047 은 이관 전 룩이라 수정 화면에서 룩을 고르라고 안내한다', () => {
    expect(rowFailure(apiError('server', 400, 'PRODUCT_047'), TOGGLE_FAILED)).toEqual({
      kind: 'message',
      message: LEGACY_LOOK_TOGGLE,
    });
  });

  it('잠금 대기 · 저장소 미설정은 그 문구, 나머지는 넘겨받은 문구다', () => {
    expect(rowFailure(apiError('conflict', 409, 'PRODUCT_058'), DELETE_FAILED)).toEqual({
      kind: 'message',
      message: BUSY,
    });
    expect(rowFailure(apiError('unavailable', 503, 'PRODUCT_055'), 'x')).toEqual({
      kind: 'message',
      message: MEDIA_STORAGE_UNAVAILABLE,
    });
    expect(rowFailure(apiError('server', 400, 'PRODUCT_052'), 'x')).toEqual({
      kind: 'message',
      message: 'x',
    });
  });
});

describe('orderFailure', () => {
  it('401 은 바꾼 순서를 지키고 다시 로그인을 안내한다', () => {
    expect(orderFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'message',
      message: SESSION_EXPIRED_ON_SAVE,
    });
  });

  it('섹션 집합이 바뀌었으면(PRODUCT_057) · 결과 모름이면 다시 읽는다', () => {
    expect(orderFailure(apiError('server', 400, 'PRODUCT_057'))).toEqual({
      kind: 'reload',
      notice: ORDER_CHANGED_NOTICE,
    });
    expect(orderFailure(apiError('unknownOutcome', 504, null))).toEqual({
      kind: 'reload',
      notice: UNKNOWN_OUTCOME_NOTICE,
    });
  });

  it('잠금 대기는 다시 저장하라고, 그 밖은 일반 문구다', () => {
    expect(orderFailure(apiError('conflict', 409, 'PRODUCT_058'))).toEqual({
      kind: 'message',
      message: BUSY,
    });
    expect(orderFailure(apiError('forbidden', 403, null))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
    expect(orderFailure(apiError('network', null, null))).toEqual({
      kind: 'message',
      message: SAVE_FAILED,
    });
  });
});

describe('previewFailure', () => {
  const sections = [
    { title: '첫 히어로', items: [{ itemType: 'MEDIA' }, { itemType: 'MEDIA' }] },
    { title: null, items: [{ itemType: 'PRODUCT' }] },
  ];
  const field = (path: string, code: string) => ({ field: path, code, message: 'raw' });

  it('칸 오류는 섹션 위치 · 제목과 칸 문구로 짚는다', () => {
    const failure = previewFailure(
      apiError('validation', 400, 'COMMON_001', null, [
        field('sections[0].title', 'PRODUCT_141'),
        field('sections[0].items[1].media.altText', 'PRODUCT_154'),
        field('sections[1].linkUrl', 'PRODUCT_164'),
        field('sections[1].linkUrl', 'PRODUCT_164'),
        field('sections', 'PRODUCT_167'),
      ]),
      sections,
    );
    expect(failure).toEqual({
      message: PREVIEW_CHECK_INPUT,
      details: [
        `1번째 섹션(첫 히어로) — ${TOO_LONG.title}`,
        `1번째 섹션(첫 히어로) — ${TOO_LONG.altText}`,
        `2번째 섹션 — ${SINGLE_LINE_ONLY}`,
        CHECK_FIELDS,
      ],
      retry: false,
      cooldownSec: null,
    });
  });

  it('미리보기도 영상 줄의 주소 칸 오류는 영상 문구다(#71)', () => {
    const failure = previewFailure(
      apiError('validation', 400, 'COMMON_001', null, [
        field('sections[0].items[0].media.pcUrl', 'PRODUCT_152'),
        field('sections[0].items[1].media.pcUrl', 'PRODUCT_152'),
      ]),
      [
        {
          title: '히어로',
          items: [
            { itemType: 'MEDIA', media: { mediaType: 'VIDEO' } },
            { itemType: 'MEDIA', media: { mediaType: 'IMAGE' } },
          ],
        },
      ],
    );
    expect(failure.details).toEqual([
      `1번째 섹션(히어로) — ${VIDEO_URL_REQUIRED}`,
      `1번째 섹션(히어로) — ${MEDIA_URL_REQUIRED}`,
    ]);
  });

  it('섹션 규칙 오류는 코드별 문구다', () => {
    expect(previewFailure(apiError('server', 400, 'PRODUCT_052'), sections)).toEqual({
      message: PREVIEW_CHECK_INPUT,
      details: [LINK_RULE],
      retry: false,
      cooldownSec: null,
    });
    expect(previewFailure(apiError('server', 400, 'PRODUCT_050'), sections).details).toEqual([
      PRODUCT_MISSING,
    ]);
    expect(previewFailure(apiError('server', 400, 'PRODUCT_051'), sections).details).toEqual([
      PERIOD_ORDER,
    ]);
    expect(previewFailure(apiError('server', 400, 'PRODUCT_999'), sections)).toEqual({
      message: PREVIEW_CHECK_INPUT,
      details: [],
      retry: false,
      cooldownSec: null,
    });
  });

  it('401 은 입력을 지키고, 403 은 권한 안내다', () => {
    expect(previewFailure(apiError('unauthorized', 401, null), sections)).toEqual({
      message: SESSION_EXPIRED_ON_PREVIEW,
      details: [],
      retry: true,
      cooldownSec: null,
    });
    expect(previewFailure(apiError('forbidden', 403, null), sections)).toEqual({
      message: PREVIEW_FORBIDDEN,
      details: [],
      retry: false,
      cooldownSec: null,
    });
  });

  it('미디어 저장소 설정 오류는 저장과 같은 안내, 그 밖은 다시 시도다', () => {
    expect(previewFailure(apiError('unavailable', 503, 'PRODUCT_055'), sections)).toEqual({
      message: PREVIEW_MEDIA_STORAGE,
      details: [],
      retry: true,
      cooldownSec: null,
    });
    // 미디어 주소가 저장소 공개 주소 밖(룩에 넣은 주소 · 공개 주소를 바꾼 뒤)이면 그 주소가 바뀌어야 풀린다
    expect(previewFailure(apiError('validation', 400, 'PRODUCT_054'), sections)).toEqual({
      message: PREVIEW_MEDIA_URL,
      details: [],
      retry: false,
      cooldownSec: null,
    });
    // 저장용 문구는 그대로다
    expect(PREVIEW_MEDIA_STORAGE).not.toBe(MEDIA_STORAGE_UNAVAILABLE);
    for (const cause of [
      apiError('unavailable', 503, 'GATEWAY_001'),
      apiError('network', null, null),
      apiError('server', 500, null),
      new Error('x'),
    ]) {
      expect(previewFailure(cause, sections)).toEqual({
        message: PREVIEW_FAILED,
        details: [],
        retry: true,
        cooldownSec: null,
      });
    }
    expect(previewFailure(apiError('rateLimited', 429, null, '잠시 후'), sections)).toEqual({
      message: '잠시 후',
      details: [],
      retry: true,
      cooldownSec: 3,
    });
  });

  it('429 는 Retry-After 동안 다시 시도를 막는다(1 ~ 60초)', () => {
    const limited = (sec: number | null) =>
      new ApiError('rateLimited', 429, 'GATEWAY_006', '잠시 후', [], sec);
    expect(previewFailure(limited(12), sections).cooldownSec).toBe(12);
    expect(previewFailure(limited(0), sections).cooldownSec).toBe(1);
    expect(previewFailure(limited(600), sections).cooldownSec).toBe(60);
    expect(previewCooldownSec(null)).toBe(3);
  });

  it('긴 섹션 제목은 20자에서 줄인다', () => {
    const title = '가'.repeat(PREVIEW_TITLE_MAX + 5);
    const failure = previewFailure(
      apiError('validation', 400, 'COMMON_001', null, [field('sections[0].title', 'PRODUCT_141')]),
      [{ title, items: [] }],
    );
    expect(failure.details).toEqual([
      `1번째 섹션(${'가'.repeat(PREVIEW_TITLE_MAX)}…) — ${TOO_LONG.title}`,
    ]);
    // 20자 이하는 그대로
    expect(
      previewFailure(
        apiError('validation', 400, 'COMMON_001', null, [
          field('sections[0].title', 'PRODUCT_141'),
        ]),
        [{ title: '가'.repeat(PREVIEW_TITLE_MAX), items: [] }],
      ).details[0],
    ).toContain(`(${'가'.repeat(PREVIEW_TITLE_MAX)})`);
  });
});
