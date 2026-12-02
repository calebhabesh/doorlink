'use client';

import Link from 'next/link';
import { Fragment, useRef, type ReactNode } from 'react';
import { Bell, Camera, ChevronRight, ImageIcon, Mic, Radio, type LucideIcon } from 'lucide-react';
import type { VisitorSession } from '../lib/visitorSessions';
import { getSessionImages } from '../lib/visitorSessions';
import { formatShortTime, formatTime, isSameLocalDay } from '../lib/dateFormat';
import { formatLength, isSessionLive, isUnanswered, plural, visitDayLabel, visitKind, visitLengthMs, type VisitKind } from '../lib/visits';
import VisitorPhoto from './VisitorPhoto';
import PttButton from './PttButton';

const dayFormat = new Intl.DateTimeFormat('en-US', { weekday: 'short', month: 'short', day: 'numeric' });

/** "2 presses · 1 voice message", leaving out zero counts. */
export function visitTitle(session: VisitorSession): string {
  const parts = [plural(Math.max(1, session.pressCount), 'Press', 'Presses')];
  if (session.recordingCount > 0) parts.push(plural(session.recordingCount, 'Voice Message', 'Voice Messages'));
  return parts.join(' · ');
}

/**
 * visitTitle for display: each part stays on one line, so a long title wraps
 * after a dot ("2 Presses ·" / "1 Voice Message"), not inside a part.
 */
export function VisitTitleText({ session }: { session: VisitorSession }) {
  const parts = visitTitle(session).split(' · ');
  return parts.map((part, index) => (
    <Fragment key={part}>
      <span className="whitespace-nowrap">{part}{index < parts.length - 1 && ' ·'}</span>
      {index < parts.length - 1 && ' '}
    </Fragment>
  ));
}

/** "Started 6:40:12 PM · 1 reply sent", with the day when it was not today. */
export function visitSubtitle(session: VisitorSession, now: number) {
  const replies = session.replies.length;
  return (
    <>
      Started {!isSameLocalDay(session.startedAt, now) && <>{dayFormat.format(new Date(session.startedAt))}, </>}
      <span className="font-mono tabular-nums">{formatTime(session.startedAt)}</span>
      {replies > 0 && <> · {plural(replies, 'reply', 'replies')} sent</>}
    </>
  );
}

/**
 * Seconds left in the reply window, and how much of the window is left. The
 * window's full length is not reported, so it is measured from the moment
 * this page first saw the current endsAt.
 */
export function useReplyWindow(session: VisitorSession | null, now: number) {
  const windowRef = useRef<{ endsAt: string; total: number } | null>(null);
  if (!session) return { seconds: 0, fraction: 0 };
  const remaining = Math.max(0, Date.parse(session.endsAt) - now);
  if (windowRef.current?.endsAt !== session.endsAt) {
    windowRef.current = { endsAt: session.endsAt, total: Math.max(remaining, 1) };
  }
  return {
    seconds: Math.ceil(remaining / 1000),
    fraction: Math.min(1, remaining / windowRef.current.total),
  };
}

export function LivePill({ seconds, compact = false }: { seconds: number; compact?: boolean }) {
  return (
    <span className={`inline-flex items-center gap-2 rounded-full border border-emerald-400/45 bg-[rgba(4,34,25,0.85)] font-semibold text-emerald-200 ${compact ? 'h-[30px] px-3 text-[13px]' : 'h-[34px] px-3.5 text-[13px]'}`}>
      <span aria-hidden="true" className="h-2 w-2 rounded-full bg-emerald-400" />
      <span>Live · <span className="tabular-nums">{seconds} s</span> {compact ? 'to reply' : 'left to reply'}</span>
    </span>
  );
}

export function EndedPill({ session }: { session: VisitorSession }) {
  return (
    <span className="inline-flex h-[34px] items-center gap-2 rounded-full border border-zinc-700 bg-[rgba(9,9,11,0.78)] px-3.5 text-[13px] font-semibold text-zinc-200">
      <span>Ended at <span className="tabular-nums">{formatShortTime(session.closedAt ?? session.endsAt)}</span></span>
    </span>
  );
}

export function ReplyWindow({ seconds, fraction }: { seconds: number; fraction: number }) {
  return (
    <>
      <div className="h-1 overflow-hidden rounded-full bg-[#232327]">
        <div className="h-full bg-emerald-400 transition-[width] duration-1000 ease-linear" style={{ width: `${fraction * 100}%` }} />
      </div>
      <p className="text-center text-xs text-[#a1a1aa]">Reply window closes in <span className="tabular-nums">{seconds} s</span></p>
    </>
  );
}

export function NoPhoto({ session }: { session: VisitorSession }) {
  const pending = session.presses.some((press) => press.state === 'PHOTO_PENDING' && !press.imageKey);
  return (
    <span className="absolute inset-0 grid place-items-center text-center text-[#a1a1aa]">
      <span>
        <Camera aria-hidden="true" className={`mx-auto mb-2 h-8 w-8 ${pending ? 'animate-pulse motion-reduce:animate-none' : ''}`} />
        <span className="text-sm">{pending ? 'Photo on its way' : 'No photo for this visit'}</span>
      </span>
    </span>
  );
}

function OpenLink({ href }: { href: string }) {
  return (
    <Link
      href={href}
      className="inline-flex h-11 shrink-0 items-center gap-1 rounded-full border border-[#2c2c31] bg-[#141417] pl-4 pr-3 text-[15px] font-semibold text-zinc-100 hover:bg-[#1b1b1f] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 xl:hidden"
    >
      Open
      <ChevronRight aria-hidden="true" className="h-4 w-4 text-[#a1a1aa]" />
    </Link>
  );
}

/**
 * The tile beside the visit's title. Icons and kinds match the Recent Visits
 * badges (amber = a message waiting for a reply, sky = you replied); a visit
 * with presses only is emerald, the visitor colour, rather than grey.
 */
const KIND_TILE: Record<VisitKind, { icon: LucideIcon; className: string }> = {
  unanswered: { icon: Mic, className: 'bg-amber-400/[0.12] text-amber-300' },
  replied: { icon: Radio, className: 'bg-sky-400/[0.12] text-sky-300' },
  press: { icon: Bell, className: 'bg-emerald-400/[0.12] text-emerald-300' },
};

function KindTile({ session }: { session: VisitorSession }) {
  const tile = KIND_TILE[visitKind(session)];
  return (
    <span aria-hidden="true" className={`grid h-11 w-11 shrink-0 place-items-center rounded-xl xl:h-14 xl:w-14 xl:rounded-2xl ${tile.className}`}>
      <tile.icon className="h-5 w-5 xl:h-6 xl:w-6" />
    </span>
  );
}

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex min-w-0 flex-col items-center gap-1 text-center">
      <dt className="text-xs text-[#8b8b94]">{label}</dt>
      <dd className="truncate text-[15px] font-semibold tabular-nums text-zinc-100">{children}</dd>
    </div>
  );
}

/**
 * Phones: when the visit started, its duration, and whether anyone
 * replied, centred in three even columns like the header readout, under a
 * hairline and straight on the card rather than in a box of their own.
 */
function VisitFacts({ session, live }: { session: VisitorSession; live: boolean }) {
  const replies = session.replies.length;
  return (
    <dl className="-mx-4 grid grid-cols-3 gap-2 border-t border-[#232327] px-4 pt-3.5 xl:hidden">
      <Fact label="Started">{formatShortTime(session.startedAt)}</Fact>
      <Fact label={live ? 'So far' : 'Duration'}>{formatLength(visitLengthMs(session))}</Fact>
      <Fact label="Replies">
        {replies > 0
          ? <span className="text-sky-300">{replies}</span>
          : <span className={isUnanswered(session) ? 'text-amber-300' : 'text-zinc-400'}>None</span>}
      </Fact>
    </dl>
  );
}

/**
 * The selected visit: photo with filmstrip, live or ended pill, counts, and
 * Hold to talk while the reply window is open.
 */
export default function VisitHero({
  session,
  now,
  isLatest,
  photoKey,
  onPhotoChange,
  openHref,
  showOriginalToggle = false,
}: {
  session: VisitorSession;
  now: number;
  isLatest: boolean;
  photoKey: string | null;
  onPhotoChange: (imageKey: string) => void;
  /** Phones (under xl): the photo and an Open button lead to this visit page. */
  openHref?: string;
  /**
   * Offer "Show original" on the photo. Off on Home, where the cleaned photo is
   * the one to glance at; the visit page turns it on for comparing.
   */
  showOriginalToggle?: boolean;
}) {
  const live = isSessionLive(session, now);
  const canReply = live && isLatest;
  const reply = useReplyWindow(session, now);
  const images = getSessionImages(session);
  // Show the picked photo, or the newest one until a photo is picked.
  const photo = images.find((image) => image.imageKey === photoKey) ?? images.at(-1) ?? null;
  const shownIndex = photo ? images.indexOf(photo) : -1;
  const latestPressId = session.presses.at(-1)?.id ?? null;

  return (
    <article className="overflow-hidden rounded-[22px] border border-[#232327] bg-[#0c0c0e] xl:rounded-3xl">
      <div className="relative aspect-[4/3] w-full bg-zinc-900 xl:aspect-[16/10]">
        {photo
          ? (
            <VisitorPhoto
              key={session.sessionId}
              imageKey={photo.imageKey}
              cleanImageKey={photo.cleanImageKey}
              alt={`Photo ${shownIndex + 1} of ${images.length}, from press ${photo.pressNumber} at ${formatTime(photo.capturedAt)}`}
              priority
              showOriginalToggle={showOriginalToggle}
              toggleClassName="bottom-4 right-4 z-10"
            />
          )
          : <NoPhoto session={session} />}
        {openHref && (
          <Link href={openHref} aria-label={live ? 'Open the live visit' : 'Open this visit'} className="absolute inset-0 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-400 xl:hidden" />
        )}

        <div className="absolute left-3 top-3 xl:left-4 xl:top-4">
          {live
            ? <><span className="xl:hidden"><LivePill seconds={reply.seconds} compact /></span><span className="hidden xl:inline"><LivePill seconds={reply.seconds} /></span></>
            : <EndedPill session={session} />}
        </div>

        {images.length > 1 && (
          <span className="absolute right-3 top-3 inline-flex h-7 items-center gap-1.5 rounded-full bg-[rgba(9,9,11,0.72)] px-2.5 text-xs font-semibold text-zinc-200 xl:right-4 xl:top-4 xl:h-[30px] xl:px-3">
            <ImageIcon aria-hidden="true" className="h-3.5 w-3.5" />
            <span className="xl:hidden">{images.length} photos</span>
            <span className="hidden xl:inline">Photo {shownIndex + 1} of {images.length}</span>
          </span>
        )}

        {images.length > 1 && (
          <div className="absolute bottom-4 left-4 hidden gap-2 xl:flex">
            {images.map((image, imageIndex) => {
              const current = imageIndex === shownIndex;
              return (
                <button
                  key={image.imageKey}
                  type="button"
                  onClick={() => onPhotoChange(image.imageKey)}
                  aria-pressed={current}
                  aria-label={`${current ? 'Showing' : 'Show'} photo ${imageIndex + 1}, from press ${image.pressNumber} at ${formatTime(image.capturedAt)}`}
                  className={`relative h-[50px] w-[76px] overflow-hidden rounded-[10px] border-2 bg-zinc-800 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400 ${current ? 'border-zinc-100' : 'border-white/30 hover:border-white/60'}`}
                >
                  <VisitorPhoto imageKey={image.imageKey} cleanImageKey={image.cleanImageKey} alt="" />
                </button>
              );
            })}
          </div>
        )}
      </div>

      <div className="flex flex-col gap-3.5 p-4 xl:flex-row xl:flex-wrap xl:items-center xl:justify-between xl:gap-5 xl:p-6">
        <div className="flex items-center justify-between gap-3 xl:block xl:min-w-0">
          <div className="flex min-w-0 items-center gap-3 xl:gap-4">
            <KindTile session={session} />
            <div className="min-w-0">
              {live
                ? <p className="mb-1 text-[13px] font-semibold text-emerald-400 xl:mb-1.5">At the door now</p>
                : (
                  <p className="mb-1 text-[13px] font-semibold text-[#a1a1aa] xl:mb-1.5">
                    {isLatest ? 'Latest Visit' : 'Earlier Visit'}
                    <span className="xl:hidden"> · {visitDayLabel(session.startedAt, now)}</span>
                  </p>
                )}
              <h2 className="text-[21px] font-bold tracking-[-0.02em] xl:text-[28px]"><VisitTitleText session={session} /></h2>
              <p className="mt-2 hidden text-sm text-[#a1a1aa] xl:block">{visitSubtitle(session, now)}</p>
            </div>
          </div>
          {openHref && <OpenLink href={openHref} />}
        </div>
        <VisitFacts session={session} live={live} />
        {canReply ? (
          <div className="flex flex-col gap-2 xl:min-w-[230px]">
            <PttButton sessionId={session.sessionId} eventId={latestPressId} />
            <ReplyWindow seconds={reply.seconds} fraction={reply.fraction} />
          </div>
        ) : (
          !live && <p className="hidden text-sm text-[#a1a1aa] xl:block">Lasted <span className="tabular-nums">{formatLength(visitLengthMs(session))}</span></p>
        )}
      </div>
    </article>
  );
}
