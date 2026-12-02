'use client';

import { useMemo, type ReactNode } from 'react';
import type { VisitorSession } from '../lib/visitorSessions';
import { hourLabel, plural, statsForDay } from '../lib/visits';
import HourBars from './HourBars';

const dateFormat = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric' });

function Stat({ value, label, color }: { value: number; label: ReactNode; color?: string }) {
  return (
    <div>
      <p className="text-2xl font-bold tabular-nums tracking-[-0.02em] xl:text-[28px]" style={color ? { color } : undefined}>{value}</p>
      <p className="text-[13px] text-[#a1a1aa] xl:mt-0.5">{label}</p>
    </div>
  );
}

/** Today's visits, messages and replies, plus visits by hour. Replaces the clock card. */
export default function TodayCard({ sessions, now }: { sessions: VisitorSession[]; now: number }) {
  const stats = useMemo(() => statsForDay(sessions, now), [sessions, now]);
  const summary = stats.visits === 0
    ? 'No visits yet today.'
    : `${plural(stats.visits, 'visit', 'visits')} today${stats.busiestHour !== null ? `, busiest at ${hourLabel(stats.busiestHour)}` : ''}.`;

  return (
    <section className="flex flex-col gap-3.5 rounded-[20px] border border-[#232327] bg-[#0c0c0e] p-4 xl:gap-[18px] xl:rounded-3xl xl:p-[22px]">
      <div className="flex items-baseline justify-between gap-2">
        <h2 className="text-base font-semibold xl:text-lg">Today</h2>
        <span className="text-[13px] text-[#a1a1aa]">{dateFormat.format(now)}</span>
      </div>
      <div className="grid grid-cols-3 gap-2 xl:gap-3">
        <Stat value={stats.visits} label="Visits" />
        <Stat value={stats.messages} label="Messages" color="#34d399" />
        <Stat value={stats.replies} label={<>Replies<span className="hidden xl:inline"> sent</span></>} color="#38bdf8" />
      </div>
      <div>
        <div className="mb-2 hidden justify-between text-xs text-[#8b8b94] xl:flex">
          <span>Visits by hour</span>
          {stats.busiestHour !== null && <span>Busiest: {hourLabel(stats.busiestHour)}</span>}
        </div>
        <HourBars hours={stats.hours} height={56} label={summary} className="hidden xl:block" />
        <HourBars hours={stats.hours} height={36} label={summary} className="xl:hidden" />
      </div>
    </section>
  );
}
