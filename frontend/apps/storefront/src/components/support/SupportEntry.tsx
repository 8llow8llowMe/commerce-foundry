'use client';

import { useSignedIn } from '@/components/auth/SessionProvider';
import { Link } from '@/components/i18n/Link';
import { useDictionary } from '@/components/i18n/LocaleProvider';

export const SUPPORT_OPEN_EVENT = 'storefront:support-open';

export function SupportEntry({ returnPath, contactId }: { returnPath: string; contactId: string }) {
  const signedIn = useSignedIn();
  const labels = useDictionary().customerCare;
  const className = 'inline-flex min-h-11 items-center px-2 underline underline-offset-4';

  if (!signedIn) {
    return (
      <Link href={`/login?next=${encodeURIComponent(returnPath)}`} className={className}>
        {labels.signInForSupport}
      </Link>
    );
  }
  return (
    <button
      type="button"
      aria-haspopup="dialog"
      className={className}
      onClick={() => {
        if (window.dispatchEvent(new Event(SUPPORT_OPEN_EVENT, { cancelable: true }))) {
          document.getElementById(contactId)?.focus();
        }
      }}
    >
      {labels.openSupport}
    </button>
  );
}
