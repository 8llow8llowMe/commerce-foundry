import { createSignUpEmailVerificationHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';

export const POST = createSignUpEmailVerificationHandler(bffOptions, 'verify');
export const dynamic = 'force-dynamic';
