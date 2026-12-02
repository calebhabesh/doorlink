'use client';

import { useEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';

export const MOBILE_HEADER_ACTIONS_ID = 'mobile-header-actions';

/**
 * Renders its children into the right side of the mobile header (under xl),
 * in place of the battery and connection pills.
 */
export default function MobileHeaderActions({ children }: { children: ReactNode }) {
  const [target, setTarget] = useState<HTMLElement | null>(null);
  useEffect(() => {
    setTarget(document.getElementById(MOBILE_HEADER_ACTIONS_ID));
  }, []);
  return target ? createPortal(children, target) : null;
}
