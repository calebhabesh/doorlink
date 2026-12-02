'use client';

import type { VisitorSession } from '../lib/visitorSessions';
import {
  formatDayRange,
  heatShade,
  timeOfDay,
  twoHourLabel,
  weekDays,
  type HeatCalendar,
} from '../lib/activity';
import { plural } from '../lib/visits';
import { CalendarDays, Clock } from 'lucide-react';
import CardTitle from './CardTitle';
import HourBars from './HourBars';

const WEEKDAYS = ['M', 'T', 'W', 'T', 'F', 'S', 'S'];
const ariaDate = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
const weekdayShort = new Intl.DateTimeFormat('en-US', { weekday: 'narrow' });

function LoadOlderNote({ since, onLoadOlder, loading }: { since: number; onLoadOlder: () => void; loading: boolean }) {
  return (
    <p className="text-[13px] text-[#a1a1aa]">
      Visits before {formatDayRange(since, since)} aren&apos;t loaded.{' '}
      <button
        type="button"
        onClick={onLoadOlder}
        disabled={loading}
        className="font-medium text-emerald-300 underline-offset-2 hover:text-emerald-200 hover:underline disabled:text-[#8b8b94] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
      >
        {loading ? 'Loading…' : 'Load older'}
      </button>
    </p>
  );
}

/** Last 30 days as a Monday-first heat grid, with totals. Days pick the table's day. */
export function HeatCalendarCard({
  calendar,
  now,
  selectedDay,
  onPickDay,
  onLoadOlder,
  loadingOlder,
}: {
  calendar: HeatCalendar;
  now: number;
  selectedDay: string;
  onPickDay: (key: string) => void;
  onLoadOlder: () => void;
  loadingOlder: boolean;
}) {
  const { sessions } = calendar;
  const messages = sessions.reduce((total, session) => total + session.recordingCount, 0);
  const replies = sessions.reduce((total, session) => total + session.replies.length, 0);

  return (
    <section className="flex flex-col gap-4 rounded-3xl border border-[#232327] bg-[#0c0c0e] p-[22px]">
      <div className="flex items-center justify-between gap-2">
        <CardTitle icon={CalendarDays} tone="emerald">Last 30 Days</CardTitle>
        <span className="text-[13px] tabular-nums text-[#a1a1aa]">{formatDayRange(calendar.dataStart, now)}</span>
      </div>

      <div className="grid grid-cols-7 gap-1.5">
        {WEEKDAYS.map((day, index) => (
          <span key={index} aria-hidden="true" className="pb-0.5 text-center text-xs font-semibold text-[#8b8b94]">{day}</span>
        ))}
        {calendar.days.map((day) => {
          if (day.outside) return <span key={day.key} aria-hidden="true" />;
          const selected = day.key === selectedDay;
          const date = ariaDate.format(new Date(day.midnight));
          if (day.future || day.notLoaded) {
            return (
              <span
                key={day.key}
                aria-label={day.future ? undefined : `${date}: not loaded`}
                aria-hidden={day.future ? true : undefined}
                className="grid aspect-square place-items-center rounded-[10px] border border-dashed border-[#232327] text-[13px] font-semibold tabular-nums text-[#52525b]"
              >
                {day.dayOfMonth}
              </span>
            );
          }
          return (
            <button
              key={day.key}
              type="button"
              onClick={() => onPickDay(day.key)}
              aria-pressed={selected}
              aria-label={`${date}${day.today ? ' (today)' : ''}: ${plural(day.count, 'visit', 'visits')}`}
              className={`grid aspect-square place-items-center rounded-[10px] border-2 text-[13px] font-semibold tabular-nums transition-[filter] hover:brightness-125 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400 focus-visible:ring-offset-2 focus-visible:ring-offset-[#0c0c0e] ${
                selected ? 'border-emerald-300' : day.today ? 'border-zinc-100' : 'border-transparent'
              } ${day.count > 4 ? 'text-[#03271b]' : 'text-zinc-200'}`}
              style={{ background: heatShade(day.count) }}
            >
              {day.dayOfMonth}
            </button>
          );
        })}
      </div>

      <div aria-hidden="true" className="flex items-center justify-end gap-1.5 text-xs text-[#8b8b94]">
        Fewer
        {[0, 1, 2, 3, 5].map((count) => <span key={count} className="h-3 w-3 rounded-[3px]" style={{ background: heatShade(count) }} />)}
        More
      </div>

      {calendar.partial && <LoadOlderNote since={calendar.dataStart} onLoadOlder={onLoadOlder} loading={loadingOlder} />}

      <div className="grid grid-cols-3 gap-3 border-t border-[#1f1f23] pt-3.5">
        <div><p className="text-2xl font-bold tabular-nums">{sessions.length}</p><p className="mt-0.5 text-[13px] text-[#a1a1aa]">{sessions.length === 1 ? 'Visit' : 'Visits'}</p></div>
        <div><p className="text-2xl font-bold tabular-nums text-emerald-400">{messages}</p><p className="mt-0.5 text-[13px] text-[#a1a1aa]">{messages === 1 ? 'Message' : 'Messages'}</p></div>
        <div><p className="text-2xl font-bold tabular-nums text-sky-400">{replies}</p><p className="mt-0.5 text-[13px] text-[#a1a1aa]">{replies === 1 ? 'Reply' : 'Replies'}</p></div>
      </div>
    </section>
  );
}

/** Visits by hour over the heat calendar's sessions, with the busiest two hours called out. */
export function TimeOfDayCard({ calendar, now }: { calendar: HeatCalendar; now: number }) {
  const tod = timeOfDay(calendar.sessions);
  const highlight = tod.busiestStart === null ? [] : [tod.busiestStart, tod.busiestStart + 1];
  const rangeLabel = calendar.partial ? formatDayRange(calendar.dataStart, now) : 'Last 30 days';
  const sentence = tod.busiestStart !== null
    ? `Most visits arrive between ${twoHourLabel(tod.busiestStart)}.`
    : tod.total === 0 ? 'No visits in this period.' : 'Too few visits yet to show a pattern.';

  return (
    <section className="flex flex-col gap-3 rounded-3xl border border-[#232327] bg-[#0c0c0e] p-[22px]">
      <div className="flex items-center justify-between gap-2">
        <CardTitle icon={Clock} tone="amber">Time of Day</CardTitle>
        <span className="text-[13px] tabular-nums text-[#a1a1aa]">{rangeLabel}</span>
      </div>
      <p className="text-sm text-zinc-300">
        {tod.busiestStart !== null
          ? <>Most visits arrive between <strong className="font-semibold">{twoHourLabel(tod.busiestStart)}</strong>.</>
          : sentence}
      </p>
      <HourBars
        hours={tod.hours}
        height={72}
        highlight={highlight}
        label={`Visits by hour of day, ${calendar.partial ? rangeLabel : 'last 30 days'}. ${sentence}`}
      />
    </section>
  );
}

/** Mobile: the last seven days as buttons that pick a day. */
export function WeekStrip({
  sessions,
  now,
  since,
  selectedDay,
  onPickDay,
}: {
  sessions: VisitorSession[];
  now: number;
  since: number | null;
  selectedDay: string;
  onPickDay: (key: string) => void;
}) {
  const days = weekDays(sessions, now, since);
  const total = days.reduce((sum, day) => sum + day.count, 0);
  const partial = days[0].notLoaded;
  const firstLoaded = days.find((day) => !day.notLoaded) ?? days.at(-1)!;

  return (
    <section aria-label="This Week" className="flex flex-col gap-2.5 pb-1.5">
      <div className="flex items-baseline justify-between gap-2">
        <span className="text-sm font-semibold">This Week · <span className="tabular-nums">{plural(total, 'visit', 'visits')}</span></span>
        <span className="text-[13px] tabular-nums text-[#a1a1aa]">{formatDayRange(partial ? firstLoaded.midnight : days[0].midnight, now)}</span>
      </div>
      <div className="grid grid-cols-7 gap-1.5">
        {days.map((day) => {
          const on = day.key === selectedDay;
          const date = new Date(day.midnight);
          const label = `${ariaDate.format(date)}: ${day.notLoaded ? 'not loaded' : plural(day.count, 'visit', 'visits')}`;
          return (
            <button
              key={day.key}
              type="button"
              disabled={day.notLoaded}
              onClick={() => onPickDay(day.key)}
              aria-pressed={on}
              aria-label={label}
              className={`flex h-[72px] flex-col items-center justify-center gap-[3px] rounded-[14px] border text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 disabled:border-dashed disabled:text-[#52525b] ${
                on ? 'border-emerald-400/60 bg-emerald-400/[0.14]' : 'border-[#232327] bg-[#0c0c0e]'
              }`}
            >
              <span className={`text-xs font-medium ${on ? 'text-emerald-300' : day.notLoaded ? '' : 'text-[#a1a1aa]'}`}>{weekdayShort.format(date)}</span>
              <span className="text-[17px] font-semibold tabular-nums">{date.getDate()}</span>
              <span aria-hidden="true" className="flex h-1.5 items-center gap-0.5">
                {Array.from({ length: Math.min(day.count, 3) }, (_, index) => <span key={index} className="h-[5px] w-[5px] rounded-full bg-emerald-400" />)}
              </span>
            </button>
          );
        })}
      </div>
    </section>
  );
}
