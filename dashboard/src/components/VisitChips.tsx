import { Bell, ImageIcon, Mic, Radio } from 'lucide-react';
import type { ReactNode } from 'react';
import type { VisitorSession } from '../lib/visitorSessions';
import { isPressOnly, isUnanswered, photoCount, plural } from '../lib/visits';

function Chip({ icon, children, size }: { icon?: ReactNode; children: ReactNode; size: 'sm' | 'md' }) {
  return (
    <span className={`inline-flex items-center gap-[5px] rounded-full border border-[#26262b] bg-[#17171a] font-medium text-zinc-300 ${
      size === 'md' ? 'h-[26px] px-2.5 text-[13px]' : 'h-6 px-[9px] text-xs'
    }`}>
      {icon}
      {children}
    </span>
  );
}

export function UnansweredTag({ size = 'sm' }: { size?: 'sm' | 'md' }) {
  return (
    <span className={`inline-flex items-center rounded-full border border-amber-400/35 bg-amber-400/10 font-semibold text-amber-300 ${
      size === 'md' ? 'h-[26px] px-2.5 text-[13px]' : 'h-6 px-[9px] text-xs'
    }`}>
      Unanswered
    </span>
  );
}

/**
 * Counts for one visit, with zero counts left out. A visit with one press
 * and nothing else reads "Press only".
 */
export default function VisitChips({
  session,
  size = 'sm',
  presses = true,
  photos = true,
  emptyLabel = 'Press only',
}: {
  session: VisitorSession;
  size?: 'sm' | 'md';
  /** Show the press count chip (the Activity table has its own column). */
  presses?: boolean;
  /** Show the photo count chip. */
  photos?: boolean;
  emptyLabel?: string;
}) {
  const icon = size === 'md' ? 'h-[13px] w-[13px]' : 'h-3 w-3 xl:h-[13px] xl:w-[13px]';
  const photoTotal = photoCount(session);
  const messages = session.recordingCount;
  const replies = session.replies.length;
  const showEmpty = presses ? isPressOnly(session) : messages === 0 && replies === 0;

  return (
    <span className="flex flex-wrap gap-1.5">
      {presses && session.pressCount > 1 && (
        <Chip size={size} icon={<Bell aria-hidden="true" className={`${icon} text-zinc-400`} />}>{plural(session.pressCount, 'press', 'presses')}</Chip>
      )}
      {messages > 0 && (
        <Chip size={size} icon={<Mic aria-hidden="true" className={`${icon} text-emerald-400`} />}>{plural(messages, 'message', 'messages')}</Chip>
      )}
      {replies > 0 && (
        <Chip size={size} icon={<Radio aria-hidden="true" className={`${icon} text-sky-400`} />}>{plural(replies, 'reply', 'replies')}</Chip>
      )}
      {photos && photoTotal > 1 && (
        <Chip size={size} icon={<ImageIcon aria-hidden="true" className={`${icon} text-zinc-400`} />}>{plural(photoTotal, 'photo', 'photos')}</Chip>
      )}
      {isUnanswered(session) && <UnansweredTag size={size} />}
      {showEmpty && (presses
        ? <Chip size={size} icon={<Bell aria-hidden="true" className={`${icon} text-zinc-400`} />}>{emptyLabel}</Chip>
        : <span className={`${size === 'md' ? 'text-sm' : 'text-[13px]'} text-[#8b8b94]`}>{emptyLabel}</span>)}
    </span>
  );
}
