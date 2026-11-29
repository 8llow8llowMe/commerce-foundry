import path from 'node:path';
import type { NextConfig } from 'next';
import { serverActionAllowedOrigins } from './src/lib/server-action-origins';

const nextConfig: NextConfig = {
  experimental: {
    serverActions: {
      // 앞단 프록시가 원래 Host 를 넘기지 않아도 이 스토어 자신의 호스트에서 온 Server Action 은 받는다(#834, docs/deploy.md §8).
      // 값은 빌드 env(NEXT_PUBLIC_SITE_URL · LOCALE_HOSTS)에서만 읽는다 — 비면 Next 기본(Origin = Host)과 같다
      allowedOrigins: serverActionAllowedOrigins(
        process.env.NEXT_PUBLIC_SITE_URL,
        process.env.LOCALE_HOSTS,
      ),
    },
  },
  // 워크스페이스 패키지는 빌드하지 않고 TS 소스를 내보낸다.
  transpilePackages: ['@cf/api-client', '@cf/ui', '@cf/sanitize', '@cf/brand'],
  poweredByHeader: false,
  // 배포 이미지는 standalone 번들(server.js + 추적된 node_modules)만 담는다 (docs/deploy.md).
  output: 'standalone',
  // 추적 루트를 모노레포 루트(frontend/)로 고정한다. 번들 안 경로가 apps/<app>/server.js 가 된다.
  outputFileTracingRoot: path.join(import.meta.dirname, '../..'),
};

export default nextConfig;
