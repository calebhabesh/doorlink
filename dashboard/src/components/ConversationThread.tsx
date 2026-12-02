'use client';

import { Bell, Check, Clock3, Mic } from 'lucide-react';
import type { HomeownerReply, VisitorPress, VisitorRecording, VisitorSession } from '../lib/visitorSessions';
import { formatTime } from '../lib/dateFormat';
import VisitorPhoto from './VisitorPhoto';
import WaveformPlayer from './WaveformPlayer';

const MEDIA_BASE_URL = '/api/events/media';

type ThreadItem =
  | { kind: 'presses'; at: number; presses: VisitorPress[]; first: boolean }
  | { kind: 'message'; at: number; press: VisitorPress; recording: VisitorRecording; index: number }
  | { kind: 'reply'; at: number; reply: HomeownerReply };

/**
 * Chronological thread: presses as centred divider lines (consecutive presses
 * without a message between them share one line), visitor messages on the
 * left, homeowner replies on the right.
 */
function buildThread(session: VisitorSession): ThreadItem[] {
  const events: Array<
    | { kind: 'press'; at: number; press: VisitorPress }
    | { kind: 'message'; at: number; press: VisitorPress; recording: VisitorRecording; index: number }
    | { kind: 'reply'; at: number; reply: HomeownerReply }
  > = [];
  let messageIndex = 0;
  for (const press of session.presses) {
    events.push({ kind: 'press', at: Date.parse(press.pressedAt), press });
    for (const recording of press.recordings) {
      messageIndex += 1;
      events.push({ kind: 'message', at: Date.parse(recording.createdAt), press, recording, index: messageIndex });
    }
  }
  for (const reply of session.replies) events.push({ kind: 'reply', at: Date.parse(reply.createdAt), reply });

  const order = { press: 0, message: 1, reply: 2 };
  events.sort((left, right) => left.at - right.at || order[left.kind] - order[right.kind]);

  const items: ThreadItem[] = [];
  for (const event of events) {
    if (event.kind !== 'press') {
      items.push(event);
      continue;
    }
    const previous = items.at(-1);
    if (previous?.kind === 'presses') previous.presses.push(event.press);
    else items.push({ kind: 'presses', at: event.at, presses: [event.press], first: items.length === 0 });
  }
  return items;
}

function photoNumbers(session: VisitorSession) {
  const numbers = new Map<string, number>();
  for (const press of session.presses) {
    if (press.imageKey && !numbers.has(press.imageKey)) numbers.set(press.imageKey, numbers.size + 1);
  }
  return numbers;
}

function PressDivider({
  presses,
  first,
  photos,
  onShowPhoto,
}: {
  presses: VisitorPress[];
  first: boolean;
  photos: Map<string, number>;
  onShowPhoto?: (imageKey: string) => void;
}) {
  const head = presses[0];
  const last = presses.at(-1)!;
  const numbers = presses.flatMap((press) => (press.imageKey ? [photos.get(press.imageKey)!] : []));
  const pending = presses.some((press) => press.state === 'PHOTO_PENDING' && !press.imageKey);
  const what = presses.length === 1
    ? (first ? 'Doorbell pressed' : 'Pressed again')
    : `${first ? 'Pressed' : 'Pressed again'} ${presses.length} times`;
  const photoText = numbers.length === 0
    ? (pending ? 'photo pending' : null)
    : numbers.length === 1
      ? `photo ${numbers[0]}`
      : `photos ${numbers[0]}–${numbers.at(-1)}`;
  const time = presses.length === 1
    ? formatTime(head.pressedAt)
    : `${formatTime(head.pressedAt)} – ${formatTime(last.pressedAt)}`;
  const thumbPress = !first ? presses.find((press) => press.imageKey) : undefined;

  const thumb = thumbPress?.imageKey ? (
    <span className="relative h-5 w-7 shrink-0 overflow-hidden rounded-[5px] bg-zinc-800">
      <VisitorPhoto imageKey={thumbPress.imageKey} cleanImageKey={thumbPress.cleanImageKey} alt="" />
    </span>
  ) : <Bell aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />;

  const content = (
    <>
      {thumb}
      <span>
        {what}
        {photoText && <> · {photoText}</>}
        {' · '}
        <span className="font-mono tabular-nums">{time}</span>
      </span>
    </>
  );

  return (
    <div className="flex items-center gap-3 text-[13px] text-[#8b8b94]">
      <span aria-hidden="true" className="h-px flex-1 bg-[#1f1f23]" />
      {thumbPress?.imageKey && onShowPhoto ? (
        <button
          type="button"
          onClick={() => onShowPhoto(thumbPress.imageKey!)}
          className="inline-flex min-h-[44px] items-center gap-2 rounded-lg px-1 text-center hover:text-zinc-200 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 xl:min-h-0"
          aria-label={`${what}, ${photoText ?? 'no photo'}, ${time}. Show this photo above.`}
        >
          {content}
        </button>
      ) : (
        <span className="inline-flex items-center gap-2 text-center">{content}</span>
      )}
      <span aria-hidden="true" className="h-px flex-1 bg-[#1f1f23]" />
    </div>
  );
}

export default function ConversationThread({
  session,
  onShowPhoto,
}: {
  session: VisitorSession;
  /** Called with a press's image key when its divider thumbnail is clicked. */
  onShowPhoto?: (imageKey: string) => void;
}) {
  const items = buildThread(session);
  const photos = photoNumbers(session);
  const hasConversation = items.some((item) => item.kind !== 'presses');

  return (
    <div className="flex flex-col gap-4 xl:gap-[18px]">
      {items.map((item) => {
        if (item.kind === 'presses') {
          return (
            <PressDivider
              key={`presses-${item.presses[0].pressId ?? item.presses[0].id}`}
              presses={item.presses}
              first={item.first}
              photos={photos}
              onShowPhoto={onShowPhoto}
            />
          );
        }

        if (item.kind === 'message') {
          const held = item.press.durationMs ? ` · held ${(item.press.durationMs / 1000).toFixed(1)} s` : '';
          return (
            <div key={`message-${item.recording.recordingId}`} className="flex max-w-[88%] items-end gap-2.5 xl:max-w-[78%]">
              <span aria-hidden="true" className="hidden h-8 w-8 shrink-0 place-items-center rounded-full bg-emerald-400/10 text-emerald-400 xl:grid">
                <Mic className="h-4 w-4" />
              </span>
              <div className="flex min-w-0 flex-col gap-1.5">
                <WaveformPlayer
                  src={`${MEDIA_BASE_URL}/${item.recording.cleanAudioKey || item.recording.audioKey}`}
                  durationMs={item.recording.durationMs}
                  label={`visitor message ${item.index}`}
                  tone="visitor"
                />
                <span className="pl-1.5 text-xs text-[#8b8b94]">
                  Voice message{held} · <span className="font-mono tabular-nums">{formatTime(item.recording.createdAt)}</span>
                </span>
              </div>
            </div>
          );
        }

        const delivered = Boolean(item.reply.deliveredAt);
        return (
          <div key={`reply-${item.reply.messageId}`} className="flex max-w-[80%] flex-col items-end gap-1.5 self-end xl:max-w-[78%]">
            <WaveformPlayer
              src={`${MEDIA_BASE_URL}/${item.reply.audioKey}`}
              durationMs={item.reply.durationMs}
              label="your reply"
              tone="homeowner"
            />
            <span className="inline-flex items-center gap-1.5 pr-1.5 text-xs text-[#8b8b94]">
              You · <span className="font-mono tabular-nums">{formatTime(item.reply.createdAt)}</span> ·
              {delivered
                ? <><Check aria-hidden="true" className="h-[13px] w-[13px] text-sky-400" />Played at the door</>
                : <><Clock3 aria-hidden="true" className="h-[13px] w-[13px]" />Waiting to play</>}
            </span>
          </div>
        );
      })}
      {!hasConversation && (
        <p className="text-center text-sm text-[#a1a1aa]">No voice messages or replies in this visit.</p>
      )}
    </div>
  );
}
