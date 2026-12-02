'use client';

import Link from 'next/link';
import type { ReactNode } from 'react';
import { useSessionContext } from '../context/SessionContext';
import { findLiveSession } from '../lib/visits';
import { formatMonthDay, formatRecentTime, formatShortTime, isSameLocalDay } from '../lib/dateFormat';
import {
  firmwareState,
  formatDbm,
  formatFirmwareVersion,
  wifiBars,
} from '../lib/systemHealth';

const NOT_REPORTED = 'Not reported';

function batteryFill(percent: number) {
  if (percent > 50) return '#34d399';
  if (percent > 20) return '#fbbf24';
  return '#fb7185';
}

export function BatteryGlyph({ percent, className = 'h-3 w-[26px]' }: { percent: number; className?: string }) {
  const width = Math.max(1, Math.min(18, (18 * percent) / 100));
  return (
    <svg viewBox="0 0 26 12" aria-hidden="true" className={`shrink-0 ${className}`}>
      <rect x="0.75" y="0.75" width="21.5" height="10.5" rx="2.5" fill="none" stroke="#52525b" strokeWidth="1.5" />
      <rect x="2.5" y="2.5" width={width} height="7" rx="1.2" fill={batteryFill(percent)} />
      <rect x="23.5" y="4" width="2" height="4" rx="1" fill="#52525b" />
    </svg>
  );
}

function WifiGlyph({ bars }: { bars: number }) {
  return (
    <span aria-hidden="true" className="inline-flex h-3 shrink-0 items-end gap-0.5">
      {[4, 6, 9, 12].map((height, index) => (
        <span
          key={height}
          className="w-[3px] rounded-[1px]"
          style={{ height, background: index < bars ? '#e4e4e7' : '#3f3f46' }}
        />
      ))}
    </span>
  );
}

function Cell({ label, children, last = false }: { label: string; children: ReactNode; last?: boolean }) {
  return (
    <span className={`flex flex-col justify-center gap-1.5 whitespace-nowrap border-l border-[#1f1f23] pl-6 ${last ? 'pr-10' : 'pr-6'}`}>
      <span className="text-xs text-[#8b8b94]">{label}</span>
      {children}
    </span>
  );
}

const valueClass = 'inline-flex items-center gap-2 text-[15px] font-semibold tabular-nums';
const missingClass = 'text-sm font-medium text-[#a1a1aa]';

/** The doorbell's last reported state, shared by the desktop and phone readouts. */
function useDeviceReadings(now: number | null) {
  const { sessions, systemHealth } = useSessionContext();
  const device = systemHealth?.device;
  const firmware = systemHealth?.firmware;
  const live = findLiveSession(sessions, now) !== null;

  const battery = device?.batteryPercentageEstimate ?? null;
  const rssi = device?.wifiRssiDbm ?? null;
  const running = firmware?.runningVersion ?? device?.firmwareVersion ?? null;
  const fwState = firmwareState(firmware);
  const fwNote = fwState === 'up-to-date'
    ? 'up to date'
    : fwState === 'waiting'
      ? 'update waiting'
      : fwState === 'rolled-back'
        ? 'update rolled back'
        : null;
  const lastWake = device?.lastSeen ? formatRecentTime(device.lastSeen, now ?? Date.now()) : null;

  const summary = [
    `Doorbell ${live ? 'awake, in a visit' : 'asleep'}.`,
    battery !== null ? `Battery about ${battery} percent (estimate).` : 'Battery not reported.',
    rssi !== null ? `Wi-Fi ${formatDbm(rssi)}.` : 'Wi-Fi not reported.',
    running ? `Firmware ${formatFirmwareVersion(running)}${fwNote ? ` ${fwNote}` : ''}.` : 'Firmware not reported.',
    lastWake ? `Last wake ${lastWake}.` : 'Last wake not reported.',
    'Open system health.',
  ].join(' ');

  const lastSeen = device?.lastSeen ?? null;
  return { live, battery, rssi, running, fwState, fwNote, lastWake, lastSeen, summary };
}

/**
 * Desktop header readout: the doorbell's last reported state. Not a card and
 * not aligned to the background grid. Links to System health.
 */
export default function DeviceReadout({ now }: { now: number | null }) {
  const { live, battery, rssi, running, fwNote, lastWake, summary } = useDeviceReadings(now);

  return (
    <Link
      href="/health"
      aria-label={summary}
      className="flex shrink-0 items-stretch text-zinc-100 transition-colors hover:bg-white/[0.02] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500"
    >
      <Cell label="Doorbell">
        {live ? (
          <span className={`${valueClass} text-emerald-300`}>
            <span aria-hidden="true" className="h-2 w-2 shrink-0 rounded-full bg-emerald-400 shadow-[0_0_0_4px_rgba(52,211,153,0.15)]" />
            Awake, in a visit
          </span>
        ) : (
          <span className={`${valueClass} text-zinc-300`}>
            <span aria-hidden="true" className="h-2 w-2 shrink-0 rounded-full bg-zinc-500" />
            Asleep
          </span>
        )}
      </Cell>
      <Cell label="Battery">
        {battery !== null ? (
          <span className={valueClass} title="Estimated from the last reported battery voltage">
            <BatteryGlyph percent={battery} />~{battery}%
          </span>
        ) : <span className={missingClass}>{NOT_REPORTED}</span>}
      </Cell>
      <Cell label="Wi-Fi">
        {rssi !== null ? (
          <span className={valueClass} title="Signal at the last contact">
            <WifiGlyph bars={wifiBars(rssi)} />{formatDbm(rssi)}
          </span>
        ) : <span className={missingClass}>{NOT_REPORTED}</span>}
      </Cell>
      <Cell label="Firmware">
        {running ? (
          <span className="inline-flex items-baseline gap-1.5 text-[15px] font-semibold">
            {formatFirmwareVersion(running)}
            {fwNote && <span className="text-[13px] font-medium text-[#8b8b94]">{fwNote}</span>}
          </span>
        ) : <span className={missingClass}>{NOT_REPORTED}</span>}
      </Cell>
      <Cell label="Last Wake" last>
        {lastWake
          ? <span className={valueClass}>{lastWake}</span>
          : <span className={missingClass}>{NOT_REPORTED}</span>}
      </Cell>
    </Link>
  );
}

function CompactCell({ label, children }: { label: string; children: ReactNode }) {
  return (
    <span className="flex flex-[1_0_auto] flex-col items-center justify-center gap-[3px] whitespace-nowrap px-1.5 text-center sm:px-3">
      <span className="text-xs text-[#8b8b94]">{label}</span>
      {children}
    </span>
  );
}

const compactValue = 'inline-flex items-center gap-1.5 text-[13px] font-semibold tabular-nums';
const compactMissing = 'text-[13px] font-medium text-[#8b8b94]';

/**
 * Compact header readout under the xl breakpoint: the same five readings in one
 * borderless row under the Home wordmark, shortened on phones to fit cleanly.
 * Missing readings show a dash; the link's label spells them out.
 */
export function DeviceReadoutCompact({ now }: { now: number | null }) {
  const { live, battery, rssi, running, fwState, fwNote, lastWake, lastSeen, summary } = useDeviceReadings(now);
  const wake = lastSeen
    ? isSameLocalDay(lastSeen, now ?? Date.now()) ? formatShortTime(lastSeen) : formatMonthDay(lastSeen)
    : null;
  const missing = <span className={compactMissing}>—</span>;

  return (
    <Link
      href="/health"
      aria-label={summary}
      className="flex h-12 items-stretch overflow-x-auto px-2 pb-1.5 text-zinc-100 transition-colors [scrollbar-width:none] [&::-webkit-scrollbar]:hidden hover:bg-white/[0.02] active:bg-white/[0.04] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500 sm:px-4"
    >
      <CompactCell label="Doorbell">
        <span className={`${compactValue} ${live ? 'text-emerald-300' : 'text-zinc-300'}`}>
          <span
            aria-hidden="true"
            className={`h-[7px] w-[7px] shrink-0 rounded-full ${live ? 'bg-emerald-400 shadow-[0_0_0_3px_rgba(52,211,153,0.15)]' : 'bg-zinc-500'}`}
          />
          <span>{live ? (<>Awake<span className="hidden md:inline">, in a visit</span></>) : 'Asleep'}</span>
        </span>
      </CompactCell>
      <CompactCell label="Battery">
        {battery !== null
          ? (
            <span className={compactValue} title="Estimated from the last reported battery voltage">
              <BatteryGlyph percent={battery} className="h-[10px] w-[22px]" />~{battery}%
            </span>
          )
          : missing}
      </CompactCell>
      <CompactCell label="Wi-Fi">
        {rssi !== null
          ? (
            <span className={compactValue} title="Signal at the last contact">
              <WifiGlyph bars={wifiBars(rssi)} />
              <span>{formatDbm(rssi).replace(' dBm', '')}<span className="hidden sm:inline"> dBm</span></span>
            </span>
          )
          : missing}
      </CompactCell>
      <CompactCell label="Firmware">
        {running
          ? (
            <span className="inline-flex items-baseline gap-1.5 text-[13px] font-semibold tabular-nums">
              <span className={fwState === 'waiting' || fwState === 'rolled-back' ? 'text-amber-300' : undefined}>
                {formatFirmwareVersion(running)}
              </span>
              {fwNote && <span className="hidden text-xs font-medium text-[#8b8b94] md:inline">{fwNote}</span>}
            </span>
          )
          : missing}
      </CompactCell>
      <CompactCell label="Last Wake">
        {wake
          ? (
            <span className={compactValue}>
              <span className="md:hidden">{wake}</span>
              <span className="hidden md:inline">{lastWake}</span>
            </span>
          )
          : missing}
      </CompactCell>
    </Link>
  );
}
