'use client';

import { useEffect, useState } from 'react';

/**
 * Current time in ms, refreshed every `intervalMs`. Returns null until the
 * component has mounted so server and client renders match.
 */
export function useNow(intervalMs = 1000): number | null {
  const [now, setNow] = useState<number | null>(null);
  useEffect(() => {
    setNow(Date.now());
    const timer = window.setInterval(() => setNow(Date.now()), intervalMs);
    return () => window.clearInterval(timer);
  }, [intervalMs]);
  return now;
}
