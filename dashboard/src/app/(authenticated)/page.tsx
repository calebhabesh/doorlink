'use client';

import { useState } from 'react';
import { Camera, MessagesSquare } from 'lucide-react';
import CardTitle from '../../components/CardTitle';
import ConversationThread from '../../components/ConversationThread';
import RecentVisits from '../../components/RecentVisits';
import TodayCard from '../../components/TodayCard';
import VisitHero from '../../components/VisitHero';
import { visitHref } from '../../lib/visits';
import { coveredSince } from '../../lib/activity';
import { useSessionContext } from '../../context/SessionContext';
import { useNow } from '../../lib/useNow';

function EmptyHero({ loading, error }: { loading: boolean; error: string | null }) {
  return (
    <article className="overflow-hidden rounded-[22px] border border-[#232327] bg-[#0c0c0e] xl:rounded-3xl">
      <div className="relative grid aspect-[4/3] place-items-center bg-zinc-900 px-6 text-center xl:aspect-[16/10]">
        <div>
          <Camera aria-hidden="true" className={`mx-auto mb-3 h-9 w-9 text-zinc-500 ${loading ? 'animate-pulse motion-reduce:animate-none' : ''}`} />
          <p className="text-lg font-semibold text-zinc-200">
            {loading ? 'Loading Recent Visits' : error ? 'Visit History Unavailable' : 'No Visits Yet'}
          </p>
          <p className="mx-auto mt-2 max-w-md text-sm text-[#a1a1aa]">
            {error
              ? 'Cannot reach the gateway. Retrying automatically.'
              : 'The next doorbell press will appear here automatically.'}
          </p>
        </div>
      </div>
    </article>
  );
}

export default function Home() {
  const {
    sessions,
    activeSessionId,
    setActiveSessionId,
    isLoadingSessions,
    sessionError,
    hasOlderSessions,
  } = useSessionContext();
  const now = useNow(1000);
  const [picked, setPicked] = useState<{ sessionId: string; imageKey: string } | null>(null);

  const session = sessions.find((candidate) => candidate.sessionId === activeSessionId) ?? sessions[0] ?? null;
  const isLatest = Boolean(session && session.sessionId === sessions[0]?.sessionId);
  const photoKey = picked && session && picked.sessionId === session.sessionId ? picked.imageKey : null;

  const showPhoto = (imageKey: string) => {
    if (!session) return;
    setPicked({ sessionId: session.sessionId, imageKey });
  };

  // Desktop rows pick the hero's visit; phone rows link to the visit page.
  const select = (sessionId: string) => setActiveSessionId(sessionId);

  if (!session || now === null) {
    return (
      <div className="flex flex-col gap-4">
        <EmptyHero loading={isLoadingSessions || now === null} error={sessionError} />
      </div>
    );
  }

  return (
    // Desktop: the two columns sit centred as one block, as wide as their caps allow.
    <div className="flex flex-wrap items-start gap-4 xl:mx-auto xl:w-full xl:max-w-[calc(clamp(480px,calc((100vh-500px)*1.6),1152px)+424px)] xl:gap-6">
      {/* Desktop: the column's width follows the window height, so the 16:10 photo shrinks as a whole and the Conversation card stays in view. */}
      <div className="flex min-w-0 flex-[999_1_560px] flex-col gap-4 xl:gap-6 xl:max-w-[clamp(480px,calc((100vh-500px)*1.6),1152px)]">
        <VisitHero session={session} now={now} isLatest={isLatest} photoKey={photoKey} onPhotoChange={showPhoto} openHref={visitHref(session)} />

        {/* Phones read the conversation on the visit page. */}
        <section className="hidden flex-col gap-[18px] rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6 xl:flex">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <CardTitle icon={MessagesSquare} tone="sky">Conversation</CardTitle>
            <div aria-hidden="true" className="flex gap-4 text-[13px] text-[#a1a1aa]">
              <span className="inline-flex items-center gap-1.5"><span className="h-2 w-2 rounded-full bg-emerald-400" />Visitor</span>
              <span className="inline-flex items-center gap-1.5"><span className="h-2 w-2 rounded-full bg-sky-400" />You</span>
            </div>
          </div>
          <ConversationThread session={session} onShowPhoto={showPhoto} />
        </section>
      </div>

      <aside className="flex min-w-0 flex-[1_1_380px] flex-col gap-4 xl:max-w-[400px] xl:gap-6">
        <TodayCard sessions={sessions} now={now} since={coveredSince(sessions, hasOlderSessions)} />
        <div className="hidden xl:block">
          <RecentVisits sessions={sessions} now={now} selectedId={session.sessionId} heroId={session.sessionId} onSelect={select} variant="desktop" />
        </div>
        <div className="xl:hidden">
          <RecentVisits sessions={sessions} now={now} selectedId={session.sessionId} heroId={session.sessionId} onSelect={select} variant="mobile" />
        </div>
      </aside>
    </div>
  );
}
