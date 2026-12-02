import { hourLabel, plural, type HourBar } from '../lib/visits';

/**
 * 24 bars, midnight to 11 PM. The busiest hours are solid emerald, other
 * hours with visits are lighter, and empty hours are a short grey stub.
 */
export default function HourBars({
  hours,
  height,
  highlight,
  label,
  className = '',
}: {
  hours: HourBar[];
  /** Tallest bar in px. */
  height: number;
  /** Hours drawn solid. Defaults to the single busiest hour. */
  highlight?: number[];
  /** Accessible summary of the chart. */
  label: string;
  className?: string;
}) {
  const max = Math.max(0, ...hours.map((bar) => bar.count));
  const solid = highlight ?? (max > 0 ? [hours.findIndex((bar) => bar.count === max)] : []);
  const stub = height >= 50 ? 3 : 2;
  const minimum = height >= 50 ? 8 : 6;

  return (
    <div className={className}>
      <div role="img" aria-label={label} className="flex items-end gap-0.5 xl:gap-[3px]" style={{ height }}>
        {hours.map((bar) => (
          <span
            key={bar.hour}
            title={`${hourLabel(bar.hour)}: ${plural(bar.count, 'visit', 'visits')}`}
            className="flex-1 rounded-[2px] xl:rounded-[3px]"
            style={{
              height: bar.count ? Math.max(minimum, Math.round((bar.count / max) * height)) : stub,
              background: bar.count === 0 ? '#26262b' : solid.includes(bar.hour) ? '#34d399' : 'rgba(52,211,153,0.55)',
            }}
          />
        ))}
      </div>
      <div aria-hidden="true" className="mt-1.5 flex justify-between font-mono text-xs text-[#8b8b94]">
        <span>12a</span><span>6a</span><span>12p</span><span>6p</span><span>11p</span>
      </div>
    </div>
  );
}
