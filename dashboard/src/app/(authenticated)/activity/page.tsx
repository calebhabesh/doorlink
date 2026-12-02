'use client';

import { useMemo, useRef, useState, type ReactNode } from 'react';
import { CalendarDays, Download, Search } from 'lucide-react';
import type { VisitorSession } from '../../../lib/visitorSessions';
import { useSessionContext } from '../../../context/SessionContext';
import { useNow } from '../../../lib/useNow';
import { useMediaQuery } from '../../../lib/useMediaQuery';
import {
  addLocalDays,
  coveredSince,
  filterCounts,
  formatDayRange,
  heatCalendar,
  matchesFilter,
  matchesSearch,
  rangeStart,
  startOfLocalDay,
  type ActivityFilter,
  type ActivityRange,
} from '../../../lib/activity';
import { groupByDay, localDayKey, plural } from '../../../lib/visits';
import MobileHeaderActions from '../../../components/MobileHeaderActions';
import { DayPill, ExportButton, FilterChips, RangeControl, SearchField } from '../../../components/ActivityControls';
import { HeatCalendarCard, TimeOfDayCard, WeekStrip } from '../../../components/ActivityCharts';
import { MobileVisitList, VisitTable, type ActivityGroup } from '../../../components/ActivityVisitList';

function csvCell(value: string | number) {
  const text = String(value);
  return /[",\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}

function downloadCsv(sessions: VisitorSession[], name: string) {
  const rows = sessions.map((session) => [
    session.sessionId,
    session.startedAt,
    session.status,
    session.pressCount,
    session.recordingCount,
    session.replies.length,
    session.latestImageKey ?? '',
  ]);
  const csv = [
    ['Session ID', 'Started At', 'Status', 'Presses', 'Visitor Recordings', 'Homeowner Replies', 'Latest Image'],
    ...rows,
  ].map((row) => row.map(csvCell).join(',')).join('\n');
  const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = `doorbell_sessions_${name}.csv`;
  link.click();
  URL.revokeObjectURL(url);
}

const pillDate = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric' });
/** "2026-11-30" -> local midnight of that day */
const dayKeyToMidnight = (key: string) => {
  const [year, month, day] = key.split('-').map(Number);
  return new Date(year, month - 1, day).getTime();
};

function Notice({ title, detail, children }: { title: string; detail?: string; children?: ReactNode }) {
  return (
    <div className="rounded-3xl border border-[#232327] bg-[#0c0c0e] px-6 py-12 text-center">
      <p className="text-[15px] font-semibold text-zinc-200">{title}</p>
      {detail && <p className="mx-auto mt-2 max-w-md text-sm text-[#a1a1aa]">{detail}</p>}
      {children}
    </div>
  );
}

const headerButton = 'grid h-11 w-11 place-items-center rounded-xl text-zinc-300 hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500';

export default function ActivityPage() {
  const {
    sessions,
    isLoadingSessions,
    sessionError,
    hasOlderSessions,
    isLoadingOlderSessions,
    loadOlderSessions,
    eventLogSearch: search,
    setEventLogSearch: setSearch,
    eventLogDate: day,
    setEventLogDate: setDay,
  } = useSessionContext();
  const now = useNow(30_000);
  const desktop = useMediaQuery('(min-width: 1280px)');
  const [range, setRange] = useState<ActivityRange>('30');
  const [filter, setFilter] = useState<ActivityFilter>('all');
  const [searchOpen, setSearchOpen] = useState(false);
  const dateInputRef = useRef<HTMLInputElement>(null);

  const since = coveredSince(sessions, hasOlderSessions);
  // Phones have no range control, so they list every loaded visit.
  const effectiveRange: ActivityRange = desktop ? range : 'all';

  const view = useMemo(() => {
    if (now === null) return null;
    const start = day ? dayKeyToMidnight(day) : rangeStart(effectiveRange, now);
    const scoped = day
      ? sessions.filter((session) => localDayKey(session.startedAt) === day)
      : start === null ? sessions : sessions.filter((session) => Date.parse(session.startedAt) >= start);
    const searched = scoped.filter((session) => matchesSearch(session, search));
    const shown = searched.filter((session) => matchesFilter(session, filter));

    const dayTotals = new Map(groupByDay(sessions, now).map((group) => [group.key, group]));
    const groups: ActivityGroup[] = groupByDay(shown, now).map((group) => ({
      ...group,
      totals: dayTotals.get(group.key) ?? group,
    }));

    return {
      start,
      shown,
      groups,
      counts: filterCounts(searched),
      calendar: heatCalendar(sessions, now, since),
    };
  }, [sessions, now, day, effectiveRange, search, filter, since]);

  const pickDay = (key: string) => setDay(day === key ? '' : key);
  const clearAll = () => {
    setSearch('');
    setDay('');
    setFilter('all');
  };
  const exportName = day || (effectiveRange === 'all' ? 'all' : `last_${effectiveRange}_days`);
  const exportCsv = () => downloadCsv(view?.shown ?? [], exportName);

  const openDatePicker = () => {
    const input = dateInputRef.current;
    if (!input) return;
    try {
      input.showPicker();
    } catch {
      input.focus();
      input.click();
    }
  };

  const mobileActions = (
    <MobileHeaderActions>
      <button type="button" onClick={() => setSearchOpen((open) => !open)} aria-label="Search visits" aria-expanded={searchOpen || Boolean(search)} className={headerButton}>
        <Search aria-hidden="true" className="h-5 w-5" />
      </button>
      <span className="relative">
        <button type="button" onClick={openDatePicker} aria-label="Jump to a date" className={headerButton}>
          <CalendarDays aria-hidden="true" className="h-5 w-5" />
        </button>
        <input
          ref={dateInputRef}
          type="date"
          tabIndex={-1}
          aria-hidden="true"
          value={day}
          max={now !== null ? localDayKey(now) : undefined}
          onChange={(event) => setDay(event.target.value)}
          className="pointer-events-none absolute inset-0 opacity-0 [color-scheme:dark]"
        />
      </span>
      <button type="button" onClick={exportCsv} aria-label="Export CSV" className={headerButton}>
        <Download aria-hidden="true" className="h-5 w-5" />
      </button>
    </MobileHeaderActions>
  );

  if (desktop === null || now === null || !view) {
    return <Notice title="Loading Visits…" />;
  }

  const hasNarrowing = Boolean(search || day || filter !== 'all');
  const dayLabel = day ? pillDate.format(new Date(dayKeyToMidnight(day))) : '';
  // Older visits could belong in this view only if it reaches back past what is loaded.
  const couldShowOlder = hasOlderSessions && since !== null && (view.start === null || view.start < since);

  const listState = (() => {
    if (sessions.length === 0) {
      if (isLoadingSessions) return <Notice title="Loading Visits…" />;
      if (sessionError) return <Notice title="Visit History Unavailable" detail="Cannot reach the gateway. Retrying automatically." />;
      return <Notice title="No Visits Yet" detail="Each doorbell press will be listed here." />;
    }
    if (view.shown.length === 0) {
      return (
        <Notice
          title={hasNarrowing ? 'No visits match this filter.' : 'No visits in this range.'}
          detail={couldShowOlder ? 'Older visits are not loaded yet.' : undefined}
        >
          {hasNarrowing && (
            <button type="button" onClick={clearAll} className="mt-4 h-10 rounded-[10px] border border-[#2c2c31] px-4 text-sm font-semibold text-zinc-200 hover:bg-[#151518] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500">
              Clear search and filters
            </button>
          )}
        </Notice>
      );
    }
    return null;
  })();

  const shownDays = view.shown.length > 0
    ? formatDayRange(Date.parse(view.shown.at(-1)!.startedAt), Date.parse(view.shown[0].startedAt))
    : '';
  const footerText = view.shown.length > 0
    ? `Showing ${plural(view.shown.length, 'visit', 'visits')} · ${shownDays}${couldShowOlder ? ' · older visits not loaded' : ''}`
    : '';
  const loadOlderButton = couldShowOlder && (
    <button
      type="button"
      onClick={() => void loadOlderSessions()}
      disabled={isLoadingOlderSessions}
      className="h-10 rounded-[10px] border border-[#2c2c31] px-4 text-sm font-semibold text-zinc-200 transition-colors hover:bg-[#151518] disabled:text-[#8b8b94] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
    >
      {isLoadingOlderSessions ? 'Loading…' : 'Load older visits'}
    </button>
  );

  if (!desktop) {
    return (
      <div className="mx-auto flex w-full max-w-3xl flex-col">
        {mobileActions}
        {(searchOpen || search) && (
          <SearchField value={search} onChange={setSearch} autoFocus={searchOpen && !search} onClose={() => setSearchOpen(false)} className="mb-3.5" />
        )}
        <WeekStrip sessions={sessions} now={now} since={since} selectedDay={day} onPickDay={pickDay} />
        <FilterChips value={filter} counts={view.counts} onChange={setFilter} variant="mobile" />
        {day && dayKeyToMidnight(day) < addLocalDays(startOfLocalDay(now), -6) && (
          <div className="pb-3"><DayPill label={dayLabel} onClear={() => setDay('')} /></div>
        )}
        {listState ?? <MobileVisitList groups={view.groups} now={now} collapse={filter === 'all'} />}
        {(footerText || loadOlderButton) && (
          <div className="flex flex-col items-center gap-3 pb-2 pt-1 text-center">
            {footerText && <p className="text-[13px] text-[#a1a1aa]">{footerText}</p>}
            {loadOlderButton}
          </div>
        )}
      </div>
    );
  }

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center gap-3">
        <SearchField value={search} onChange={setSearch} className="max-w-[360px] flex-[1_1_260px]" />
        {day
          ? <DayPill label={dayLabel} onClear={() => setDay('')} />
          : <RangeControl value={range} onChange={setRange} />}
        <FilterChips value={filter} counts={view.counts} onChange={setFilter} variant="desktop" />
        <span className="ml-auto"><ExportButton onClick={exportCsv} /></span>
      </div>

      <div className="flex flex-wrap items-start gap-6">
        <aside className="flex min-w-0 max-w-[380px] flex-[1_1_320px] flex-col gap-6">
          <HeatCalendarCard
            calendar={view.calendar}
            now={now}
            selectedDay={day}
            onPickDay={pickDay}
            onLoadOlder={() => void loadOlderSessions()}
            loadingOlder={isLoadingOlderSessions}
          />
          <TimeOfDayCard calendar={view.calendar} now={now} />
        </aside>

        {listState
          ? <div className="min-w-0 flex-[999_1_560px]">{listState}{loadOlderButton && <div className="mt-4 flex justify-center">{loadOlderButton}</div>}</div>
          : (
            <VisitTable
              groups={view.groups}
              now={now}
              collapse={filter === 'all'}
              footer={(
                <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5">
                  <span className="text-[13px] text-[#a1a1aa]">{footerText}</span>
                  {loadOlderButton}
                </div>
              )}
            />
          )}
      </div>
    </div>
  );
}
