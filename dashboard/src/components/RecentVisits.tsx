'use client';

import Link from 'next/link';
import { useMemo, useState } from 'react';
import { ChevronDown, ChevronRight, ChevronUp, History } from 'lucide-react';
import CardTitle from './CardTitle';
import type { VisitorSession } from '../lib/visitorSessions';
import { formatShortTime } from '../lib/dateFormat';
import { burstRange, collapseBursts, daySummary, formatRelative, groupByDay, isSessionLive, visitHref, type VisitRow } from '../lib/visits';
import VisitChips from './VisitChips';
import { BurstThumbs, VisitThumb } from './VisitThumb';

const MAX_DAYS = 3;

interface RowProps {
  session: VisitorSession;
  now: number;
  isToday: boolean;
  selected: boolean;
  onSelect: (sessionId: string) => void;
  variant: 'desktop' | 'mobile';
  divider: boolean;
}

function VisitRowView({ session, now, isToday, selected, onSelect, variant, divider }: RowProps) {
  const live = isSessionLive(session, now);
  const time = formatShortTime(session.startedAt);
  const timeLine = (
    <span className="flex items-baseline gap-2">
      <span className="text-base font-semibold tabular-nums">{time}</span>
      {live && <span className={`${variant === 'mobile' ? 'text-[13px]' : 'text-xs'} font-bold text-emerald-400`}>Now</span>}
      {!live && isToday && <span className="text-[13px] text-[#8b8b94]">{formatRelative(session.startedAt, now)}</span>}
    </span>
  );

  if (variant === 'mobile') {
    return (
      <Link
        href={visitHref(session)}
        aria-label={`Visit at ${time}${live ? ', live now' : ''}`}
        className={`flex min-h-[72px] w-full items-center gap-3 px-3.5 py-2.5 text-left focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500 ${divider ? 'border-t border-[#1c1c20]' : ''} ${live ? 'bg-emerald-400/[0.06]' : ''}`}
      >
        <VisitThumb session={session} live={live} badge className="h-14 w-14 rounded-xl" />
        <span className="flex min-w-0 flex-1 flex-col gap-1.5">
          {timeLine}
          <VisitChips session={session} />
        </span>
        <ChevronRight aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-zinc-500" />
      </Link>
    );
  }

  return (
    <button
      type="button"
      onClick={() => onSelect(session.sessionId)}
      aria-pressed={selected}
      className={`flex w-full items-center gap-3 rounded-[14px] border p-2 text-left transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 ${
        selected ? 'border-emerald-400/35 bg-emerald-400/[0.08]' : 'border-transparent hover:bg-white/[0.03]'
      }`}
    >
      <VisitThumb session={session} live={live} badge className="h-12 w-16 rounded-[10px]" />
      <span className="flex min-w-0 flex-1 flex-col gap-1.5">
        {timeLine}
        <VisitChips session={session} />
      </span>
    </button>
  );
}

function BurstRowView({
  sessions,
  open,
  onToggle,
  variant,
  divider,
}: {
  sessions: VisitorSession[];
  open: boolean;
  onToggle: () => void;
  variant: 'desktop' | 'mobile';
  divider: boolean;
}) {
  const Chevron = open ? ChevronUp : ChevronDown;
  const label = open ? `${sessions.length} quick visits` : `${sessions.length} more visits`;
  if (variant === 'mobile') {
    return (
      <button
        type="button"
        onClick={onToggle}
        aria-expanded={open}
        className={`flex min-h-[72px] w-full items-center gap-3 px-3.5 py-2.5 text-left focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500 ${divider ? 'border-t border-[#1c1c20]' : ''}`}
      >
        <BurstThumbs sessions={sessions} size="mobile" />
        <span className="flex min-w-0 flex-1 flex-col gap-[3px]">
          <span className="text-base font-semibold">{label}</span>
          <span className="text-[13px] text-[#8b8b94]"><span className="tabular-nums">{burstRange(sessions)}</span> · press only</span>
        </span>
        <Chevron aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-zinc-400" />
      </button>
    );
  }
  return (
    <button
      type="button"
      onClick={onToggle}
      aria-expanded={open}
      className="flex w-full items-center gap-3 rounded-[14px] border border-dashed border-[#2c2c31] p-2 text-left transition-colors hover:bg-white/[0.03] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
    >
      <BurstThumbs sessions={sessions} size="desktop" />
      <span className="flex min-w-0 flex-1 flex-col gap-1">
        <span className="text-[15px] font-semibold">{label}</span>
        <span className="text-[13px] text-[#8b8b94]"><span className="tabular-nums">{burstRange(sessions)}</span> · all press only</span>
      </span>
      <span className="inline-flex items-center gap-1 pr-1 text-[13px] font-medium text-[#a1a1aa]">
        {open ? 'Hide' : 'Show'}
        <Chevron aria-hidden="true" className="h-[15px] w-[15px]" />
      </span>
    </button>
  );
}

/**
 * Recent visits grouped by day. Desktop: a card in the right column whose
 * rows pick the visit shown in the hero. Mobile: a flat list under the
 * hero, leaving out the visit the hero already shows.
 */
export default function RecentVisits({
  sessions,
  now,
  selectedId,
  heroId,
  onSelect,
  variant,
}: {
  sessions: VisitorSession[];
  now: number;
  selectedId: string | null;
  heroId: string | null;
  onSelect: (sessionId: string) => void;
  variant: 'desktop' | 'mobile';
}) {
  const [opened, setOpened] = useState<Set<string>>(new Set());
  const listed = variant === 'mobile' ? sessions.filter((session) => session.sessionId !== heroId) : sessions;
  const groups = useMemo(() => groupByDay(listed, now).slice(0, MAX_DAYS), [listed, now]);

  const toggle = (key: string) => setOpened((current) => {
    const next = new Set(current);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    return next;
  });

  const renderRows = (rows: VisitRow[], isToday: boolean) => {
    let index = 0;
    return rows.flatMap((row) => {
      if (row.kind === 'visit') {
        return [
          <VisitRowView
            key={row.session.sessionId}
            session={row.session}
            now={now}
            isToday={isToday}
            selected={row.session.sessionId === selectedId}
            onSelect={onSelect}
            variant={variant}
            divider={index++ > 0}
          />,
        ];
      }
      const open = opened.has(row.key) || row.sessions.some((session) => session.sessionId === selectedId);
      return [
        <BurstRowView key={row.key} sessions={row.sessions} open={open} onToggle={() => toggle(row.key)} variant={variant} divider={index++ > 0} />,
        ...(open ? row.sessions.map((session) => (
          <VisitRowView
            key={session.sessionId}
            session={session}
            now={now}
            isToday={isToday}
            selected={session.sessionId === selectedId}
            onSelect={onSelect}
            variant={variant}
            divider={index++ > 0}
          />
        )) : []),
      ];
    });
  };

  if (variant === 'mobile') {
    if (groups.length === 0) return null;
    const onlyToday = groups.length === 1 && groups[0].title === 'Today';
    return (
      <section className="flex flex-col gap-2">
        <div className="flex items-center justify-between px-1">
          <CardTitle icon={History} tone="emerald" size="md">{onlyToday ? 'Earlier Today' : 'Recent Visits'}</CardTitle>
          <Link href="/activity" className="inline-flex min-h-[44px] items-center text-[15px] font-medium text-emerald-300 hover:text-emerald-200">See all</Link>
        </div>
        {groups.map((group) => (
          <div key={group.key} className="flex flex-col gap-2">
            {!onlyToday && (
              <div className="flex items-baseline justify-between px-1 pt-2">
                <span className="flex items-baseline gap-2">
                  <span className="text-[15px] font-semibold">{group.title}</span>
                  <span className="text-[13px] text-[#a1a1aa]">{group.shortDate}</span>
                </span>
                <span className="text-[13px] text-[#a1a1aa]">{daySummary(group)}</span>
              </div>
            )}
            <div className="overflow-hidden rounded-[20px] border border-[#232327] bg-[#0c0c0e]">
              {renderRows(collapseBursts(group.sessions, now), group.title === 'Today')}
            </div>
          </div>
        ))}
      </section>
    );
  }

  return (
    <section className="flex flex-col gap-1 rounded-3xl border border-[#232327] bg-[#0c0c0e] px-3 pb-3 pt-5">
      <div className="flex items-center justify-between px-2.5 pb-1">
        <CardTitle icon={History} tone="emerald">Recent Visits</CardTitle>
        <Link href="/activity" className="text-sm font-medium text-emerald-300 hover:text-emerald-200">View all</Link>
      </div>
      {groups.length === 0 && <p className="px-2.5 py-6 text-sm text-[#a1a1aa]">Saved visits will be listed here.</p>}
      {groups.map((group) => (
        <div key={group.key} className="flex flex-col gap-0.5">
          <div className="flex items-baseline justify-between gap-2 px-2.5 pb-1.5 pt-3.5">
            <span className="flex items-baseline gap-2">
              <span className="text-sm font-semibold text-zinc-100">{group.title}</span>
              <span className="text-[13px] text-[#8b8b94]">{group.shortDate}</span>
            </span>
            <span className="text-[13px] text-[#a1a1aa]">{daySummary(group)}</span>
          </div>
          {renderRows(collapseBursts(group.sessions, now), group.title === 'Today')}
        </div>
      ))}
    </section>
  );
}
