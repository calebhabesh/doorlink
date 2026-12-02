'use client';

import React from 'react';
import { usePathname } from 'next/navigation';
import { Bell, ArrowRight, X } from 'lucide-react';
import Sidebar from './Sidebar';
import MobileTabBar from './MobileTabBar';
import DeviceReadout, { BatteryGlyph, DeviceReadoutCompact } from './DeviceReadout';
import LogoIcon from './LogoIcon';
import { ConnectionPill } from './ConnectionStatus';
import { MOBILE_HEADER_ACTIONS_ID } from './MobileHeaderActions';
import { getRouteByPathname, visitIdFromPath } from '../lib/navigation';
import { visitHeading } from '../lib/visits';
import { useSessionContext } from '../context/SessionContext';
import { formatShortTime, formatWeekdayDate } from '../lib/dateFormat';
import { useNow } from '../lib/useNow';

export default function AuthenticatedShell({
  children,
}: {
  children: React.ReactNode;
}) {
  const pathname = usePathname();
  const route = getRouteByPathname(pathname);
  const isHome = route.href === '/';
  // Visit pages bring their own phone header and docked reply bar.
  const visitId = visitIdFromPath(pathname);
  const now = useNow(1000);
  const {
    sessions,
    systemHealth,
    newVisitorNotice,
    clearNewVisitorNotice,
    dismissNoticeAndSelect,
  } = useSessionContext();
  const battery = systemHealth?.device.batteryPercentageEstimate ?? null;

  const visit = visitId !== null && now !== null ? sessions.find((session) => session.sessionId === visitId) ?? null : null;
  const heading = visit && now !== null ? visitHeading(visit, now) : null;

  const title = visitId !== null ? heading?.title ?? 'Visit' : route.label;
  const subtitle = visitId !== null
    ? heading ? <span className={heading.live ? 'font-semibold text-emerald-400' : undefined}>{heading.status}</span> : ' '
    : route.description ?? (now !== null
      ? <>{formatWeekdayDate(now)} · <span className="tabular-nums">{formatShortTime(now)}</span></>
      : ' ');

  return (
    <div className="flex min-h-screen bg-[#0b0b0d] font-sans text-zinc-100">
      {/* Desktop sidebar */}
      <div className="sticky top-0 hidden h-screen w-60 shrink-0 xl:block">
        <Sidebar />
      </div>

      <div className="flex min-w-0 flex-1 flex-col xl:bg-[#131316] xl:bg-grid-texture">
        {/* Desktop header strip: same colour as the sidebar, border continues under the logo */}
        <header className="hidden h-[88px] shrink-0 items-stretch justify-between gap-x-4 border-b border-[#1f1f23] bg-[#09090b] pl-10 xl:flex">
          <div className="min-w-0 flex-1 self-center">
            <h1 className="truncate text-[30px] font-bold leading-tight tracking-[-0.02em]">{title}</h1>
            <p className="mt-1.5 truncate text-[15px] text-[#a1a1aa]" title={visitId === null ? route.description : undefined}>{subtitle}</p>
          </div>
          <DeviceReadout now={now} />
        </header>

        {/* Mobile header */}
        <header className={`sticky top-0 z-40 shrink-0 border-b border-[#1c1c20] bg-[#09090b] xl:hidden ${visitId !== null ? 'hidden' : ''}`}>
          {isHome ? (
            <div className="relative flex h-12 items-center justify-center px-4 pt-1">
              <span className="flex min-w-0 items-center gap-2">
                <LogoIcon className="h-7 w-7 shrink-0" />
                <span className="text-[19px] font-semibold tracking-[-0.02em]">Doorlink</span>
                <h1 className="sr-only">Home</h1>
              </span>
              {/* Pages can put header buttons here with <MobileHeaderActions>; the status pills then step aside. */}
              <span id={MOBILE_HEADER_ACTIONS_ID} className="peer absolute right-2 flex shrink-0 items-center gap-0.5 empty:hidden" />
              <span className="absolute right-4 hidden shrink-0 items-center gap-2 peer-empty:flex">
                <ConnectionPill />
              </span>
            </div>
          ) : (
            <div className="flex h-[60px] items-center justify-between gap-2 px-4">
              <h1 className="min-w-0 truncate text-[22px] font-bold tracking-[-0.02em]">{route.label}</h1>
              {/* Pages can put header buttons here with <MobileHeaderActions>; the status pills then step aside. */}
              <span id={MOBILE_HEADER_ACTIONS_ID} className="peer -mr-2 flex shrink-0 items-center gap-0.5 empty:hidden" />
              <span className="hidden shrink-0 items-center gap-2 peer-empty:flex">
                {battery !== null && (
                  <span
                    className="inline-flex h-[30px] items-center gap-1.5 rounded-full border border-[#232327] bg-[#111113] px-2.5 text-[13px] font-semibold tabular-nums"
                    title="Estimated from the doorbell's last reported battery voltage"
                  >
                    <BatteryGlyph percent={battery} className="h-[10px] w-[22px]" />
                    ~{battery}%
                  </span>
                )}
                <ConnectionPill />
              </span>
            </div>
          )}
          {/* Home: the doorbell readings at a glance, like the desktop header strip. */}
          {isHome && <DeviceReadoutCompact now={now} />}
        </header>

        <main className="flex min-h-0 flex-1 flex-col">
          {/* Quiet new-visitor notice (no sound) */}
          {newVisitorNotice && (
            <aside
              aria-live="polite"
              className="mx-4 mt-4 flex animate-slide-in items-center justify-between gap-4 rounded-2xl border border-emerald-500/30 bg-emerald-950/60 p-3 sm:mx-6 xl:mx-10 xl:mt-7"
            >
              <div className="flex min-w-0 items-center gap-3">
                <span className="grid h-9 w-9 shrink-0 place-items-center rounded-xl bg-emerald-500/20 text-emerald-300">
                  <Bell aria-hidden="true" className="h-4 w-4" />
                </span>
                <div className="min-w-0">
                  <p className="truncate text-[15px] font-semibold text-zinc-100">New Visitor at the Door</p>
                  <p className="text-[13px] text-[#a1a1aa] tabular-nums">
                    {newVisitorNotice.pressCount} {newVisitorNotice.pressCount === 1 ? 'press' : 'presses'} · {formatShortTime(newVisitorNotice.startedAt)}
                  </p>
                </div>
              </div>
              <div className="flex shrink-0 items-center gap-1">
                <button
                  type="button"
                  onClick={() => dismissNoticeAndSelect(newVisitorNotice.sessionId)}
                  className="inline-flex h-11 items-center gap-1.5 rounded-xl bg-emerald-500 px-4 text-sm font-semibold text-emerald-950 transition-colors hover:bg-emerald-400 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-300"
                >
                  View
                  <ArrowRight aria-hidden="true" className="h-4 w-4" />
                </button>
                <button
                  type="button"
                  onClick={clearNewVisitorNotice}
                  aria-label="Dismiss new visitor notice"
                  className="grid h-11 w-11 place-items-center rounded-xl text-zinc-400 transition-colors hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-zinc-400"
                >
                  <X aria-hidden="true" className="h-5 w-5" />
                </button>
              </div>
            </aside>
          )}

          <div className={`flex min-h-0 flex-1 flex-col xl:px-10 xl:pt-7 xl:pb-12 ${visitId !== null ? '' : 'p-4 pb-[calc(92px+env(safe-area-inset-bottom))] sm:px-6'}`}>
            {children}
          </div>
        </main>
      </div>

      {visitId === null && <MobileTabBar />}
    </div>
  );
}
