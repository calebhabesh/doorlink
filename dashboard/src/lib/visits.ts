import type { VisitorSession } from './visitorSessions';
import { formatShortTime, isSameLocalDay } from './dateFormat';

/**
 * A visit is live while the gateway still has it ACTIVE and the doorbell is
 * still listening (endsAt in the future). Same rule that gates Hold to talk.
 */
export function isSessionLive(session: VisitorSession, now: number): boolean {
  return session.status === 'ACTIVE' && Date.parse(session.endsAt) > now;
}

export function findLiveSession(sessions: VisitorSession[], now: number | null): VisitorSession | null {
  if (now === null) return null;
  return sessions.find((session) => isSessionLive(session, now)) ?? null;
}

/** The full-page visit view. */
export const visitHref = (session: Pick<VisitorSession, 'sessionId'>) => `/visits/${encodeURIComponent(session.sessionId)}`;

/**
 * startedAt to when the visit ended: closedAt, or endsAt for a visit that
 * timed out without one (the same time the Ended pill shows), or
 * lastActivityAt while it is still live.
 */
export function visitLengthMs(session: VisitorSession): number {
  const end = Date.parse(session.closedAt
    ?? (isSessionLive(session, Date.now()) ? session.lastActivityAt : session.endsAt));
  return Math.max(0, end - Date.parse(session.startedAt));
}

/** The visitor left a message and nobody replied. */
export function isUnanswered(session: VisitorSession): boolean {
  return session.recordingCount > 0 && session.replies.length === 0;
}

/**
 * What a visit's colour and icon show in lists: a message still waiting for a
 * reply (amber), a visit you replied to (sky), or presses only (grey).
 */
export type VisitKind = 'unanswered' | 'replied' | 'press';

export function visitKind(session: VisitorSession): VisitKind {
  if (isUnanswered(session)) return 'unanswered';
  if (session.replies.length > 0) return 'replied';
  return 'press';
}

/** One press, no message, no reply. */
export function isPressOnly(session: VisitorSession): boolean {
  return session.pressCount <= 1 && session.recordingCount === 0 && session.replies.length === 0;
}

export function photoCount(session: VisitorSession): number {
  return new Set(session.presses.flatMap((press) => (press.imageKey ? [press.imageKey] : []))).size;
}

export const plural = (count: number, one: string, many: string) => `${count} ${count === 1 ? one : many}`;

/** 64 s -> "1 min 4 s"; 45 s -> "45 s"; 3 h 57 min 18 s -> "3 h 57 min" */
export function formatLength(ms: number): string {
  const total = Math.round(ms / 1000);
  if (total >= 3600) {
    const hours = Math.floor(total / 3600);
    const rest = Math.floor((total % 3600) / 60);
    return rest === 0 ? `${hours} h` : `${hours} h ${rest} min`;
  }
  const minutes = Math.floor(total / 60);
  const seconds = total % 60;
  if (minutes === 0) return `${seconds} s`;
  return seconds === 0 ? `${minutes} min` : `${minutes} min ${seconds} s`;
}

/** 64 s -> "1:04" */
export function formatClockLength(ms: number): string {
  const total = Math.round(ms / 1000);
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

/** "Now", "1 min ago", "4 hr ago". Callers only show it for today's visits. */
export function formatRelative(iso: string, now: number): string {
  const minutes = Math.floor((now - Date.parse(iso)) / 60_000);
  if (minutes < 1) return 'Just now';
  if (minutes < 60) return `${minutes} min ago`;
  return `${Math.floor(minutes / 60)} hr ago`;
}

// ---------------------------------------------------------------------------
// Day grouping

export interface DayGroup {
  key: string;
  /** "Today", "Yesterday", a weekday within the last week, else "Nov 20" */
  title: string;
  /** Shown beside the title: "Tue, Dec 1" after Today or Yesterday, "Nov 29" after a weekday, "Friday" after a date. */
  shortDate: string;
  /** "Tuesday, December 1" */
  longDate: string;
  sessions: VisitorSession[];
  visits: number;
  messages: number;
  replies: number;
}

const shortDateFormat = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric' });
const longDateFormat = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric' });
const weekdayFormat = new Intl.DateTimeFormat('en-US', { weekday: 'long' });
const monthDayFormat = new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric' });

export function localDayKey(value: string | number | Date): string {
  const date = new Date(value);
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

function startOfLocalDay(value: number): number {
  const date = new Date(value);
  date.setHours(0, 0, 0, 0);
  return date.getTime();
}

export function dayTitle(value: string | number | Date, now: number): string {
  const daysAgo = Math.round((startOfLocalDay(now) - startOfLocalDay(new Date(value).getTime())) / 86_400_000);
  if (daysAgo === 0) return 'Today';
  if (daysAgo === 1) return 'Yesterday';
  if (daysAgo > 1 && daysAgo < 7) return weekdayFormat.format(new Date(value));
  return monthDayFormat.format(new Date(value));
}

/** "Today, Dec 2", "Yesterday, Dec 1", else "Mon, Nov 30". */
export function visitDayLabel(value: string | number | Date, now: number): string {
  const title = dayTitle(value, now);
  const date = new Date(value);
  return title === 'Today' || title === 'Yesterday' ? `${title}, ${monthDayFormat.format(date)}` : shortDateFormat.format(date);
}

function secondaryDate(title: string, date: Date): string {
  if (title === 'Today' || title === 'Yesterday') return shortDateFormat.format(date);
  if (title === weekdayFormat.format(date)) return monthDayFormat.format(date);
  return weekdayFormat.format(date);
}

/** Sessions must be newest first, as SessionContext keeps them. */
export function groupByDay(sessions: VisitorSession[], now: number): DayGroup[] {
  const groups: DayGroup[] = [];
  for (const session of sessions) {
    const key = localDayKey(session.startedAt);
    let group = groups.at(-1);
    if (!group || group.key !== key) {
      const date = new Date(session.startedAt);
      const title = dayTitle(date, now);
      group = {
        key,
        title,
        shortDate: secondaryDate(title, date),
        longDate: longDateFormat.format(date),
        sessions: [],
        visits: 0,
        messages: 0,
        replies: 0,
      };
      groups.push(group);
    }
    group.sessions.push(session);
    group.visits += 1;
    group.messages += session.recordingCount;
    group.replies += session.replies.length;
  }
  return groups;
}

/** "8 visits · 2 messages · 5 replies", leaving out zero counts after visits. */
export function daySummary(group: Pick<DayGroup, 'visits' | 'messages' | 'replies'>, withConversation = false): string {
  const parts = [plural(group.visits, 'visit', 'visits')];
  if (withConversation && group.messages) parts.push(plural(group.messages, 'message', 'messages'));
  if (withConversation && group.replies) parts.push(plural(group.replies, 'reply', 'replies'));
  return parts.join(' · ');
}

// ---------------------------------------------------------------------------
// Bursts: someone pressing again and again, each press its own short visit.

export const BURST_MIN_VISITS = 3;
export const BURST_MAX_GAP_MS = 5 * 60_000;

export type VisitRow =
  | { kind: 'visit'; session: VisitorSession }
  | { kind: 'burst'; key: string; sessions: VisitorSession[] };

/** "6:26 – 6:33 PM" for a burst (newest first). */
export function burstRange(sessions: VisitorSession[]): string {
  const first = formatShortTime(sessions.at(-1)!.startedAt);
  const last = formatShortTime(sessions[0].startedAt);
  return first === last ? first : `${first.replace(/ [AP]M$/, '')} – ${last}`;
}

/**
 * Collapses runs of 3 or more consecutive press-only visits, each starting
 * within 5 minutes of the one before, into one burst row. A live visit never
 * joins a burst. Sessions must be newest first.
 */
export function collapseBursts(sessions: VisitorSession[], now: number | null): VisitRow[] {
  const rows: VisitRow[] = [];
  let run: VisitorSession[] = [];

  const flush = () => {
    if (run.length >= BURST_MIN_VISITS) {
      rows.push({ kind: 'burst', key: `burst-${run[0].sessionId}`, sessions: run });
    } else {
      rows.push(...run.map((session) => ({ kind: 'visit' as const, session })));
    }
    run = [];
  };

  for (const session of sessions) {
    const eligible = isPressOnly(session) && !(now !== null && isSessionLive(session, now));
    const previous = run.at(-1);
    const closeEnough = previous
      && Date.parse(previous.startedAt) - Date.parse(session.startedAt) <= BURST_MAX_GAP_MS
      && localDayKey(previous.startedAt) === localDayKey(session.startedAt);
    if (eligible && (!previous || closeEnough)) {
      run.push(session);
      continue;
    }
    flush();
    if (eligible) run.push(session);
    else rows.push({ kind: 'visit', session });
  }
  flush();
  return rows;
}

// ---------------------------------------------------------------------------
// Hour-of-day counts

export interface HourBar {
  hour: number;
  count: number;
}

export function visitsByHour(sessions: VisitorSession[]): HourBar[] {
  const counts = new Array<number>(24).fill(0);
  for (const session of sessions) counts[new Date(session.startedAt).getHours()] += 1;
  return counts.map((count, hour) => ({ hour, count }));
}

/** 0 -> "12 AM", 18 -> "6 PM" */
export function hourLabel(hour: number): string {
  return `${hour % 12 === 0 ? 12 : hour % 12} ${hour < 12 ? 'AM' : 'PM'}`;
}

export interface DayStats {
  visits: number;
  messages: number;
  replies: number;
  hours: HourBar[];
  busiestHour: number | null;
}

export function statsForDay(sessions: VisitorSession[], day: number): DayStats {
  const today = sessions.filter((session) => isSameLocalDay(session.startedAt, day));
  const hours = visitsByHour(today);
  const max = Math.max(0, ...hours.map((bar) => bar.count));
  return {
    visits: today.length,
    messages: today.reduce((total, session) => total + session.recordingCount, 0),
    replies: today.reduce((total, session) => total + session.replies.length, 0),
    hours,
    busiestHour: max > 0 ? hours.findIndex((bar) => bar.count === max) : null,
  };
}

// ---------------------------------------------------------------------------
// Visit page heading

/** "6:40 PM Visit" and "Today · live" / "Mon, Nov 30 · ended" for the visit page headers. */
export function visitHeading(session: VisitorSession, now: number): { title: string; status: string; live: boolean } {
  const live = isSessionLive(session, now);
  const date = new Date(session.startedAt);
  const title = dayTitle(date, now);
  const day = title === 'Today' || title === 'Yesterday' ? title : shortDateFormat.format(date);
  return { title: `${formatShortTime(date)} Visit`, status: `${day} · ${live ? 'live' : 'ended'}`, live };
}
