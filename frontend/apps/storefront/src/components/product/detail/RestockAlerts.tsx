'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { useSignedIn } from '@/components/auth/SessionProvider';
import { Link } from '@/components/i18n/Link';
import { useDictionary } from '@/components/i18n/LocaleProvider';
import { watchSessionChanges } from '@/lib/auth/session-change';
import type { ProductDetail } from '@/lib/catalog/types';

type RestockProduct = Pick<ProductDetail, 'productId' | 'saleStatus' | 'skus' | 'optionGroups'>;
type Subscription = { productId: string; skuId: string; subscribedAt: string };
type Snapshot =
  | { kind: 'loading' | 'guest' | 'login' | 'denied' | 'failed' }
  | { kind: 'ready'; skuIds: ReadonlySet<string> };

function accessState(error: unknown) {
  if (error instanceof ApiError && error.kind === 'unauthorized') return 'login';
  if (error instanceof ApiError && error.kind === 'forbidden') return 'denied';
  return null;
}

export function RestockAlerts({ product }: { product: RestockProduct }) {
  const signedIn = useSignedIn();
  const [session, setSession] = useState({ changing: false, revision: 0 });
  useEffect(() => {
    let release: ReturnType<typeof setTimeout> | undefined;
    const stop = watchSessionChanges((change) => {
      clearTimeout(release);
      setSession(({ revision }) => ({ revision: revision + 1, changing: change === 'changing' }));
      if (change === 'changing') {
        release = setTimeout(
          () => setSession((current) => ({ ...current, changing: false })),
          30_000,
        );
      }
    });
    return () => {
      clearTimeout(release);
      stop();
    };
  }, []);

  if (session.changing) return null;
  return (
    <ProductRestockAlerts
      key={`${product.productId}:${signedIn}:${session.revision}`}
      product={product}
      signedIn={signedIn}
    />
  );
}

function ProductRestockAlerts({
  product,
  signedIn,
}: {
  product: RestockProduct;
  signedIn: boolean;
}) {
  const t = useDictionary().product.restock;
  const { productId, saleStatus, skus, optionGroups } = product;
  const detailPath = `/products/${encodeURIComponent(productId)}`;
  const apiPath = `/api/v1${detailPath}/restock-alerts`;
  const loginHref = `/login?next=${encodeURIComponent(`${detailPath}#restock-alerts`)}`;
  const [snapshot, setSnapshot] = useState<Snapshot>({ kind: signedIn ? 'loading' : 'guest' });
  const [attempt, setAttempt] = useState(0);
  const [pendingSku, setPendingSku] = useState<string | null>(null);
  const [feedback, setFeedback] = useState<{
    text: string;
    error: boolean;
    moveFocus: boolean;
  } | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const inFlight = useRef(false);
  const requests = useRef<AbortController | null>(null);
  const [unavailable, setUnavailable] = useState<ReadonlySet<string>>(() => new Set());

  useEffect(() => {
    if (!signedIn) return;
    const controller = new AbortController();
    requests.current = controller;
    async function readSubscriptions() {
      try {
        const result = await apiFetch<{ subscriptions: Subscription[] }>(apiPath, {
          cache: 'no-store',
          signal: controller.signal,
        });
        const ids = result.subscriptions.map((item) => {
          if (
            item.productId !== productId ||
            typeof item.skuId !== 'string' ||
            !/^[1-9][0-9]{0,18}$/.test(item.skuId)
          ) {
            throw new Error('Unexpected restock subscription');
          }
          return item.skuId;
        });
        if (!controller.signal.aborted) setSnapshot({ kind: 'ready', skuIds: new Set(ids) });
      } catch (error) {
        if (!controller.signal.aborted) setSnapshot({ kind: accessState(error) ?? 'failed' });
      }
    }
    void readSubscriptions();
    return () => {
      controller.abort();
      requests.current = null;
    };
  }, [apiPath, productId, signedIn, attempt]);

  const canSubscribe = (sku: RestockProduct['skus'][number]) =>
    saleStatus.code !== 'STOP_SELLING' &&
    sku.saleStatus.code === 'SOLD_OUT' &&
    !unavailable.has(sku.skuId);
  const hasSoldOutOptions = skus.some(canSubscribe);
  const rows =
    snapshot.kind === 'ready'
      ? [
          ...skus
            .filter((sku) => snapshot.skuIds.has(sku.skuId) || canSubscribe(sku))
            .map((sku) => ({
              skuId: sku.skuId,
              label:
                optionGroups
                  .flatMap(
                    (group) =>
                      group.values.find((value) => sku.optionValueIds.includes(value.optionValueId))
                        ?.name ?? [],
                  )
                  .join(' / ') || t.defaultOption,
            })),
          ...[...snapshot.skuIds]
            .filter((skuId) => !skus.some((sku) => sku.skuId === skuId))
            .map((skuId) => ({ skuId, label: t.unlistedOption.replace('{skuId}', skuId) })),
        ]
      : [];

  useEffect(() => {
    if (feedback?.moveFocus) heading.current?.focus();
  }, [feedback]);

  async function toggle(skuId: string) {
    if (snapshot.kind !== 'ready' || inFlight.current || !requests.current) return;
    const { signal } = requests.current;
    const cancel = snapshot.skuIds.has(skuId);
    inFlight.current = true;
    setPendingSku(skuId);
    setFeedback(null);
    try {
      const result = await apiFetch<Subscription | null>(
        `${apiPath}/${encodeURIComponent(skuId)}`,
        { method: cancel ? 'DELETE' : 'PUT', signal },
      );
      if (signal.aborted) return;
      if (cancel ? result !== null : result?.productId !== productId || result.skuId !== skuId) {
        throw new Error('Unexpected restock mutation response');
      }
      const next = new Set(snapshot.skuIds);
      if (cancel) next.delete(skuId);
      else next.add(skuId);
      setSnapshot({ kind: 'ready', skuIds: next });
      setFeedback({
        text: cancel ? t.cancelled : t.subscribed,
        error: false,
        moveFocus: cancel && !skus.some((sku) => sku.skuId === skuId && canSubscribe(sku)),
      });
    } catch (error) {
      if (signal.aborted) return;
      const access = accessState(error);
      if (access) {
        setSnapshot({ kind: access });
        return;
      }
      const code = error instanceof ApiError ? error.code : null;
      const noLongerEligible = code === 'RESTOCK_ALERT_003' || code === 'RESTOCK_ALERT_004';
      if (noLongerEligible) {
        setUnavailable((current) => new Set(current).add(skuId));
      }
      setFeedback({
        text: noLongerEligible
          ? t.unavailable
          : code === 'RESTOCK_ALERT_005'
            ? t.limit
            : cancel
              ? t.cancelFailed
              : t.subscribeFailed,
        error: true,
        moveFocus: noLongerEligible && !cancel,
      });
    } finally {
      inFlight.current = false;
      if (!signal.aborted) setPendingSku(null);
    }
  }

  if (snapshot.kind === 'ready' && rows.length === 0 && !feedback) return null;
  if ((snapshot.kind === 'guest' || snapshot.kind === 'loading') && !hasSoldOutOptions) {
    return null;
  }

  return (
    <section
      id="restock-alerts"
      aria-labelledby="restock-alerts-title"
      className="scroll-mt-28 border-t border-border pt-4"
    >
      <h2 ref={heading} id="restock-alerts-title" tabIndex={-1} className="text-sm font-medium">
        {t.title}
      </h2>
      {(snapshot.kind === 'guest' || snapshot.kind === 'login') && (
        <Link href={loginHref} className="mt-2 inline-block text-sm underline underline-offset-4">
          {snapshot.kind === 'guest' ? t.signIn : t.signInAgain}
        </Link>
      )}
      {snapshot.kind === 'loading' && (
        <p role="status" className="mt-2 text-sm text-muted-fg">
          {t.loading}
        </p>
      )}
      {snapshot.kind === 'denied' && (
        <p role="alert" className="mt-2 text-sm text-danger">
          {t.denied}
        </p>
      )}
      {snapshot.kind === 'failed' && (
        <div className="mt-2 flex flex-wrap items-center gap-2">
          <p role="alert" className="text-sm text-danger">
            {t.readFailed}
          </p>
          <Button
            variant="secondary"
            onClick={() => {
              setSnapshot({ kind: 'loading' });
              setAttempt((value) => value + 1);
            }}
          >
            {t.retry}
          </Button>
        </div>
      )}
      {snapshot.kind === 'ready' && rows.length > 0 && (
        <ul className="mt-2 flex flex-col gap-2">
          {rows.map(({ skuId, label }) => {
            const labelId = `restock-option-${skuId}`;
            return (
              <li key={skuId} className="flex items-center justify-between gap-3 text-sm">
                <span id={labelId}>{label}</span>
                <Button
                  variant="secondary"
                  aria-describedby={labelId}
                  disabled={pendingSku !== null}
                  onClick={() => void toggle(skuId)}
                >
                  {pendingSku === skuId
                    ? t.saving
                    : snapshot.skuIds.has(skuId)
                      ? t.cancel
                      : t.subscribe}
                </Button>
              </li>
            );
          })}
        </ul>
      )}
      <div role="status">
        {feedback && !feedback.error && (
          <p className="mt-2 text-sm text-muted-fg">{feedback.text}</p>
        )}
      </div>
      {feedback?.error && (
        <p role="alert" className="mt-2 text-sm text-danger">
          {feedback.text}
        </p>
      )}
    </section>
  );
}
