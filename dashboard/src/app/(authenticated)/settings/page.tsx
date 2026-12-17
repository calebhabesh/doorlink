'use client';

import { useState, useRef, useEffect } from 'react';
import { HardDrive, ChevronDown, LogOut, TriangleAlert } from 'lucide-react';
import { useSignOut } from '../../../lib/useSignOut';

interface SystemSettings {
  id?: number;
  storageLimitGb: number;
  cameraQuality?: string;
  notificationsEnabled?: boolean;
}

// The gateway accepts only these, in decimal gigabytes.
const STORAGE_LIMITS_GB = [1, 5, 10, 20];
const BYTES_PER_GB = 1_000_000_000;

/** Decimal units, to match the limit: 820 KB, 1.7 MB, 340 MB, 1.25 GB. */
function formatBytes(bytes: number): string {
  if (bytes < 1_000_000) return `${Math.max(1, Math.round(bytes / 1000))} KB`;
  if (bytes < BYTES_PER_GB) {
    const mb = bytes / 1_000_000;
    return `${mb < 100 ? mb.toFixed(1) : Math.round(mb)} MB`;
  }
  return `${(bytes / BYTES_PER_GB).toFixed(2)} GB`;
}

/**
 * Space used against the limit. The fill turns amber from 90% and keeps a
 * dot's width while anything is stored, so the bar never looks empty when it
 * is not; the figure above it gives the exact amount.
 */
function StorageMeter({ usedBytes, limitGb }: { usedBytes: number; limitGb: number }) {
  const limitBytes = limitGb * BYTES_PER_GB;
  const share = usedBytes / limitBytes;
  const over = usedBytes > limitBytes;
  const warn = share >= 0.9;
  // Rounded down, so it reads 100% only when full.
  const percent = share < 0.01 ? 'Under 1%' : `${Math.floor(share * 100)}%`;
  const used = usedBytes === 0 ? 'Nothing' : formatBytes(usedBytes);

  return (
    <div className="mt-6 border-t border-[#232327] pt-5">
      <div className="flex items-baseline justify-between gap-3">
        <p className="text-[15px] text-zinc-300">
          <span className="font-semibold tabular-nums text-zinc-100">{used}</span> used of {limitGb} GB
        </p>
        {!over && <p className="text-sm tabular-nums text-[#a1a1aa]">{percent}</p>}
      </div>
      <div
        role="meter"
        aria-label="Storage used"
        aria-valuemin={0}
        aria-valuemax={limitBytes}
        aria-valuenow={Math.min(usedBytes, limitBytes)}
        aria-valuetext={`${used} used of ${limitGb} GB`}
        className={`mt-3 h-2 overflow-hidden rounded-full ${warn ? 'bg-amber-400/15' : 'bg-emerald-400/15'}`}
      >
        <div
          className={`h-full rounded-full ${warn ? 'bg-amber-400' : 'bg-emerald-400'}`}
          style={{ width: `${Math.min(100, share * 100)}%`, minWidth: usedBytes > 0 ? 8 : 0 }}
        />
      </div>
      {over && (
        <p className="mt-3 flex items-start gap-2 text-sm text-amber-300">
          <TriangleAlert aria-hidden="true" className="mt-0.5 h-4 w-4 shrink-0" />
          {formatBytes(usedBytes - limitBytes)} over the limit. The oldest visits will be deleted at 3 AM to make room.
        </p>
      )}
    </div>
  );
}

export default function Settings() {
  const [settings, setSettings] = useState<SystemSettings | null>(null);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const signOut = useSignOut();
  const [toast, setToast] = useState<{ message: string; isError?: boolean } | null>(null);
  const [usedBytes, setUsedBytes] = useState<number | null>(null);
  const [usageError, setUsageError] = useState(false);
  const timeoutRef = useRef<NodeJS.Timeout | null>(null);

  useEffect(() => {
    fetch('/api/system/settings')
      .then((res) => {
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        return res.json();
      })
      .then((data: SystemSettings) => {
        setSettings(data);
        setLoading(false);
      })
      .catch((err) => {
        console.error('Failed to fetch settings', err);
        setLoading(false);
      });
    fetch('/api/system/storage', { cache: 'no-store' })
      .then((res) => {
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        return res.json();
      })
      .then((data: { usedBytes: number }) => setUsedBytes(data.usedBytes))
      .catch((err) => {
        console.error('Failed to fetch storage usage', err);
        setUsageError(true);
      });
  }, []);

  const showToast = (message: string, isError = false) => {
    setToast({ message, isError });
    if (timeoutRef.current) clearTimeout(timeoutRef.current);
    timeoutRef.current = setTimeout(() => setToast(null), 3000);
  };

  const handleLimitChange = async (limitGb: number) => {
    if (!settings || saving) return;
    const previous = settings;
    setSettings({ ...settings, storageLimitGb: limitGb });
    setSaving(true);

    try {
      const response = await fetch('/api/system/settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ storageLimitGb: limitGb }),
      });

      if (!response.ok) {
        throw new Error(`Server returned HTTP ${response.status}`);
      }

      const savedData: SystemSettings = await response.json();
      setSettings(savedData);
      showToast('Saved');
    } catch (err) {
      console.error('Failed to save the storage limit', err);
      setSettings(previous);
      showToast('Could not save. Try again.', true);
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="w-full max-w-[800px] mx-auto flex flex-col h-full relative flex-1">
      {/* Toast Notification */}
      {toast && (
        <div className="absolute -top-4 right-0 z-50 animate-slide-in">
          <div role="status" className="flex items-center gap-3 rounded-xl border border-[#2c2c31] bg-[#17171a] px-5 py-3.5 shadow-2xl">
            <div className={`w-2 h-2 rounded-full ${toast.isError ? 'bg-rose-500' : 'bg-emerald-500'}`} />
            <p className="text-zinc-200 text-sm font-medium">{toast.message}</p>
          </div>
        </div>
      )}

      {/* The shell header carries the page title. */}
      {loading || !settings ? (
        <div className="flex flex-1 items-center justify-center py-12">
          <p className="text-sm text-[#a1a1aa]">{loading ? 'Loading settings…' : 'Settings are unavailable. Check that the gateway is running.'}</p>
        </div>
      ) : (
        <div className="space-y-6">
          {/* Backed by the gateway's StorageLimitService, which runs at 3 AM. */}
          <section className="rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6">
            <h2 className="mb-5 flex items-center gap-2.5 text-lg font-semibold">
              <HardDrive aria-hidden="true" className="h-5 w-5 text-emerald-400" />
              Storage
            </h2>

            <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-center">
              <div>
                <h3 id="storage-limit-label" className="text-[15px] font-semibold text-zinc-200">Keep photos and recordings up to</h3>
                <p className="mt-1 text-sm text-[#a1a1aa]">
                  Every visit is kept until photos and recordings reach this size. Then the oldest visits are deleted at 3 AM to make room.
                </p>
              </div>
              <div className="relative w-fit shrink-0">
                <select
                  value={settings.storageLimitGb}
                  disabled={saving}
                  onChange={(e) => void handleLimitChange(parseInt(e.target.value, 10))}
                  aria-labelledby="storage-limit-label"
                  className="h-11 cursor-pointer appearance-none rounded-xl border border-[#2c2c31] bg-[#111113] pl-4 pr-10 text-sm font-medium text-zinc-200 transition-colors focus:border-emerald-500 focus:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 disabled:opacity-60"
                >
                  {STORAGE_LIMITS_GB.map((gb) => (
                    <option key={gb} value={gb}>{gb} GB</option>
                  ))}
                </select>
                <ChevronDown aria-hidden="true" className="pointer-events-none absolute right-3 top-1/2 h-4 w-4 -translate-y-1/2 text-zinc-400" />
              </div>
            </div>

            {usedBytes !== null
              ? <StorageMeter usedBytes={usedBytes} limitGb={settings.storageLimitGb} />
              : (
                <p className="mt-6 border-t border-[#232327] pt-5 text-sm text-[#a1a1aa]">
                  {usageError ? 'Space used is unavailable. Check that storage is running.' : 'Checking space used…'}
                </p>
              )}
          </section>
        </div>
      )}

      {/* The desktop sidebar has Sign out; on phones the tab bar has no room for it. */}
      <button
        type="button"
        onClick={() => void signOut()}
        className="mt-8 inline-flex h-11 items-center gap-3 self-start rounded-xl border border-[#2c2c31] px-4 text-[15px] font-medium text-zinc-300 hover:bg-zinc-900 hover:text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 xl:hidden"
      >
        <LogOut aria-hidden="true" className="h-[18px] w-[18px]" />
        Sign out
      </button>
    </div>
  );
}
