'use client';

import { useMemo, type ReactNode } from 'react';
import { Bell, Mic, Radio, Sun, type LucideIcon } from 'lucide-react';
import type { VisitorSession } from '../lib/visitorSessions';
import { weekDays } from '../lib/activity';
import { plural, statsForDay } from '../lib/visits';
import CardTitle from './CardTitle';

const dateFormat = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric' });
const weekdayFormat = new Intl.DateTimeFormat('en-US', { weekday: 'short' });
const longDayFormat = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric' });

function Stat({ value, label, icon: Icon, color }: { value: number; label: ReactNode; icon: LucideIcon; color: string }) {
  return (
    <div>
      <p className="text-2xl font-bold tabular-nums tracking-[-0.02em] xl:text-[28px]" style={{ color }}>{value}</p>
      <p className="flex items-center gap-1.5 text-[13px] text-[#a1a1aa] xl:mt-0.5">
        <Icon aria-hidden="true" className="h-3.5 w-3.5 shrink-0" style={{ color }} />
        {label}
      </p>
    </div>
  );
}

/**
 * One bar per day for the past week, today last and solid. Days before the
 * loaded visits start are drawn dashed with no count.
 */
function WeekBars({ sessions, now, since }: { sessions: VisitorSession[]; now: number; since: number | null }) {
  const days = weekDays(sessions, now, since);
  const loaded = days.filter((day) => !day.notLoaded);
  const total = loaded.reduce((sum, day) => sum + day.count, 0);
  const max = Math.max(1, ...loaded.map((day) => day.count));
  const summary = `${plural(total, 'visit', 'visits')} in the past 7 days: ${days
    .map((day) => `${weekdayFormat.format(day.midnight)} ${day.notLoaded ? 'not loaded' : day.count}`)
    .join(', ')}.`;

  return (
    <div>
      <div className="mb-2 flex items-baseline justify-between text-[13px]">
        <span className="font-medium text-zinc-300">Past 7 Days</span>
        <span className="tabular-nums text-[#a1a1aa]">{plural(total, 'visit', 'visits')}</span>
      </div>
      <div role="img" aria-label={summary} className="grid grid-cols-7 gap-1.5 xl:gap-2">
        {days.map((day, index) => {
          const today = index === days.length - 1;
          const height = day.count ? Math.max(8, Math.round((day.count / max) * 100)) : 0;
          return (
            <div
              key={day.key}
              title={`${longDayFormat.format(day.midnight)}: ${day.notLoaded ? 'not loaded' : plural(day.count, 'visit', 'visits')}`}
              className="flex min-w-0 flex-col items-center gap-1"
            >
              <span className={`text-xs font-semibold tabular-nums ${day.count ? 'text-zinc-200' : 'text-[#8b8b94]'}`}>
                {day.notLoaded ? '–' : day.count}
              </span>
              <span className="flex h-9 w-full items-end xl:h-12">
                {day.notLoaded
                  ? <span className="h-[3px] w-full rounded-[3px] border border-dashed border-[#3f3f46]" />
                  : day.count
                    ? <span className="w-full rounded-[4px]" style={{ height: `${height}%`, background: today ? '#34d399' : 'rgba(52,211,153,0.5)' }} />
                    : <span className="h-[3px] w-full rounded-[3px] bg-[#26262b]" />}
              </span>
              <span className={`text-xs ${today ? 'font-semibold text-emerald-300' : 'text-[#a1a1aa]'}`}>
                {today ? 'Today' : weekdayFormat.format(day.midnight)}
              </span>
            </div>
          );
        })}
      </div>
    </div>
  );
}

/**
 * Today's visits, messages and replies, plus visits per day for the past
 * week. Replaces the clock card.
 */
export default function TodayCard({ sessions, now, since }: { sessions: VisitorSession[]; now: number; since: number | null }) {
  const stats = useMemo(() => statsForDay(sessions, now), [sessions, now]);

  return (
    <section className="flex flex-col gap-3.5 rounded-[20px] border border-[#232327] bg-[#0c0c0e] p-4 xl:gap-[18px] xl:rounded-3xl xl:p-[22px]">
      <div className="flex items-center justify-between gap-2">
        <CardTitle icon={Sun} tone="amber" size="responsive">Today</CardTitle>
        <span className="text-[13px] text-[#a1a1aa]">{dateFormat.format(now)}</span>
      </div>
      <div className="grid grid-cols-3 gap-2 xl:gap-3">
        <Stat value={stats.visits} label="Visits" icon={Bell} color="#f4f4f5" />
        <Stat value={stats.messages} label="Messages" icon={Mic} color="#34d399" />
        <Stat value={stats.replies} label={<>Replies<span className="hidden xl:inline"> sent</span></>} icon={Radio} color="#38bdf8" />
      </div>
      <WeekBars sessions={sessions} now={now} since={since} />
    </section>
  );
}
