'use client';

import { Button, FieldError, TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { useDictionary } from '@/components/i18n/LocaleProvider';

/**
 * 간편 로그인 연결 · 해제 앞의 현재 비밀번호 확인(#356 · #1896). `notes` 는 제출 전에 읽을 안내이고 제출 버튼의 설명으로 잇는다.
 * 비밀번호는 이 폼 상태에만 잠깐 있다 — 보내는 순간 비우고, 입력 칸에 name 이 없고 `method="post"` 라
 * 스크립트 전에 제출돼도 주소에 실리지 않는다. 폼을 닫거나 다른 제공자로 바꾸면 상태째 사라진다.
 */
export function SocialPasswordForm({
  title,
  notes,
  error,
  submitLabel,
  pending,
  blocked,
  onSubmit,
  onCancel,
}: {
  title: string;
  notes: ReactNode;
  error: string | null;
  submitLabel: string;
  pending: boolean;
  /** 요청 제한 쿨다운 */
  blocked: boolean;
  onSubmit: (currentPassword: string) => void;
  onCancel: () => void;
}) {
  const texts = useDictionary().auth.socialLink;
  const [password, setPassword] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);
  const notesId = useId();
  // `pending` 이 다시 그려지기 전의 두 번째 제출도 막는다 — 해제가 두 번 가면 성공한 뒤의 401 로 결과를 모르게 된다
  const sent = useRef(false);
  useEffect(() => {
    if (!pending) sent.current = false;
  }, [pending]);

  // 비밀번호 칸이 아니라 제목으로 — 안내보다 먼저 휴대폰 자판이 올라와 가리지 않게
  useEffect(() => heading.current?.focus(), []);

  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (pending || blocked || sent.current) return;
    sent.current = true;
    // 보내는 순간 비운다 — 실패해도 다시 입력받는다
    setPassword('');
    onSubmit(password);
  };

  return (
    <form method="post" onSubmit={submit} className="flex flex-col gap-4">
      <h2
        ref={heading}
        tabIndex={-1}
        className="scroll-mt-32 text-base font-medium break-keep outline-none"
      >
        {title}
      </h2>
      <div id={notesId} className="text-sm break-keep text-muted-fg">
        {notes}
      </div>
      <TextField
        label={texts.password}
        type="password"
        autoComplete="current-password"
        maxLength={64}
        required
        value={password}
        onChange={(event) => setPassword(event.currentTarget.value)}
      />
      <FieldError messages={error ? [error] : []} />
      <div className="flex gap-2">
        <Button
          type="submit"
          disabled={pending || blocked}
          aria-describedby={notesId}
          className="h-12 flex-1"
        >
          {submitLabel}
        </Button>
        <Button variant="secondary" disabled={pending} onClick={onCancel} className="h-12">
          {texts.cancel}
        </Button>
      </div>
    </form>
  );
}
