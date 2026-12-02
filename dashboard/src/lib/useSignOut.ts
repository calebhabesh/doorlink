'use client';

import { useCallback } from 'react';
import { useRouter } from 'next/navigation';
import { useSessionContext } from '../context/SessionContext';

export function useSignOut() {
  const router = useRouter();
  const { clearPrivateData } = useSessionContext();

  return useCallback(async () => {
    clearPrivateData();
    try {
      const response = await fetch('/api/household/session', { method: 'DELETE' });
      if (!response.ok) {
        const body = await response.json().catch(() => ({ error: 'Could not sign out' }));
        window.alert(body.error ?? 'Could not sign out');
        return;
      }
    } catch {
      // Continue cleanup and redirect
    }
    router.replace('/access');
    router.refresh();
  }, [clearPrivateData, router]);
}
