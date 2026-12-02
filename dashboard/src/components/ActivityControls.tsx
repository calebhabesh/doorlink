'use client';

import { Download, Search, X } from 'lucide-react';
import type { ActivityFilter, ActivityRange } from '../lib/activity';

const RANGES: Array<{ id: ActivityRange; label: string }> = [
  { id: '7', label: '7 days' },
  { id: '30', label: '30 days' },
  { id: 'all', label: 'All' },
];

export function RangeControl({ value, onChange }: { value: ActivityRange; onChange: (range: ActivityRange) => void }) {
  return (
    <div role="group" aria-label="Date range" className="flex gap-0.5 rounded-xl border border-[#2c2c31] bg-[#0c0c0e] p-[3px]">
      {RANGES.map((range) => {
        const on = range.id === value;
        return (
          <button
            key={range.id}
            type="button"
            onClick={() => onChange(range.id)}
            aria-pressed={on}
            className={`h-9 rounded-[9px] px-3.5 text-sm font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 ${
              on ? 'bg-[#232327] text-zinc-100' : 'text-[#a1a1aa] hover:text-zinc-100'
            }`}
          >
            {range.label}
          </button>
        );
      })}
    </div>
  );
}

const FILTER_LABELS: Record<ActivityFilter, { long: string; short: string }> = {
  all: { long: 'All visits', short: 'All' },
  messages: { long: 'With messages', short: 'Messages' },
  replies: { long: 'With replies', short: 'Replies' },
  unanswered: { long: 'Unanswered', short: 'Unanswered' },
};

/**
 * All / With messages / With replies / Unanswered, each with its count.
 * Picking the active chip again goes back to All.
 */
export function FilterChips({
  value,
  counts,
  onChange,
  variant,
}: {
  value: ActivityFilter;
  counts: Record<ActivityFilter, number>;
  onChange: (filter: ActivityFilter) => void;
  variant: 'desktop' | 'mobile';
}) {
  return (
    <div
      role="group"
      aria-label="Show"
      className={variant === 'mobile'
        ? '-mx-4 flex gap-2 overflow-x-auto px-4 pb-3 pt-2 [scrollbar-width:none] sm:-mx-6 sm:px-6 [&::-webkit-scrollbar]:hidden'
        : 'flex flex-wrap gap-2'}
    >
      {(Object.keys(FILTER_LABELS) as ActivityFilter[]).map((id) => {
        const on = id === value;
        const warn = id === 'unanswered';
        const tone = on
          ? warn ? 'border-amber-400/50 bg-amber-400/[0.12] text-amber-300' : 'border-emerald-400/50 bg-emerald-400/[0.12] text-emerald-300'
          : 'border-[#2c2c31] bg-[#0c0c0e] text-zinc-300 hover:border-zinc-600';
        return (
          <button
            key={id}
            type="button"
            onClick={() => onChange(on && id !== 'all' ? 'all' : id)}
            aria-pressed={on}
            className={`inline-flex shrink-0 items-center gap-2 rounded-full border px-3.5 text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 ${
              variant === 'mobile' ? 'h-11' : 'h-10'
            } ${tone}`}
          >
            {variant === 'mobile' ? FILTER_LABELS[id].short : FILTER_LABELS[id].long}
            <span className={`rounded-full px-[7px] py-0.5 text-xs font-semibold tabular-nums ${
              warn ? 'bg-amber-400/15 text-amber-300' : 'bg-[#1f1f23] text-[#a1a1aa]'
            }`}>
              {counts[id]}
            </span>
          </button>
        );
      })}
    </div>
  );
}

export function SearchField({
  value,
  onChange,
  autoFocus = false,
  onClose,
  className = '',
}: {
  value: string;
  onChange: (value: string) => void;
  autoFocus?: boolean;
  /** Mobile: a close button that also clears the search. */
  onClose?: () => void;
  className?: string;
}) {
  return (
    <label className={`flex h-11 items-center gap-2.5 rounded-xl border border-[#2c2c31] bg-[#0c0c0e] px-3.5 text-[#8b8b94] focus-within:border-emerald-500 ${className}`}>
      <Search aria-hidden="true" className="h-4 w-4 shrink-0" />
      <span className="sr-only">Search visits by day, time, kind of visit or session ID</span>
      <input
        type="search"
        value={value}
        onChange={(event) => onChange(event.target.value)}
        autoFocus={autoFocus}
        placeholder="Search day, time or ID"
        className="min-w-0 flex-1 bg-transparent text-sm text-zinc-100 outline-none placeholder:text-[#8b8b94] [&::-webkit-search-cancel-button]:hidden"
      />
      {(value || onClose) && (
        <button
          type="button"
          onClick={() => {
            onChange('');
            onClose?.();
          }}
          aria-label={onClose ? 'Close search' : 'Clear search'}
          className="-mr-2 grid h-9 w-9 shrink-0 place-items-center rounded-lg text-zinc-400 hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
        >
          <X aria-hidden="true" className="h-4 w-4" />
        </button>
      )}
    </label>
  );
}

export function ExportButton({ onClick }: { onClick: () => void }) {
  return (
    <button
      type="button"
      onClick={onClick}
      className="inline-flex h-11 items-center gap-2 rounded-xl border border-[#2c2c31] bg-[#0c0c0e] px-[18px] text-sm font-semibold text-zinc-200 transition-colors hover:bg-[#151518] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
    >
      <Download aria-hidden="true" className="h-4 w-4 text-emerald-400" />
      Export CSV
    </button>
  );
}

/** "Showing Nov 30" with a remove button, while a single day is picked. */
export function DayPill({ label, onClear }: { label: string; onClear: () => void }) {
  return (
    <span className="inline-flex h-10 shrink-0 items-center gap-1 rounded-full border border-emerald-400/50 bg-emerald-400/[0.12] pl-3.5 pr-1 text-sm font-medium text-emerald-200">
      {label}
      <button
        type="button"
        onClick={onClear}
        aria-label={`Show all days instead of ${label}`}
        className="grid h-8 w-8 place-items-center rounded-full text-emerald-300 hover:bg-emerald-400/15 hover:text-emerald-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400"
      >
        <X aria-hidden="true" className="h-4 w-4" />
      </button>
    </span>
  );
}
