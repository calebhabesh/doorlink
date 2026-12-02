'use client';

import { useSessionContext, type StreamConnectionStatus } from '../context/SessionContext';

const STATUS: Record<StreamConnectionStatus, { label: string; short: string; text: string; dot: string; halo: string }> = {
  connected: { label: 'Live updates', short: 'Live', text: 'text-emerald-300', dot: 'bg-emerald-400', halo: 'shadow-[0_0_0_4px_rgba(52,211,153,0.15)]' },
  connecting: { label: 'Connecting…', short: 'Connecting', text: 'text-amber-300', dot: 'bg-amber-400', halo: 'shadow-[0_0_0_4px_rgba(251,191,36,0.15)]' },
  disconnected: { label: 'Updates offline', short: 'Offline', text: 'text-rose-300', dot: 'bg-rose-400', halo: '' },
};

/** Quiet line at the bottom of the desktop sidebar. */
export function ConnectionLine() {
  const { connectionStatus } = useSessionContext();
  const s = STATUS[connectionStatus];
  return (
    <p role="status" className={`flex items-center gap-2 px-3 text-[13px] font-semibold ${s.text}`}>
      <span aria-hidden="true" className={`h-2 w-2 shrink-0 rounded-full ${s.dot} ${s.halo}`} />
      {s.label}
    </p>
  );
}

/** Compact pill for the mobile header. */
export function ConnectionPill() {
  const { connectionStatus } = useSessionContext();
  const s = STATUS[connectionStatus];
  return (
    <span
      role="status"
      aria-label={s.label}
      className={`inline-flex h-[30px] items-center gap-1.5 rounded-full border border-[#232327] bg-[#111113] px-2.5 text-[13px] font-semibold ${s.text}`}
    >
      <span aria-hidden="true" className={`h-[7px] w-[7px] rounded-full ${s.dot}`} />
      {s.short}
    </span>
  );
}
