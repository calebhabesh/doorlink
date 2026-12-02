import type { LucideIcon } from 'lucide-react';
import type { ReactNode } from 'react';

/**
 * A card's heading with a tinted icon tile, so each card is recognisable at a
 * glance. Colours follow the dashboard's meanings: emerald = visitors,
 * sky = your replies, amber = time and attention, violet = details.
 * Headings use Title Case.
 */
const TONES = {
  emerald: 'bg-emerald-400/[0.12] text-emerald-300',
  sky: 'bg-sky-400/[0.12] text-sky-300',
  amber: 'bg-amber-400/[0.12] text-amber-300',
  violet: 'bg-violet-400/[0.12] text-violet-300',
} as const;

const SIZES = {
  md: { text: 'text-base', tile: 'h-7 w-7', icon: 'h-4 w-4' },
  lg: { text: 'text-lg', tile: 'h-8 w-8', icon: 'h-[17px] w-[17px]' },
  responsive: { text: 'text-base xl:text-lg', tile: 'h-7 w-7 xl:h-8 xl:w-8', icon: 'h-4 w-4 xl:h-[17px] xl:w-[17px]' },
} as const;

export type CardTone = keyof typeof TONES;

export default function CardTitle({
  icon: Icon,
  tone,
  children,
  size = 'lg',
}: {
  icon: LucideIcon;
  tone: CardTone;
  children: ReactNode;
  /** lg: desktop cards; md: phone cards; responsive: md below xl, lg from xl. */
  size?: 'md' | 'lg' | 'responsive';
}) {
  const s = SIZES[size];
  return (
    <h2 className={`flex items-center gap-2.5 font-semibold ${s.text}`}>
      <span aria-hidden="true" className={`grid shrink-0 place-items-center rounded-lg ${TONES[tone]} ${s.tile}`}>
        <Icon className={s.icon} />
      </span>
      {children}
    </h2>
  );
}
