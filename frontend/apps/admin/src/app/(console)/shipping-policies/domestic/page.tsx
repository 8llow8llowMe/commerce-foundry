import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { DomesticPolicyEditor } from '@/components/shipping/DomesticPolicyEditor';
import { ShippingPolicyHelp } from '@/components/shipping/ShippingPolicyHelp';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '국내 배송비 정책' };

export default async function DomesticShippingPolicyPage() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return <DomesticPolicyEditor help={<ShippingPolicyHelp scope="domestic" role={role} />} />;
}
