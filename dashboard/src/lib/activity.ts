import type { VisitorSession } from './visitorSessions';
import { formatShortTime } from './dateFormat';
import { hourLabel, isUnanswered, localDayKey, visitsByHour, type HourBar } from './visits';

export type ActivityRange = '7' | '30' | 'all';
export type ActivityFilter = 'all' | 'messages' | 'replies' | 'unanswered';

export function startOfLocalDay(value: number): number {
  const date = new Date(value);
  date.setHours(0, 0, 0, 0);
  return date.getTime();
}

/** Midnight `days` calendar days before the given midnight (DST-safe). */
export function addLocalDays(midnight: number, days: number): number {
  const date = new Date(midnight);
  date.setDate(date.getDate() + days);
  return date.getTime();
}

/** First midnight inside the range, or null for All. 7 days = today and the 6 days before. */
export function rangeStart(range: ActivityRange, now: number): number | null {
  if (range === 'all') return null;
  return addLocalDays(startOfLocalDay(now), -(Number(range) - 1));
}

export function matchesFilter(session: VisitorSession, filter: ActivityFilter): boolean {
  if (filter === 'messages') return session.recordingCount > 0;
  if (filter === 'replies') return session.replies.length > 0;
  if (filter === 'unanswered') return isUnanswered(session);
  return true;
}

export function filterCounts(sessions: VisitorSession[]): Record<ActivityFilter, number> {
  return {
    all: sessions.length,
    messages: sessions.filter((session) => matchesFilter(session, 'messages')).length,
    replies: sessions.filter((session) => matchesFilter(session, 'replies')).length,
    unanswered: sessions.filter((session) => matchesFilter(session, 'unanswered')).length,
  };
}

const searchDateFormat = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric' });
const searchShortDateFormat = new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric' });

/**
 * Visits carry no text yet, so search matches what a person can type about
 * one: the day ("nov 30", "tuesday"), the time ("6:40"), a kind of visit
 * ("message", "reply", "unanswered") or the session ID.
 */
export function matchesSearch(session: VisitorSession, query: string): boolean {
  const words = query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  if (words.length === 0) return true;
  const started = new Date(session.startedAt);
  const haystack = [
    session.sessionId,
    searchDateFormat.format(started),
    searchShortDateFormat.format(started),
    formatShortTime(started),
    session.recordingCount > 0 ? 'message messages voice' : '',
    session.replies.length > 0 ? 'reply replies' : '',
    isUnanswered(session) ? 'unanswered' : '',
    session.pressCount > 1 ? `${session.pressCount} presses` : 'press only',
    ...session.presses.map((press) => press.eventType.replaceAll('_', ' ')),
  ].join(' ').toLowerCase();
  return words.every((word) => haystack.includes(word));
}

// ---------------------------------------------------------------------------
// What the loaded sessions cover

/**
 * SessionContext loads only the newest visits. Returns the earliest moment
 * the loaded list is complete from: null when every saved visit is loaded,
 * otherwise the oldest loaded visit's start (null too while nothing is loaded).
 */
export function coveredSince(sessions: VisitorSession[], hasOlder: boolean): number | null {
  const oldest = sessions.at(-1);
  return hasOlder && oldest ? Date.parse(oldest.startedAt) : null;
}

// ---------------------------------------------------------------------------
// Heat calendar

export interface HeatDay {
  key: string;
  midnight: number;
  dayOfMonth: number;
  count: number;
  /** Before the 30-day window: drawn blank to fill the first week. */
  outside: boolean;
  /** After today. */
  future: boolean;
  /** Inside the window but older than the loaded visits. */
  notLoaded: boolean;
  today: boolean;
}

export interface HeatCalendar {
  days: HeatDay[];
  windowStart: number;
  /** Where the counted data starts: windowStart, or later when older visits are not loaded. */
  dataStart: number;
  partial: boolean;
  sessions: VisitorSession[];
}

export const HEAT_WINDOW_DAYS = 30;

/** Monday-first weeks covering the last 30 days, today included. */
export function heatCalendar(sessions: VisitorSession[], now: number, since: number | null): HeatCalendar {
  const today = startOfLocalDay(now);
  const windowStart = addLocalDays(today, -(HEAT_WINDOW_DAYS - 1));
  const sinceDay = since === null ? null : startOfLocalDay(since);
  const partial = sinceDay !== null && sinceDay > windowStart;
  const dataStart = partial ? sinceDay! : windowStart;

  const inWindow = sessions.filter((session) => Date.parse(session.startedAt) >= windowStart);
  const counts = new Map<string, number>();
  for (const session of inWindow) {
    const key = localDayKey(session.startedAt);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }

  const mondayOffset = (new Date(windowStart).getDay() + 6) % 7;
  const sundayOffset = (7 - new Date(today).getDay()) % 7;
  const first = addLocalDays(windowStart, -mondayOffset);
  const last = addLocalDays(today, sundayOffset);

  const days: HeatDay[] = [];
  for (let midnight = first; midnight <= last; midnight = addLocalDays(midnight, 1)) {
    const key = localDayKey(midnight);
    days.push({
      key,
      midnight,
      dayOfMonth: new Date(midnight).getDate(),
      count: counts.get(key) ?? 0,
      outside: midnight < windowStart,
      future: midnight > today,
      notLoaded: midnight >= windowStart && midnight < dataStart,
      today: midnight === today,
    });
  }
  return { days, windowStart, dataStart, partial, sessions: inWindow };
}

/** The last seven days, oldest first, for the mobile week strip. */
export function weekDays(sessions: VisitorSession[], now: number, since: number | null) {
  const today = startOfLocalDay(now);
  const sinceDay = since === null ? null : startOfLocalDay(since);
  const counts = new Map<string, number>();
  for (const session of sessions) {
    const key = localDayKey(session.startedAt);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  return Array.from({ length: 7 }, (_, index) => {
    const midnight = addLocalDays(today, index - 6);
    const key = localDayKey(midnight);
    return {
      key,
      midnight,
      count: counts.get(key) ?? 0,
      notLoaded: sinceDay !== null && midnight < sinceDay,
    };
  });
}

/** Background shade for a day with `count` visits; same steps as the legend. */
export function heatShade(count: number): string {
  if (count === 0) return '#18181b';
  if (count === 1) return 'rgba(52,211,153,0.22)';
  if (count === 2) return 'rgba(52,211,153,0.45)';
  if (count <= 4) return 'rgba(52,211,153,0.7)';
  return '#34d399';
}

// ---------------------------------------------------------------------------
// Time of day

export interface TimeOfDay {
  hours: HourBar[];
  /** First hour of the busiest two-hour stretch, or null when there are too few visits to call one. */
  busiestStart: number | null;
  total: number;
}

export const TIME_OF_DAY_MIN_VISITS = 3;

export function timeOfDay(sessions: VisitorSession[]): TimeOfDay {
  const hours = visitsByHour(sessions);
  let busiestStart: number | null = null;
  let best = 0;
  for (let hour = 0; hour < 23; hour += 1) {
    const pair = hours[hour].count + hours[hour + 1].count;
    if (pair > best) {
      best = pair;
      busiestStart = hour;
    }
  }
  return {
    hours,
    busiestStart: sessions.length >= TIME_OF_DAY_MIN_VISITS ? busiestStart : null,
    total: sessions.length,
  };
}

/** 17 -> "5 and 7 PM"; 11 -> "11 AM and 1 PM" */
export function twoHourLabel(start: number): string {
  const end = (start + 2) % 24;
  const from = hourLabel(start);
  const to = end === 0 ? '12 AM' : hourLabel(end);
  return from.slice(-2) === to.slice(-2) ? `${from.slice(0, -3)} and ${to}` : `${from} and ${to}`;
}

const rangeDayFormat = new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric' });

/** "Nov 2 – Dec 1", or "Dec 1" for one day. */
export function formatDayRange(from: number, to: number): string {
  const left = rangeDayFormat.format(new Date(from));
  const right = rangeDayFormat.format(new Date(to));
  return left === right ? right : `${left} – ${right}`;
}
