'use client';

import Link from 'next/link';
import { useState, type ReactNode } from 'react';
import { ChevronDown, ChevronRight, ChevronUp } from 'lucide-react';
import type { VisitorSession } from '../lib/visitorSessions';
import { formatShortTime } from '../lib/dateFormat';
import {
  burstRange,
  collapseBursts,
  daySummary,
  formatClockLength,
  formatRelative,
  isSessionLive,
  photoCount,
  visitHref,
  visitLengthMs,
  type DayGroup,
  type VisitRow,
} from '../lib/visits';
import VisitChips from './VisitChips';
import { BurstThumbs, VisitThumb } from './VisitThumb';

/** Grid shared by the table header and visit rows. */
const COLUMNS = 'grid grid-cols-[minmax(200px,1.5fr)_64px_60px_64px_minmax(180px,1.6fr)_44px] items-center gap-3';

export interface ActivityGroup extends DayGroup {
  /** The whole day's totals, whatever the filter shows. */
  totals: Pick<DayGroup, 'visits' | 'messages' | 'replies'>;
}

interface ListProps {
  groups: ActivityGroup[];
  now: number;
  /** Collapse runs of quick press-only visits (only with no filter on). */
  collapse: boolean;
}

function useOpenBursts() {
  const [opened, setOpened] = useState<Set<string>>(new Set());
  const toggle = (key: string) => setOpened((current) => {
    const next = new Set(current);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    return next;
  });
  return { opened, toggle };
}

function rowsFor(group: ActivityGroup, now: number, collapse: boolean): VisitRow[] {
  return collapse
    ? collapseBursts(group.sessions, now)
    : group.sessions.map((session) => ({ kind: 'visit', session }));
}

function TimeCell({ session, now, isToday, mobile }: { session: VisitorSession; now: number; isToday: boolean; mobile: boolean }) {
  const live = isSessionLive(session, now);
  const time = <span className="text-base font-semibold tabular-nums xl:text-[15px]">{formatShortTime(session.startedAt)}</span>;
  const note = live
    ? <span className="text-[13px] font-semibold text-emerald-400">{mobile ? 'Now' : 'Live now'}</span>
    : isToday ? <span className="text-[13px] text-[#8b8b94]">{formatRelative(session.startedAt, now)}</span> : null;
  return mobile
    ? <span className="flex items-baseline gap-2">{time}{note}</span>
    : <span className="flex min-w-0 flex-col gap-[3px]">{time}{note}</span>;
}

// ---------------------------------------------------------------------------
// Desktop table

function TableVisitRow({ session, now, isToday }: { session: VisitorSession; now: number; isToday: boolean }) {
  const live = isSessionLive(session, now);
  const time = formatShortTime(session.startedAt);
  return (
    <div className={`${COLUMNS} relative border-b border-[#1c1c20] px-5 py-2.5 transition-colors hover:bg-white/[0.025] ${live ? 'bg-emerald-400/[0.05]' : ''}`}>
      <span className="flex min-w-0 items-center gap-3.5">
        <VisitThumb session={session} live={live} badge className="h-12 w-[72px] rounded-[10px]" />
        <TimeCell session={session} now={now} isToday={isToday} mobile={false} />
      </span>
      <span className={`text-right text-[15px] font-medium tabular-nums ${session.pressCount > 1 ? 'text-zinc-100' : 'text-[#a1a1aa]'}`}>{session.pressCount}<span className="sr-only"> {session.pressCount === 1 ? 'press' : 'presses'},</span></span>
      <span className="text-right text-[15px] font-medium tabular-nums text-zinc-300">{photoCount(session)}<span className="sr-only"> {photoCount(session) === 1 ? 'photo' : 'photos'}, lasted</span></span>
      <span className="text-right font-mono text-sm tabular-nums text-zinc-300">{formatClockLength(visitLengthMs(session))}</span>
      <VisitChips session={session} size="md" presses={false} photos={false} emptyLabel="No messages" />
      {/* The link covers the whole row; the visible button is its anchor point. */}
      <Link
        href={visitHref(session)}
        aria-label={`Open visit from ${time}${live ? ', live now' : ''}`}
        className="grid h-10 w-10 place-items-center justify-self-end rounded-[10px] border border-[#2c2c31] text-[#a1a1aa] transition-colors after:absolute after:inset-0 hover:border-zinc-500 hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
      >
        <ChevronRight aria-hidden="true" className="h-4 w-4" />
      </Link>
    </div>
  );
}

function BurstToggle({
  sessions,
  open,
  onToggle,
  mobile,
  divider = false,
}: {
  sessions: VisitorSession[];
  open: boolean;
  onToggle: () => void;
  mobile: boolean;
  divider?: boolean;
}) {
  const Chevron = open ? ChevronUp : ChevronDown;
  const label = open ? `${sessions.length} quick visits` : `${sessions.length} more visits`;
  return (
    <button
      type="button"
      onClick={onToggle}
      aria-expanded={open}
      className={mobile
        ? `flex min-h-[72px] w-full items-center gap-3 px-3.5 py-2.5 text-left focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500 ${divider ? 'border-t border-[#1c1c20]' : ''}`
        : 'flex w-full items-center gap-3.5 border-b border-[#1c1c20] px-5 py-2.5 text-left transition-colors hover:bg-white/[0.025] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500'}
    >
      <BurstThumbs sessions={sessions} size={mobile ? 'mobile' : 'table'} />
      <span className="flex min-w-0 flex-1 flex-col gap-[3px]">
        <span className={`${mobile ? 'text-base' : 'text-[15px]'} font-semibold`}>{label}</span>
        <span className="text-[13px] text-[#8b8b94]">
          <span className="tabular-nums">{burstRange(sessions)}</span> · {mobile ? 'press only' : 'one press each, no messages'}
        </span>
      </span>
      {mobile
        ? <Chevron aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-zinc-400" />
        : (
          <span className="inline-flex items-center gap-1 text-[13px] font-medium text-[#a1a1aa]">
            {open ? 'Hide' : 'Show'}
            <Chevron aria-hidden="true" className="h-[15px] w-[15px]" />
          </span>
        )}
    </button>
  );
}

function dayDate(group: ActivityGroup) {
  return group.title === 'Today' || group.title === 'Yesterday' ? group.longDate : group.shortDate;
}

export function VisitTable({ groups, now, collapse, footer }: ListProps & { footer: ReactNode }) {
  const { opened, toggle } = useOpenBursts();

  return (
    <section aria-label="Visits" className="min-w-0 flex-[999_1_560px] overflow-hidden rounded-3xl border border-[#232327] bg-[#0c0c0e]">
      <div className="overflow-x-auto">
        <div className="min-w-[720px]">
          <div aria-hidden="true" className={`${COLUMNS} border-b border-[#232327] px-5 py-3.5 text-[13px] font-semibold text-[#a1a1aa]`}>
            <span>Visit</span>
            <span className="text-right">Presses</span>
            <span className="text-right">Photos</span>
            <span className="text-right">Length</span>
            <span>Conversation</span>
            <span />
          </div>
          {groups.map((group) => {
            const isToday = group.title === 'Today';
            return (
              <div key={group.key}>
                <div className="flex items-baseline justify-between gap-3 border-b border-[#1c1c20] bg-[#101013] px-5 py-3">
                  <h3 className="flex items-baseline gap-2.5">
                    <span className="text-[15px] font-semibold">{group.title}</span>
                    <span className="text-[13px] font-normal text-[#a1a1aa]">{dayDate(group)}</span>
                  </h3>
                  <span className="text-[13px] tabular-nums text-[#a1a1aa]">{daySummary(group.totals, true)}</span>
                </div>
                {rowsFor(group, now, collapse).map((row) => {
                  if (row.kind === 'visit') {
                    return <TableVisitRow key={row.session.sessionId} session={row.session} now={now} isToday={isToday} />;
                  }
                  const open = opened.has(row.key);
                  return (
                    <div key={row.key}>
                      <BurstToggle sessions={row.sessions} open={open} onToggle={() => toggle(row.key)} mobile={false} />
                      {open && row.sessions.map((session) => <TableVisitRow key={session.sessionId} session={session} now={now} isToday={isToday} />)}
                    </div>
                  );
                })}
              </div>
            );
          })}
        </div>
      </div>
      {footer}
    </section>
  );
}

// ---------------------------------------------------------------------------
// Mobile list

function MobileVisitRow({ session, now, isToday, divider }: { session: VisitorSession; now: number; isToday: boolean; divider: boolean }) {
  const live = isSessionLive(session, now);
  return (
    <Link
      href={visitHref(session)}
      aria-label={`Visit at ${formatShortTime(session.startedAt)}${live ? ', live now' : ''}`}
      className={`flex min-h-[72px] items-center gap-3 px-3.5 py-2.5 text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500 ${divider ? 'border-t border-[#1c1c20]' : ''} ${live ? 'bg-emerald-400/[0.06]' : ''}`}
    >
      <VisitThumb session={session} live={live} badge className="h-14 w-14 rounded-xl" />
      <span className="flex min-w-0 flex-1 flex-col gap-1.5">
        <TimeCell session={session} now={now} isToday={isToday} mobile />
        <VisitChips session={session} photos={false} />
      </span>
      <ChevronRight aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-zinc-500" />
    </Link>
  );
}

export function MobileVisitList({ groups, now, collapse }: ListProps) {
  const { opened, toggle } = useOpenBursts();

  return (
    <div className="flex flex-col">
      {groups.map((group) => {
        const isToday = group.title === 'Today';
        let index = 0;
        return (
          <section key={group.key} aria-label={`${group.title}, ${group.longDate}`} className="pb-4">
            <div className="sticky top-[60px] z-10 -mx-1 flex items-baseline justify-between bg-[#0b0b0d] px-2 pb-2 pt-2.5">
              <h3 className="flex items-baseline gap-2">
                <span className="text-[15px] font-semibold">{group.title}</span>
                <span className="text-[13px] font-normal text-[#a1a1aa]">{group.shortDate}</span>
              </h3>
              <span className="text-[13px] tabular-nums text-[#a1a1aa]">{daySummary(group.totals)}</span>
            </div>
            <div className="overflow-hidden rounded-[20px] border border-[#232327] bg-[#0c0c0e]">
              {rowsFor(group, now, collapse).flatMap((row) => {
                if (row.kind === 'visit') {
                  return [<MobileVisitRow key={row.session.sessionId} session={row.session} now={now} isToday={isToday} divider={index++ > 0} />];
                }
                const open = opened.has(row.key);
                return [
                  <BurstToggle key={row.key} sessions={row.sessions} open={open} onToggle={() => toggle(row.key)} mobile divider={index++ > 0} />,
                  ...(open ? row.sessions.map((session) => (
                    <MobileVisitRow key={session.sessionId} session={session} now={now} isToday={isToday} divider={index++ > 0} />
                  )) : []),
                ];
              })}
            </div>
          </section>
        );
      })}
    </div>
  );
}
