'use client';

import React, { useState } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuthGate } from '@/components/studio/AuthGate';
import { StudioShell } from '@/components/studio/StudioShell';
import { useStudioStore } from '@/lib/store';

export default function HomePage() {
  const [queryClient] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            retry: 1,
            staleTime: 2000,
          },
        },
      }),
  );

  const auth = useStudioStore((s) => s.auth);

  return (
    <QueryClientProvider client={queryClient}>
      {auth ? <StudioShell /> : <AuthGate />}
    </QueryClientProvider>
  );
}
