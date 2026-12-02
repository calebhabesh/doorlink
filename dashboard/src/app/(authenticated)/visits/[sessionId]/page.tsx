'use client';

import Link from 'next/link';
import { useEffect, useState, type ReactNode } from 'react';
import { useParams, useRouter } from 'next/navigation';
import { ArrowLeft, Check, ChevronLeft, ChevronRight, Copy, Info, MessagesSquare } from 'lucide-react';
import CardTitle from '../../../../components/CardTitle';
import type { VisitorSession } from '../../../../lib/visitorSessions';
import { getSessionImages } from '../../../../lib/visitorSessions';
import { useSessionContext } from '../../../../context/SessionContext';
import { useNow } from '../../../../lib/useNow';
import { useMediaQuery } from '../../../../lib/useMediaQuery';
import { formatShortTime, formatTime } from '../../../../lib/dateFormat';
import { formatLength, isSessionLive, photoCount, visitHeading, visitHref, visitLengthMs } from '../../../../lib/visits';
import ConversationThread from '../../../../components/ConversationThread';
import VisitHero, { NoPhoto, useReplyWindow, visitSubtitle, VisitTitleText } from '../../../../components/VisitHero';
import VisitorPhoto from '../../../../components/VisitorPhoto';
import PttButton from '../../../../components/PttButton';
import VisitActionsMenu from '../../../../components/VisitActionsMenu';
import { copyText } from '../../../../lib/copyText';

const longDate = new Intl.DateTimeFormat('en-US', { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric' });

function useBack() {
  const router = useRouter();
  // Opened from inside the dashboard: go back there. Opened from a link: go to Activity.
  return () => (window.history.length > 1 ? router.back() : router.push('/activity'));
}

/** Media key for opening the photo on screen full size: the cleaned copy when there is one. */
function fullSizeKey(photo: { imageKey: string; cleanImageKey?: string | null } | null) {
  return photo ? photo.cleanImageKey || photo.imageKey : null;
}

function MobileHeader({ title, status, live, actions }: { title: string; status: string; live: boolean; actions?: ReactNode }) {
  const back = useBack();
  return (
    <header className="sticky top-0 z-40 grid h-[60px] shrink-0 grid-cols-[52px_minmax(0,1fr)_52px] items-center border-b border-[#1c1c20] bg-[#09090b] px-1">
      <button type="button" onClick={back} aria-label="Back" className="grid h-11 w-11 place-items-center rounded-xl text-zinc-200 hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500">
        <ArrowLeft aria-hidden="true" className="h-[22px] w-[22px]" />
      </button>
      <div className="min-w-0 text-center">
        <h1 className="truncate text-base font-semibold">{title}</h1>
        <p className={`mt-px truncate text-xs font-semibold ${live ? 'text-emerald-400' : 'text-[#a1a1aa]'}`}>{status}</p>
      </div>
      {actions ?? <span />}
    </header>
  );
}

function CopyId({ sessionId }: { sessionId: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    // If the browser blocks copying, the ID is still selectable text.
    if (await copyText(sessionId)) {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }
  };
  return (
    <button
      type="button"
      onClick={() => void copy()}
      aria-label={copied ? 'Session ID copied' : 'Copy session ID'}
      className="grid h-9 w-9 shrink-0 place-items-center rounded-lg text-zinc-400 hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
    >
      {copied ? <Check aria-hidden="true" className="h-4 w-4 text-emerald-400" /> : <Copy aria-hidden="true" className="h-4 w-4" />}
    </button>
  );
}

function DetailRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex items-baseline justify-between gap-4 border-t border-[#1f1f23] py-2.5 first:border-t-0">
      <dt className="shrink-0 text-sm text-[#a1a1aa]">{label}</dt>
      <dd className="min-w-0 text-right text-sm font-medium text-zinc-200">{children}</dd>
    </div>
  );
}

function VisitDetails({ session, now }: { session: VisitorSession; now: number }) {
  const live = isSessionLive(session, now);
  return (
    <dl className="flex flex-col">
      <DetailRow label="Day">{longDate.format(new Date(session.startedAt))}</DetailRow>
      <DetailRow label="Started"><span className="font-mono tabular-nums">{formatTime(session.startedAt)}</span></DetailRow>
      <DetailRow label={live ? 'Status' : 'Ended'}>
        {live
          ? <span className="font-semibold text-emerald-400">At the door now</span>
          : <span className="font-mono tabular-nums">{formatTime(session.closedAt ?? session.endsAt)}</span>}
      </DetailRow>
      {!live && <DetailRow label="Duration"><span className="tabular-nums">{formatLength(visitLengthMs(session))}</span></DetailRow>}
      <DetailRow label="Presses"><span className="tabular-nums">{session.pressCount}</span></DetailRow>
      <DetailRow label="Photos"><span className="tabular-nums">{photoCount(session)}</span></DetailRow>
      <DetailRow label="Messages · replies"><span className="tabular-nums">{session.recordingCount} · {session.replies.length}</span></DetailRow>
      <div className="flex items-center justify-between gap-3 border-t border-[#1f1f23] pt-2.5">
        <dt className="shrink-0 text-sm text-[#a1a1aa]">Session ID</dt>
        <dd className="flex min-w-0 items-center gap-1">
          <span className="truncate font-mono text-[13px] text-zinc-300" title={session.sessionId}>{session.sessionId}</span>
          <CopyId sessionId={session.sessionId} />
        </dd>
      </div>
    </dl>
  );
}

/** Links to the visits either side of this one in the loaded list (newest first). */
function Neighbours({ sessions, session }: { sessions: VisitorSession[]; session: VisitorSession }) {
  const index = sessions.findIndex((candidate) => candidate.sessionId === session.sessionId);
  const newer = index > 0 ? sessions[index - 1] : null;
  const older = index >= 0 && index < sessions.length - 1 ? sessions[index + 1] : null;
  if (!newer && !older) return null;
  const link = 'inline-flex min-h-[44px] items-center gap-1 rounded-lg text-sm font-medium text-emerald-300 hover:text-emerald-200 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500';
  return (
    <nav aria-label="Other visits" className="flex items-center justify-between gap-3">
      {older
        ? <Link href={visitHref(older)} replace className={link}><ChevronLeft aria-hidden="true" className="h-4 w-4" />Older · {formatShortTime(older.startedAt)}</Link>
        : <span />}
      {newer && <Link href={visitHref(newer)} replace className={link}>Newer · {formatShortTime(newer.startedAt)}<ChevronRight aria-hidden="true" className="h-4 w-4" /></Link>}
    </nav>
  );
}

function Notice({ title, detail, children }: { title: string; detail?: string; children?: ReactNode }) {
  return (
    <div className="m-4 rounded-3xl border border-[#232327] bg-[#0c0c0e] px-6 py-12 text-center xl:m-0">
      <p className="text-[15px] font-semibold text-zinc-200">{title}</p>
      {detail && <p className="mx-auto mt-2 max-w-md text-sm text-[#a1a1aa]">{detail}</p>}
      {children}
    </div>
  );
}

// ---------------------------------------------------------------------------
// Phone layout

function MobileVisit({ session, sessions, now, canReply }: { session: VisitorSession; sessions: VisitorSession[]; now: number; canReply: boolean }) {
  const heading = visitHeading(session, now);
  const reply = useReplyWindow(session, now);
  const images = getSessionImages(session);
  const [photoKey, setPhotoKey] = useState<string | null>(null);
  const photo = images.find((image) => image.imageKey === photoKey) ?? images.at(-1) ?? null;
  const shownIndex = photo ? images.indexOf(photo) : -1;
  const latestPressId = session.presses.at(-1)?.id ?? null;

  const showPhoto = (imageKey: string) => {
    setPhotoKey(imageKey);
    window.scrollTo({ top: 0, behavior: 'smooth' });
  };

  return (
    <div className="flex flex-col">
      <MobileHeader
        title={heading.title}
        status={heading.status}
        live={heading.live}
        actions={(
          <VisitActionsMenu
            sessionId={session.sessionId}
            photoKey={fullSizeKey(photo)}
            buttonClassName="grid h-11 w-11 place-items-center rounded-xl text-zinc-200 hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
          />
        )}
      />

      <div className="relative aspect-[4/3] w-full bg-zinc-900">
        {photo
          ? (
            <>
              <VisitorPhoto
                key={session.sessionId}
                imageKey={photo.imageKey}
                cleanImageKey={photo.cleanImageKey}
                alt={`Photo ${shownIndex + 1} of ${images.length}, from press ${photo.pressNumber} at ${formatTime(photo.capturedAt)}`}
                priority
                showOriginalToggle
                toggleClassName="bottom-3 right-3"
              />
              <span className="absolute left-3 top-3 inline-flex h-7 items-center rounded-full bg-[rgba(9,9,11,0.72)] px-2.5 text-xs font-semibold text-zinc-200">
                Press {photo.pressNumber} · <span className="ml-1 tabular-nums">{formatTime(photo.capturedAt)}</span>
              </span>
              {images.length > 1 && (
                <span className="absolute right-3 top-3 inline-flex h-7 items-center rounded-full bg-[rgba(9,9,11,0.72)] px-2.5 text-xs font-semibold tabular-nums text-zinc-200">
                  {shownIndex + 1} / {images.length}
                </span>
              )}
            </>
          )
          : <NoPhoto session={session} />}
      </div>

      {images.length > 1 && (
        <div className="flex gap-2.5 overflow-x-auto px-4 pb-1 pt-3">
          {images.map((image, index) => {
            const current = index === shownIndex;
            return (
              <button
                key={image.imageKey}
                type="button"
                onClick={() => setPhotoKey(image.imageKey)}
                aria-pressed={current}
                aria-label={`Photo ${index + 1}, from press ${image.pressNumber} at ${formatTime(image.capturedAt)}`}
                className={`relative h-[50px] w-[68px] shrink-0 overflow-hidden rounded-[10px] border-2 bg-zinc-800 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-400 ${current ? 'border-zinc-100' : 'border-white/20'}`}
              >
                <VisitorPhoto imageKey={image.imageKey} cleanImageKey={image.cleanImageKey} alt="" />
              </button>
            );
          })}
        </div>
      )}

      <div className="px-4 pb-1 pt-3">
        <h2 className="text-[21px] font-bold tracking-[-0.02em]"><VisitTitleText session={session} /></h2>
        <p className="mt-1.5 text-sm text-[#a1a1aa]">{visitSubtitle(session, now)}</p>
      </div>

      <section aria-label="Conversation" className="p-4">
        <ConversationThread session={session} onShowPhoto={showPhoto} />
      </section>

      <section aria-label="Visit details" className="mx-4 rounded-[20px] border border-[#232327] bg-[#0c0c0e] px-4 py-2">
        <VisitDetails session={session} now={now} />
      </section>

      <div className={`px-4 pt-2 ${canReply ? 'pb-[calc(170px+env(safe-area-inset-bottom))]' : 'pb-[max(16px,env(safe-area-inset-bottom))]'}`}>
        <Neighbours sessions={sessions} session={session} />
      </div>

      {canReply && (
        <div className="fixed inset-x-0 bottom-0 z-40 flex flex-col gap-2.5 border-t border-[#1c1c20] bg-[#09090b] px-4 pt-3 pb-[max(18px,env(safe-area-inset-bottom))]">
          <div className="flex items-baseline justify-between text-[13px]">
            <span className="text-[#a1a1aa]">Reply window</span>
            <span className="font-semibold tabular-nums text-emerald-300">{reply.seconds} s left</span>
          </div>
          <div className="h-1 overflow-hidden rounded-full bg-[#232327]">
            <div className="h-full bg-emerald-400 transition-[width] duration-1000 ease-linear" style={{ width: `${reply.fraction * 100}%` }} />
          </div>
          <PttButton sessionId={session.sessionId} eventId={latestPressId} size="dock" />
          <p className="text-center text-xs text-[#a1a1aa]">Your reply plays on the doorbell speaker</p>
        </div>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------
// Desktop layout

function DesktopVisit({ session, sessions, now, isLatest }: { session: VisitorSession; sessions: VisitorSession[]; now: number; isLatest: boolean }) {
  const [photoKey, setPhotoKey] = useState<string | null>(null);
  const back = useBack();
  const images = getSessionImages(session);
  const photo = images.find((image) => image.imageKey === photoKey) ?? images.at(-1) ?? null;
  return (
    // Centred as one block with the Back row, matching Home.
    <div className="mx-auto flex w-full max-w-[calc(clamp(480px,calc((100vh-500px)*1.6),1152px)+444px)] flex-col gap-4">
      <div className="flex items-center justify-between gap-3">
        <button type="button" onClick={back} className="inline-flex h-10 items-center gap-2 rounded-[10px] border border-[#2c2c31] bg-[#0c0c0e] px-3.5 text-sm font-semibold text-zinc-200 hover:bg-[#151518] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500">
          <ArrowLeft aria-hidden="true" className="h-4 w-4" />
          Back
        </button>
        <VisitActionsMenu
          sessionId={session.sessionId}
          photoKey={fullSizeKey(photo)}
          buttonClassName="grid h-10 w-10 place-items-center rounded-[10px] border border-[#2c2c31] bg-[#0c0c0e] text-zinc-200 hover:bg-[#151518] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
        />
      </div>
      <div className="flex flex-wrap items-start gap-6">
        <div className="flex min-w-0 flex-[999_1_560px] flex-col gap-6 xl:max-w-[clamp(480px,calc((100vh-500px)*1.6),1152px)]">
          <VisitHero session={session} now={now} isLatest={isLatest} photoKey={photoKey} onPhotoChange={setPhotoKey} showOriginalToggle />
          <section className="flex flex-col gap-[18px] rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <CardTitle icon={MessagesSquare} tone="sky">Conversation</CardTitle>
              <div aria-hidden="true" className="flex gap-4 text-[13px] text-[#a1a1aa]">
                <span className="inline-flex items-center gap-1.5"><span className="h-2 w-2 rounded-full bg-emerald-400" />Visitor</span>
                <span className="inline-flex items-center gap-1.5"><span className="h-2 w-2 rounded-full bg-sky-400" />You</span>
              </div>
            </div>
            <ConversationThread session={session} onShowPhoto={setPhotoKey} />
          </section>
        </div>
        <aside className="flex min-w-0 flex-[1_1_340px] flex-col gap-6 xl:max-w-[420px]">
          <section className="flex flex-col gap-2 rounded-3xl border border-[#232327] bg-[#0c0c0e] px-[22px] pb-4 pt-5">
            <CardTitle icon={Info} tone="violet">Visit Details</CardTitle>
            <VisitDetails session={session} now={now} />
          </section>
          <div className="px-1"><Neighbours sessions={sessions} session={session} /></div>
        </aside>
      </div>
    </div>
  );
}

export default function VisitPage() {
  const params = useParams<{ sessionId: string }>();
  const sessionId = decodeURIComponent(params.sessionId);
  const {
    sessions,
    isLoadingSessions,
    sessionError,
    hasOlderSessions,
    isLoadingOlderSessions,
    loadOlderSessions,
  } = useSessionContext();
  const now = useNow(1000);
  const desktop = useMediaQuery('(min-width: 1280px)');
  const session = sessions.find((candidate) => candidate.sessionId === sessionId) ?? null;

  // A link to a visit older than the loaded list: keep loading older visits until it turns up.
  const missing = !session && !isLoadingSessions && sessions.length > 0;
  useEffect(() => {
    if (missing && hasOlderSessions && !isLoadingOlderSessions) void loadOlderSessions();
  }, [missing, hasOlderSessions, isLoadingOlderSessions, loadOlderSessions]);

  if (now === null || desktop === null) return <Notice title="Loading Visit…" />;

  if (!session) {
    const searching = isLoadingSessions || isLoadingOlderSessions || (missing && hasOlderSessions);
    const body = searching
      ? <Notice title="Loading Visit…" />
      : sessionError && sessions.length === 0
        ? <Notice title="Visit History Unavailable" detail="Cannot reach the gateway. Retrying automatically." />
        : (
          <Notice title="Visit Not Found" detail="No saved visit has this ID. Check the link, or find the visit in Activity.">
            <Link href="/activity" className="mt-4 inline-flex h-10 items-center rounded-[10px] border border-[#2c2c31] px-4 text-sm font-semibold text-zinc-200 hover:bg-[#151518] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500">
              Go to Activity
            </Link>
          </Notice>
        );
    return desktop ? body : <><MobileHeader title="Visit" status={searching ? 'Loading' : 'Not found'} live={false} />{body}</>;
  }

  const isLatest = session.sessionId === sessions[0]?.sessionId;
  const canReply = isSessionLive(session, now) && isLatest;

  return desktop
    ? <DesktopVisit session={session} sessions={sessions} now={now} isLatest={isLatest} />
    : <MobileVisit session={session} sessions={sessions} now={now} canReply={canReply} />;
}
