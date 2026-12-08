import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { InternationalPolicyEditor } from '@/components/shipping/InternationalPolicyEditor';
import { ShippingPolicyHelp } from '@/components/shipping/ShippingPolicyHelp';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '해외 배송비 정책' };

export default async function InternationalShippingPolicyPage() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return (
    <InternationalPolicyEditor help={<ShippingPolicyHelp scope="international" role={role} />} />
  );
}
