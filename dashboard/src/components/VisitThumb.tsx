import { Bell, Camera, Mic, Radio } from 'lucide-react';
import type { VisitorSession } from '../lib/visitorSessions';
import { getSessionCoverImage } from '../lib/visitorSessions';
import { visitKind, type VisitKind } from '../lib/visits';
import VisitorPhoto from './VisitorPhoto';

const KIND_BADGE: Record<VisitKind, { icon: typeof Bell; className: string }> = {
  unanswered: { icon: Mic, className: 'bg-amber-400 text-zinc-950' },
  replied: { icon: Radio, className: 'bg-sky-400 text-zinc-950' },
  press: { icon: Bell, className: 'bg-zinc-700 text-zinc-100' },
};

/**
 * A visit's cover photo in a sized box, with an optional live dot and a
 * corner badge for the visit's kind (see visitKind). The badge repeats what
 * the chips say, so it is hidden from screen readers.
 */
export function VisitThumb({ session, className, live = false, badge = false }: { session: VisitorSession; className: string; live?: boolean; badge?: boolean }) {
  const kind = KIND_BADGE[visitKind(session)];
  const cover = getSessionCoverImage(session);
  return (
    <span className={`relative shrink-0 overflow-hidden bg-zinc-800 ${className}`}>
      {cover
        ? <VisitorPhoto imageKey={cover.imageKey} cleanImageKey={cover.cleanImageKey} alt="" />
        : <span className="absolute inset-0 grid place-items-center text-zinc-500"><Camera aria-hidden="true" className="h-4 w-4" /></span>}
      {live && <span aria-hidden="true" className="absolute right-[5px] top-[5px] h-2 w-2 rounded-full bg-emerald-400 shadow-[0_0_0_3px_rgba(52,211,153,0.3)]" />}
      {badge && (
        <span aria-hidden="true" className={`absolute bottom-1 right-1 grid h-5 w-5 place-items-center rounded-full shadow-[0_0_0_2px_#0c0c0e] ${kind.className}`}>
          <kind.icon className="h-3 w-3" strokeWidth={2.5} />
        </span>
      )}
    </span>
  );
}

/** Three overlapping covers for a collapsed burst. */
export function BurstThumbs({ sessions, size }: { sessions: VisitorSession[]; size: 'desktop' | 'mobile' | 'table' }) {
  const box = size === 'mobile' ? { w: 56, h: 52, tw: 44, th: 44, step: 6, r: 11 }
    : size === 'table' ? { w: 72, h: 48, tw: 56, th: 38, step: 8, r: 9 }
      : { w: 64, h: 48, tw: 50, th: 38, step: 7, r: 9 };
  const shown = sessions.slice(0, 3);
  return (
    <span aria-hidden="true" className="relative shrink-0" style={{ width: box.w, height: box.h }}>
      {shown.map((session, index) => {
        const offset = (shown.length - 1 - index) * box.step;
        const cover = getSessionCoverImage(session);
        return (
          <span
            key={session.sessionId}
            className="absolute overflow-hidden border-2 border-[#0c0c0e] bg-zinc-800"
            style={{ left: offset, top: index * 4, width: box.tw, height: box.th, borderRadius: box.r, zIndex: index }}
          >
            {cover && <VisitorPhoto imageKey={cover.imageKey} cleanImageKey={cover.cleanImageKey} alt="" />}
          </span>
        );
      })}
    </span>
  );
}
