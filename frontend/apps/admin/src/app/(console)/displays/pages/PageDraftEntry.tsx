'use client';

import { Button, TextField } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { isDraftSlug, isDraftTitle } from '@/app/grid-preview-prototype/grid-preview-draft';
import { formatWait } from '@/lib/auth/login-cooldown';
import { useLoginCooldown } from '@/lib/auth/use-login-cooldown';
import { isLongId } from '@/lib/product/query';
import { createPageDraft, draftCreateErrors, type DraftCreateErrors } from './page-draft-create';

export function PageDraftEntry() {
  const router = useRouter();
  const cooldown = useLoginCooldown();
  const pending = useRef<AbortController | null>(null);
  const [saving, setSaving] = useState(false);
  const [editorHref, setEditorHref] = useState<string | null>(null);
  const [slug, setSlug] = useState('');
  const [title, setTitle] = useState('');
  const [pageId, setPageId] = useState('');
  const [errors, setErrors] = useState<DraftCreateErrors>({});
  const [idError, setIdError] = useState('');

  useEffect(() => () => pending.current?.abort(), []);

  function updateField(field: 'slug' | 'title', value: string) {
    if (field === 'slug') setSlug(value);
    else setTitle(value);
    setErrors((current) => ({ ...current, [field]: undefined }));
  }

  async function submitDraft(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending.current || cooldown.remainingSec > 0) return;
    const validation: DraftCreateErrors = {};
    if (!isDraftSlug(slug)) {
      validation.slug = ['영문 소문자·숫자 1~80자와 단일 하이픈 구분을 사용해 주세요.'];
    }
    if (!isDraftTitle(title)) {
      validation.title = [
        '제목을 1~100자 이내로 입력해 주세요. 꺾쇠와 제어·서식 문자는 사용할 수 없습니다.',
      ];
    }
    setErrors(validation);
    if (validation.slug || validation.title) return;

    const controller = new AbortController();
    pending.current = controller;
    setSaving(true);
    let createdId: string;
    try {
      createdId = await createPageDraft({ slug, title }, controller.signal);
    } catch (cause) {
      if (controller.signal.aborted) return;
      pending.current = null;
      setSaving(false);
      if (!cooldown.startFrom(cause)) setErrors(draftCreateErrors(cause));
      return;
    }
    if (controller.signal.aborted) return;
    const href = `/displays/pages/${createdId}`;
    setEditorHref(href);
    router.replace(href);
  }

  function openDraft(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending.current) return;
    if (!isLongId(pageId)) {
      setIdError('페이지 ID를 앞에 0이 없는 양의 정수로 정확히 입력해 주세요.');
      return;
    }
    router.push(`/displays/pages/${pageId}`);
  }

  return (
    <div className="mx-auto w-full max-w-3xl space-y-8 px-4 py-8 sm:px-6">
      <h1 className="text-2xl font-semibold">페이지 초안</h1>
      {editorHref ? (
        <div className="space-y-2">
          <p role="status">초안을 만들었습니다. 편집기로 이동합니다.</p>
          <Link href={editorHref} className="text-sm text-fg underline underline-offset-4">
            생성한 초안 열기
          </Link>
        </div>
      ) : (
        <>
          <section aria-labelledby="create-draft-heading" className="space-y-4">
            <div className="space-y-1">
              <h2 id="create-draft-heading" className="text-lg font-semibold">
                새 페이지 만들기
              </h2>
              <p className="text-sm text-muted-fg">
                빈 초안으로 시작합니다. 공개 주소는 만든 뒤 바꿀 수 없으며, 페이지는 게시한 뒤
                고객에게 표시됩니다.
              </p>
            </div>
            <form onSubmit={submitDraft} method="post" noValidate className="space-y-4">
              <TextField
                label="페이지 제목"
                required
                value={title}
                errors={errors.title}
                disabled={saving}
                onChange={(event) => updateField('title', event.target.value)}
              />
              <TextField
                label="공개 주소 (slug)"
                required
                autoCapitalize="none"
                spellCheck={false}
                value={slug}
                errors={errors.slug}
                disabled={saving}
                onChange={(event) => updateField('slug', event.target.value)}
              />
              {errors.form && (
                <p role="alert" className="text-sm text-danger">
                  {errors.form[0]}
                </p>
              )}
              {cooldown.remainingSec > 0 && (
                <p role="status" className="text-sm text-muted-fg">
                  요청이 너무 많습니다. {formatWait(cooldown.remainingSec)} 뒤에 다시 시도해 주세요.
                </p>
              )}
              <Button type="submit" disabled={saving || cooldown.remainingSec > 0}>
                {saving ? '초안 생성 중…' : '초안 만들고 편집하기'}
              </Button>
            </form>
          </section>
          <section
            aria-labelledby="open-draft-heading"
            className="space-y-4 border-t border-border pt-6"
          >
            <h2 id="open-draft-heading" className="text-lg font-semibold">
              기존 초안 열기
            </h2>
            <form onSubmit={openDraft} method="post" noValidate className="space-y-4">
              <TextField
                label="페이지 ID"
                required
                inputMode="numeric"
                value={pageId}
                errors={idError ? [idError] : undefined}
                disabled={saving}
                onChange={(event) => {
                  setPageId(event.target.value);
                  setIdError('');
                }}
              />
              <Button type="submit" variant="secondary" disabled={saving}>
                편집기로 이동
              </Button>
            </form>
          </section>
        </>
      )}
    </div>
  );
}
