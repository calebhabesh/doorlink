'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import { Pause, Play } from 'lucide-react';
import { formatClockLength } from '../lib/visits';

interface WaveformPlayerProps {
  src: string;
  label: string;
  durationMs?: number | null;
  tone: 'visitor' | 'homeowner';
}

const TONES = {
  visitor: {
    bubble: 'border-emerald-400/25 bg-[#0d2219] rounded-[18px_18px_18px_6px]',
    button: 'bg-emerald-400 text-[#04291c] hover:bg-emerald-300',
    played: '#34d399',
    unplayed: 'rgba(52,211,153,0.35)',
  },
  homeowner: {
    bubble: 'border-sky-400/30 bg-[#0a2030] rounded-[18px_18px_6px_18px]',
    button: 'bg-sky-400 text-[#032434] hover:bg-sky-300',
    played: '#38bdf8',
    unplayed: 'rgba(56,189,248,0.4)',
  },
};

const MIN_BAR = 4;
const MAX_BAR = 30;

function barCount(seconds: number) {
  return Math.min(36, Math.max(12, Math.round(seconds * 4) + 4));
}

/** Loudness per bar, 0..1, from the decoded audio. */
async function decodePeaks(blob: Blob, bars: number): Promise<number[]> {
  const AudioContextClass = window.AudioContext
    || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
  const context = new AudioContextClass();
  try {
    const buffer = await context.decodeAudioData(await blob.arrayBuffer());
    const data = buffer.getChannelData(0);
    const size = Math.max(1, Math.floor(data.length / bars));
    const levels = Array.from({ length: bars }, (_, bar) => {
      let sum = 0;
      for (let i = bar * size; i < Math.min(data.length, (bar + 1) * size); i++) sum += data[i] * data[i];
      return Math.sqrt(sum / size);
    });
    const loudest = Math.max(...levels, 1e-6);
    return levels.map((level) => level / loudest);
  } finally {
    void context.close();
  }
}

/**
 * Chat-bubble audio player. The bars are the recording's real loudness,
 * decoded in the browser; until that finishes they are drawn flat.
 */
export default function WaveformPlayer({ src, label, durationMs, tone }: WaveformPlayerProps) {
  const audioRef = useRef<HTMLAudioElement>(null);
  const [playing, setPlaying] = useState(false);
  const [current, setCurrent] = useState(0);
  const [duration, setDuration] = useState((durationMs ?? 0) / 1000);
  const [peaks, setPeaks] = useState<number[] | null>(null);
  const [objectUrl, setObjectUrl] = useState<string | null>(null);
  const bars = useMemo(() => barCount((durationMs ?? 0) / 1000), [durationMs]);
  const t = TONES[tone];

  // Download once: the same blob feeds the waveform and the <audio> element.
  useEffect(() => {
    let cancelled = false;
    let url: string | null = null;
    setPeaks(null);
    setObjectUrl(null);
    (async () => {
      try {
        const response = await fetch(src);
        if (!response.ok) return;
        const blob = await response.blob();
        if (cancelled) return;
        url = URL.createObjectURL(blob);
        setObjectUrl(url);
        const decoded = await decodePeaks(blob, bars);
        if (!cancelled) setPeaks(decoded);
      } catch {
        // Keep the flat bars; the <audio> element still streams from src.
      }
    })();
    return () => {
      cancelled = true;
      if (url) URL.revokeObjectURL(url);
    };
  }, [src, bars]);

  const toggle = async () => {
    const audio = audioRef.current;
    if (!audio) return;
    if (audio.paused) {
      try {
        await audio.play();
      } catch (error) {
        console.error('Audio playback failed', error);
      }
    } else {
      audio.pause();
    }
  };

  const progress = duration > 0 ? current / duration : 0;
  const shown = playing || current > 0 ? current : duration;

  return (
    <div className={`inline-flex min-w-0 max-w-full items-center gap-3 border py-2 pl-2 pr-4 xl:py-2.5 xl:pl-2.5 ${t.bubble}`}>
      <audio
        ref={audioRef}
        src={objectUrl ?? src}
        preload="metadata"
        onLoadedMetadata={(event) => Number.isFinite(event.currentTarget.duration) && event.currentTarget.duration > 0 && setDuration(event.currentTarget.duration)}
        onTimeUpdate={(event) => setCurrent(event.currentTarget.currentTime)}
        onPlay={() => setPlaying(true)}
        onPause={() => setPlaying(false)}
        onEnded={() => {
          setPlaying(false);
          setCurrent(0);
        }}
      />
      <button
        type="button"
        onClick={() => void toggle()}
        aria-label={`${playing ? 'Pause' : 'Play'} ${label}`}
        className={`grid h-11 w-11 shrink-0 place-items-center rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-white/70 xl:h-9 xl:w-9 ${t.button}`}
      >
        {playing
          ? <Pause aria-hidden="true" className="h-4 w-4 fill-current xl:h-3.5 xl:w-3.5" />
          : <Play aria-hidden="true" className="ml-0.5 h-4 w-4 fill-current xl:h-3.5 xl:w-3.5" />}
      </button>
      <div className="relative flex h-8 min-w-0 items-center gap-0.5 overflow-hidden">
        {Array.from({ length: bars }, (_, index) => {
          const level = peaks?.[index] ?? 0;
          return (
            <span
              key={index}
              aria-hidden="true"
              className="w-[3px] shrink-0 rounded-sm"
              style={{
                height: Math.round(MIN_BAR + level * (MAX_BAR - MIN_BAR)),
                background: (index + 0.5) / bars <= progress ? t.played : t.unplayed,
              }}
            />
          );
        })}
        <input
          type="range"
          min={0}
          max={duration || 0}
          step="0.05"
          value={Math.min(current, duration || 0)}
          onChange={(event) => {
            const next = Number(event.target.value);
            if (audioRef.current) audioRef.current.currentTime = next;
            setCurrent(next);
          }}
          aria-label={`Seek ${label}`}
          className="absolute inset-0 h-full w-full cursor-pointer opacity-0"
        />
      </div>
      <span className="shrink-0 font-mono text-[13px] tabular-nums text-zinc-300">{formatClockLength(shown * 1000)}</span>
    </div>
  );
}
