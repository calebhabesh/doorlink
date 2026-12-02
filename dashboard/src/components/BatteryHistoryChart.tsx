'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import { formatDateTime } from '../lib/dateFormat';

export interface BatteryReadingPoint {
  sampledAt: string;
  millivolts: number;
  percentEstimate: number | null;
  cycle: number;
}

export interface BatteryChargeMarker {
  index: number;
  startedAt: string;
  chargeDetected: boolean;
}

interface Props {
  readings: BatteryReadingPoint[];
  cycles: BatteryChargeMarker[];
  lowAlertMillivolts: number;
  now: string;
}

// Chart tokens for the dashboard's dark card surface (zinc-950). The series
// blue was validated against this surface; text never wears the series color.
const SURFACE = '#09090b';
const SERIES = '#338ced';
const WARNING = '#fbb315';
const GRID = '#27272a';
const MARKER_RULE = '#52525b';
const TEXT_SECONDARY = '#a1a1aa';
const TEXT_MUTED = '#8b8b94';

const HEIGHT = 260;
const MARGIN = { top: 28, right: 20, bottom: 32, left: 48 };
const DAY_MS = 86_400_000;
const MAX_DOTS = 60;

const dayLabel = new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric' });

function niceDayStep(spanDays: number): number {
  for (const step of [1, 2, 7, 14, 30, 60]) {
    if (spanDays / step <= 6) return step;
  }
  return 90;
}

export default function BatteryHistoryChart({ readings, cycles, lowAlertMillivolts, now }: Props) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const [active, setActive] = useState<number | null>(null);

  useEffect(() => {
    const element = containerRef.current;
    if (!element) return;
    const observer = new ResizeObserver(([entry]) => setWidth(entry.contentRect.width));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const points = useMemo(
    () => readings.map((reading) => ({ ...reading, time: new Date(reading.sampledAt).getTime() })),
    [readings],
  );

  const layout = useMemo(() => {
    if (points.length === 0 || width === 0) return null;
    const plotWidth = Math.max(10, width - MARGIN.left - MARGIN.right);
    const plotHeight = HEIGHT - MARGIN.top - MARGIN.bottom;

    let start = points[0].time;
    const dataEnd = Math.max(points[points.length - 1].time, new Date(now).getTime());
    let end = dataEnd;
    if (end - start < DAY_MS) {
      start -= DAY_MS / 2;
      end += DAY_MS / 2;
    }
    // Keep the first and last dots (and their rings) off the plot edges.
    const pad = Math.max((end - start) * 0.03, DAY_MS / 4);
    start -= pad;
    end += pad / 2;
    const minMv = Math.min(3300, ...points.map((p) => p.millivolts - 50), lowAlertMillivolts - 100);
    const maxMv = Math.max(4250, ...points.map((p) => p.millivolts + 50));

    const x = (time: number) => MARGIN.left + ((time - start) / (end - start)) * plotWidth;
    const y = (mv: number) => MARGIN.top + (1 - (mv - minMv) / (maxMv - minMv)) * plotHeight;

    const yTicks: number[] = [];
    for (let mv = Math.ceil(minMv / 200) * 200; mv <= maxMv; mv += 200) yTicks.push(mv);

    const step = niceDayStep((end - start) / DAY_MS);
    const firstTick = new Date(start);
    firstTick.setHours(0, 0, 0, 0);
    const xTicks: number[] = [];
    for (let t = firstTick.getTime() + DAY_MS; t <= dataEnd; t += step * DAY_MS) {
      if (t >= start) xTicks.push(t);
    }

    const paths = new Map<number, string>();
    for (const point of points) {
      const command = paths.has(point.cycle) ? 'L' : 'M';
      paths.set(point.cycle,
        `${paths.get(point.cycle) ?? ''}${command}${x(point.time).toFixed(1)},${y(point.millivolts).toFixed(1)}`);
    }

    return { x, y, plotWidth, plotHeight, yTicks, xTicks, paths, start, end };
  }, [points, width, now, lowAlertMillivolts]);

  const last = points[points.length - 1];
  const activePoint = active === null ? null : points[active];

  const nearestIndex = (clientX: number) => {
    if (!layout || !containerRef.current) return null;
    const left = containerRef.current.getBoundingClientRect().left;
    let best = 0;
    let bestDistance = Infinity;
    points.forEach((point, index) => {
      const distance = Math.abs(layout.x(point.time) - (clientX - left));
      if (distance < bestDistance) {
        bestDistance = distance;
        best = index;
      }
    });
    return best;
  };

  const onKeyDown = (event: React.KeyboardEvent) => {
    if (points.length === 0) return;
    if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
      event.preventDefault();
      const current = active ?? points.length - 1;
      const delta = event.key === 'ArrowLeft' ? -1 : 1;
      setActive(Math.min(points.length - 1, Math.max(0, current + delta)));
    } else if (event.key === 'Escape') {
      setActive(null);
    }
  };

  if (points.length === 0) {
    return (
      <div className="h-[120px] flex items-center justify-center rounded-xl border border-[#232327] text-sm text-[#a1a1aa]">
        No battery readings stored yet. The next doorbell press records one.
      </div>
    );
  }

  const tooltipLeft = activePoint && layout
    ? Math.min(Math.max(layout.x(activePoint.time), 90), width - 90)
    : 0;

  return (
    <div ref={containerRef} className="relative w-full select-none" style={{ height: HEIGHT }}>
      {layout && (
        <svg
          width={width}
          height={HEIGHT}
          role="img"
          tabIndex={0}
          aria-label={`Battery voltage over time, ${points.length} readings. Latest ${(last.millivolts / 1000).toFixed(3)} volts on ${formatDateTime(last.sampledAt)}. Use the left and right arrow keys to read each value.`}
          className="outline-none focus-visible:ring-2 focus-visible:ring-sky-500 rounded-lg"
          onPointerMove={(event) => setActive(nearestIndex(event.clientX))}
          onPointerLeave={() => setActive(null)}
          onKeyDown={onKeyDown}
          onBlur={() => setActive(null)}
        >
          {layout.yTicks.map((mv) => (
            <g key={mv}>
              <line x1={MARGIN.left} x2={MARGIN.left + layout.plotWidth} y1={layout.y(mv)} y2={layout.y(mv)}
                stroke={GRID} strokeWidth={1} />
              <text x={MARGIN.left - 8} y={layout.y(mv)} dy="0.32em" textAnchor="end" fontSize={12}
                fill={TEXT_MUTED} style={{ fontVariantNumeric: 'tabular-nums' }}>
                {(mv / 1000).toFixed(1)} V
              </text>
            </g>
          ))}
          {layout.xTicks.map((time) => (
            <text key={time} x={layout.x(time)} y={HEIGHT - 10} textAnchor="middle" fontSize={12} fill={TEXT_MUTED}>
              {dayLabel.format(new Date(time))}
            </text>
          ))}

          <line x1={MARGIN.left} x2={MARGIN.left + layout.plotWidth}
            y1={layout.y(lowAlertMillivolts)} y2={layout.y(lowAlertMillivolts)} stroke={WARNING} strokeWidth={1} />
          <text x={MARGIN.left + layout.plotWidth - 4} y={layout.y(lowAlertMillivolts) + 15} textAnchor="end"
            fontSize={12} fill={TEXT_SECONDARY}>
            Low-battery alert {(lowAlertMillivolts / 1000).toFixed(2)} V
          </text>

          {cycles.filter((cycle) => cycle.chargeDetected).map((cycle) => {
            const time = new Date(cycle.startedAt).getTime();
            if (time < layout.start) return null;
            const cx = layout.x(time);
            return (
              <g key={cycle.index}>
                <line x1={cx} x2={cx} y1={MARGIN.top - 8} y2={MARGIN.top + layout.plotHeight}
                  stroke={MARKER_RULE} strokeWidth={1} />
                <text x={cx} y={MARGIN.top - 12} textAnchor="middle" fontSize={12} fill={TEXT_SECONDARY}>
                  Charged
                </text>
              </g>
            );
          })}

          {Array.from(layout.paths.entries()).map(([cycle, d]) => (
            <path key={cycle} d={d} fill="none" stroke={SERIES} strokeWidth={2}
              strokeLinejoin="round" strokeLinecap="round" />
          ))}

          {points.map((point, index) => {
            const isLast = index === points.length - 1;
            if (!isLast && points.length > MAX_DOTS && index !== active) return null;
            return (
              <circle key={`${point.sampledAt}-${index}`} cx={layout.x(point.time)} cy={layout.y(point.millivolts)}
                r={index === active ? 5 : 4} fill={SERIES} stroke={SURFACE} strokeWidth={2} />
            );
          })}

          <text
            x={layout.x(last.time) - 80 < MARGIN.left ? layout.x(last.time) + 10 : layout.x(last.time) - 10}
            y={layout.y(last.millivolts) - 12}
            textAnchor={layout.x(last.time) - 80 < MARGIN.left ? 'start' : 'end'}
            fontSize={12} fontWeight={600} fill="#e4e4e7">
            {(last.millivolts / 1000).toFixed(3)} V
          </text>

          {activePoint && (
            <line x1={layout.x(activePoint.time)} x2={layout.x(activePoint.time)}
              y1={MARGIN.top} y2={MARGIN.top + layout.plotHeight} stroke={TEXT_MUTED} strokeWidth={1}
              pointerEvents="none" />
          )}
        </svg>
      )}

      {activePoint && layout && (
        <div
          className="pointer-events-none absolute top-0 -translate-x-1/2 rounded-lg border border-zinc-700 bg-zinc-900/95 px-3 py-2 text-[13px] shadow-lg"
          style={{ left: tooltipLeft }}
          role="status"
        >
          <div className="flex items-center gap-2">
            <span className="inline-block h-0.5 w-3 rounded" style={{ background: SERIES }} />
            <span className="font-semibold text-white">{(activePoint.millivolts / 1000).toFixed(3)} V</span>
            {activePoint.percentEstimate !== null && (
              <span className="text-zinc-400">~{activePoint.percentEstimate}% est.</span>
            )}
          </div>
          <div className="mt-1 text-zinc-400">{formatDateTime(activePoint.sampledAt)}</div>
        </div>
      )}
    </div>
  );
}
