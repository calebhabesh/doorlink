'use client';

import { useState, useRef, useEffect } from 'react';
import { HardDrive, ChevronDown, LogOut } from 'lucide-react';
import { useSignOut } from '../../../lib/useSignOut';

interface SystemSettings {
  id?: number;
  retentionDays: number;
  cameraQuality?: string;
  notificationsEnabled?: boolean;
}

export default function Settings() {
  const [settings, setSettings] = useState<SystemSettings | null>(null);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const signOut = useSignOut();
  const [toast, setToast] = useState<{ message: string; isError?: boolean } | null>(null);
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
  }, []);

  const showToast = (message: string, isError = false) => {
    setToast({ message, isError });
    if (timeoutRef.current) clearTimeout(timeoutRef.current);
    timeoutRef.current = setTimeout(() => setToast(null), 3000);
  };

  const handleRetentionChange = async (days: number) => {
    if (!settings || saving) return;
    const previous = settings;
    const payload = { ...settings, retentionDays: days };
    setSaving(true);

    try {
      const response = await fetch('/api/system/settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });

      if (!response.ok) {
        throw new Error(`Server returned HTTP ${response.status}`);
      }

      const savedData: SystemSettings = await response.json();
      setSettings(savedData);
      showToast('Saved');
    } catch (err) {
      console.error('Failed to save retention policy', err);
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
          {/* Storage & Event Retention Policy (backed by gateway retention service) */}
          <section className="rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6">
            <h2 className="mb-5 flex items-center gap-2.5 text-lg font-semibold">
              <HardDrive aria-hidden="true" className="h-5 w-5 text-emerald-400" />
              Storage and retention
            </h2>

            <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-center">
              <div>
                <h3 id="retention-label" className="text-[15px] font-semibold text-zinc-200">Keep photos and recordings for</h3>
                <p className="mt-1 text-sm text-[#a1a1aa]">
                  How long to keep visitor recordings and snapshot images before cleanup by the gateway retention job.
                </p>
              </div>
              <div className="relative w-fit shrink-0">
                <select 
                  value={settings.retentionDays}
                  disabled={saving}
                  onChange={(e) => void handleRetentionChange(parseInt(e.target.value, 10))}
                  aria-labelledby="retention-label"
                  className="h-11 cursor-pointer appearance-none rounded-xl border border-[#2c2c31] bg-[#111113] pl-4 pr-10 text-sm font-medium text-zinc-200 transition-colors focus:border-emerald-500 focus:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 disabled:opacity-60"
                >
                  <option value="7">7 days</option>
                  <option value="30">30 days</option>
                  <option value="90">90 days</option>
                  <option value="0">Forever</option>
                </select>
                <ChevronDown aria-hidden="true" className="pointer-events-none absolute right-3 top-1/2 h-4 w-4 -translate-y-1/2 text-zinc-400" />
              </div>
            </div>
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
