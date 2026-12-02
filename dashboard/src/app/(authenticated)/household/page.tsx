'use client';

import { FormEvent, useCallback, useEffect, useState } from 'react';
import { Check, Copy, Link2, Pencil, ShieldCheck, Smartphone, UserPlus, X } from 'lucide-react';
import { formatDateTime } from '../../../lib/dateFormat';

type Device = {
  id: number;
  name: string;
  createdAt: string;
  lastSeenAt: string;
  expiresAt: string;
  revokedAt: string | null;
  userAgent: string | null;
};

type Member = {
  id: number;
  name: string;
  email: string;
  role: 'OWNER' | 'MEMBER';
  createdAt: string;
  disabledAt: string | null;
  devices: Device[];
};

type Invitation = {
  memberId: number;
  name: string;
  email: string;
  enrollmentUrl: string;
  expiresAt: string;
};

type Session = {
  sessionId: number;
  deviceName: string;
  role: 'OWNER' | 'MEMBER';
};

export default function HouseholdPage() {
  const [members, setMembers] = useState<Member[]>([]);
  const [isOwner, setIsOwner] = useState(false);
  const [currentSession, setCurrentSession] = useState<Session | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [invitation, setInvitation] = useState<Invitation | null>(null);
  const [copied, setCopied] = useState(false);
  const [editingDeviceId, setEditingDeviceId] = useState<number | null>(null);
  const [editingName, setEditingName] = useState('');
  const [savingDeviceId, setSavingDeviceId] = useState<number | null>(null);

  const load = useCallback(async () => {
    const [membersResponse, sessionResponse] = await Promise.all([
      fetch('/api/household/members', { cache: 'no-store' }),
      fetch('/api/household/session', { cache: 'no-store' }),
    ]);
    if (!membersResponse.ok || !sessionResponse.ok) {
      const failedResponse = !membersResponse.ok ? membersResponse : sessionResponse;
      const body = await failedResponse.json().catch(() => ({ error: 'Could not load household' }));
      throw new Error(body.error ?? 'Could not load household');
    }
    const [loadedMembers, session]: [Member[], Session] = await Promise.all([
      membersResponse.json(),
      sessionResponse.json(),
    ]);
    setMembers(loadedMembers);
    setIsOwner(session.role === 'OWNER');
    setCurrentSession(session);
  }, []);

  useEffect(() => {
    load().catch((reason) => setError(reason.message)).finally(() => setLoading(false));
  }, [load]);

  async function addMember(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    const form = event.currentTarget;
    const data = new FormData(form);
    const response = await fetch('/api/household/members', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: data.get('name'), email: data.get('email') }),
    });
    const body = await response.json().catch(() => ({}));
    if (!response.ok) {
      setError(body.error ?? 'Could not add household member');
      return;
    }
    form.reset();
    setInvitation(body);
    await load();
  }

  async function newDeviceLink(memberId: number) {
    setError(null);
    const response = await fetch(`/api/household/members/${memberId}/invitations`, { method: 'POST' });
    const body = await response.json().catch(() => ({}));
    if (!response.ok) return setError(body.error ?? 'Could not create enrollment link');
    setInvitation(body);
    setCopied(false);
  }

  function startEditingDevice(device: Device) {
    setEditingDeviceId(device.id);
    setEditingName(device.name);
    setError(null);
  }

  function cancelEditingDevice() {
    setEditingDeviceId(null);
    setEditingName('');
  }

  async function handleRenameDevice(event: FormEvent<HTMLFormElement>, deviceId: number) {
    event.preventDefault();
    const trimmed = editingName.trim();
    if (!trimmed) return;
    setSavingDeviceId(deviceId);
    setError(null);
    try {
      const response = await fetch(`/api/household/devices/${deviceId}`, {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: trimmed }),
      });
      const body = await response.json().catch(() => ({}));
      if (!response.ok) {
        setError(body.error ?? 'Could not rename device');
        return;
      }
      setEditingDeviceId(null);
      setEditingName('');
      await load();
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : 'Could not rename device');
    } finally {
      setSavingDeviceId(null);
    }
  }

  async function revokeDevice(deviceId: number) {
    if (!window.confirm('Revoke this device now? It will need a new enrollment link to regain access.')) return;
    const response = await fetch(`/api/household/devices/${deviceId}`, { method: 'DELETE' });
    if (!response.ok) {
      const body = await response.json().catch(() => ({ error: 'Could not revoke device' }));
      return setError(body.error ?? 'Could not revoke device');
    }
    if (deviceId === currentSession?.sessionId) {
      window.location.assign('/access');
      return;
    }
    await load();
  }

  async function disableMember(member: Member) {
    if (!window.confirm(`Remove ${member.name} and revoke every device?`)) return;
    const response = await fetch(`/api/household/members/${member.id}`, { method: 'DELETE' });
    if (!response.ok) return setError('Could not remove household member');
    await load();
  }

  async function copyInvitation() {
    if (!invitation) return;
    await navigator.clipboard.writeText(invitation.enrollmentUrl);
    setCopied(true);
  }

  return (
    <div className="mx-auto w-full max-w-5xl space-y-6 flex-1">
      {/* The shell header carries the page title. */}
      <p className="text-sm text-[#a1a1aa]">
        {isOwner ? 'Enroll browsers once, then revoke individual devices whenever needed.' : 'People who have access to this doorbell.'}
      </p>

      {currentSession && (
        <div className="flex items-center gap-3 rounded-2xl border border-emerald-500/30 bg-emerald-500/[0.07] px-4 py-3">
          <Smartphone aria-hidden="true" className="h-5 w-5 shrink-0 text-emerald-400" />
          <p className="min-w-0 text-sm text-zinc-300">
            <span className="font-semibold text-emerald-300">This device:</span>{' '}
            <span className="font-semibold text-zinc-100">{currentSession.deviceName}</span>
          </p>
        </div>
      )}

      {error && (
        <div role="alert" className="flex items-center justify-between gap-3 rounded-2xl border border-rose-500/30 bg-rose-500/10 py-2 pl-4 pr-2 text-sm text-rose-200">
          <span>{error}</span>
          <button type="button" onClick={() => setError(null)} aria-label="Dismiss error" className="grid h-10 w-10 shrink-0 place-items-center rounded-lg text-rose-300 hover:text-rose-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-rose-400">
            <X aria-hidden="true" className="h-4 w-4" />
          </button>
        </div>
      )}

      {isOwner && (
        <form onSubmit={addMember} className="grid gap-4 rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6 sm:grid-cols-[1fr_1.4fr_auto] sm:items-end">
          <label className="text-sm font-medium text-zinc-300">
            Name
            <input
              name="name"
              required
              maxLength={100}
              className="mt-2 h-11 w-full rounded-xl border border-[#2c2c31] bg-[#111113] px-4 text-[15px] text-zinc-100 outline-none focus:border-emerald-500 focus-visible:ring-2 focus-visible:ring-emerald-500"
            />
          </label>
          <label className="text-sm font-medium text-zinc-300">
            Email
            <input
              name="email"
              type="email"
              required
              className="mt-2 h-11 w-full rounded-xl border border-[#2c2c31] bg-[#111113] px-4 text-[15px] text-zinc-100 outline-none focus:border-emerald-500 focus-visible:ring-2 focus-visible:ring-emerald-500"
            />
          </label>
          <button
            type="submit"
            className="inline-flex h-11 items-center justify-center gap-2 rounded-xl bg-emerald-500 px-5 font-semibold text-emerald-950 transition-colors hover:bg-emerald-400 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-300"
          >
            <UserPlus aria-hidden="true" className="h-4 w-4" /> Add member
          </button>
        </form>
      )}

      {loading ? (
        <p className="py-12 text-center text-sm text-[#a1a1aa]">
          Loading household…
        </p>
      ) : (
        <div className="space-y-4">
          {members.map((member) => (
            <article key={member.id} className={`rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6 ${member.disabledAt ? 'opacity-60' : ''}`}>
              <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-start">
                <div>
                  <div className="flex items-center gap-2">
                    <h2 className="text-lg font-semibold text-zinc-100">{member.name}</h2>
                    {member.role === 'OWNER' && (
                      <span className="inline-flex h-6 items-center gap-1 rounded-full border border-sky-400/30 bg-sky-400/10 px-2.5 text-xs font-semibold text-sky-300">
                        <ShieldCheck aria-hidden="true" className="h-3.5 w-3.5" /> Owner
                      </span>
                    )}
                  </div>
                  <p className="mt-1 text-sm text-[#a1a1aa]">{member.email}</p>
                </div>
                {isOwner && !member.disabledAt && (
                  <div className="flex flex-wrap gap-2">
                    <button
                      type="button"
                      onClick={() => newDeviceLink(member.id)}
                      className="inline-flex h-10 items-center gap-2 rounded-[10px] border border-[#2c2c31] bg-[#111113] px-4 text-[13px] font-semibold text-zinc-200 hover:border-zinc-500 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500"
                    >
                      <Link2 aria-hidden="true" className="h-4 w-4" /> New device link
                    </button>
                    {member.role !== 'OWNER' && (
                      <button
                        type="button"
                        onClick={() => disableMember(member)}
                        className="inline-flex h-10 items-center rounded-[10px] border border-rose-500/30 px-4 text-[13px] font-semibold text-rose-300 hover:bg-rose-500/10 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
                      >
                        Remove member
                      </button>
                    )}
                  </div>
                )}
              </div>

              {isOwner && (
                <div className="mt-5 space-y-2 border-t border-[#1f1f23] pt-4">
                  {member.devices.every((device) => device.revokedAt !== null) && <p className="text-sm text-[#a1a1aa]">No active devices.</p>}
                  {member.devices.filter((device) => !device.revokedAt).map((device) => (
                    <div key={device.id} className={`flex flex-col justify-between gap-3 rounded-2xl border p-4 sm:flex-row sm:items-center ${device.id === currentSession?.sessionId ? 'border-emerald-500/40 bg-emerald-500/[0.07]' : 'border-transparent bg-[#111113]'}`}>
                      {editingDeviceId === device.id ? (
                        <form onSubmit={(e) => handleRenameDevice(e, device.id)} className="flex w-full flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                          <div className="flex flex-1 items-center gap-3">
                            <Smartphone className="h-5 w-5 shrink-0 text-emerald-400" />
                            <input
                              type="text"
                              value={editingName}
                              onChange={(e) => setEditingName(e.target.value)}
                              onKeyDown={(e) => { if (e.key === 'Escape') cancelEditingDevice(); }}
                              placeholder="Device name"
                              maxLength={100}
                              autoFocus
                              required
                              className="h-10 w-full max-w-md rounded-[10px] border border-[#2c2c31] bg-[#0c0c0e] px-3.5 text-sm text-zinc-100 outline-none focus:border-emerald-500 focus-visible:ring-2 focus-visible:ring-emerald-500"
                            />
                          </div>
                          <div className="flex items-center gap-2 self-end sm:self-auto">
                            <button
                              type="submit"
                              disabled={savingDeviceId === device.id || !editingName.trim()}
                              className="inline-flex h-10 items-center gap-1.5 rounded-[10px] bg-emerald-500 px-3.5 text-[13px] font-semibold text-emerald-950 hover:bg-emerald-400 disabled:opacity-60 focus-visible:ring-2 focus-visible:ring-emerald-500 focus-visible:outline-none"
                            >
                              <Check className="h-3.5 w-3.5" />
                              {savingDeviceId === device.id ? 'Saving…' : 'Save'}
                            </button>
                            <button
                              type="button"
                              disabled={savingDeviceId === device.id}
                              onClick={cancelEditingDevice}
                              className="inline-flex h-10 items-center gap-1.5 rounded-[10px] border border-[#2c2c31] bg-[#111113] px-3.5 text-[13px] font-semibold text-zinc-300 hover:bg-[#1b1b1f] focus-visible:ring-2 focus-visible:ring-zinc-400 focus-visible:outline-none"
                            >
                              <X className="h-3.5 w-3.5" /> Cancel
                            </button>
                          </div>
                        </form>
                      ) : (
                        <>
                          <div className="flex min-w-0 items-start gap-3">
                            <Smartphone aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0 text-zinc-400" />
                            <div className="min-w-0">
                              <p className="font-semibold text-zinc-200">
                                {device.name}
                                {device.id === currentSession?.sessionId && (
                                  <span className="ml-2 inline-flex items-center gap-1 rounded-full bg-emerald-500/15 px-2 py-0.5 text-xs font-semibold text-emerald-300">
                                    <Check className="h-3 w-3" /> This device
                                  </span>
                                )}
                              </p>
                              <p className="mt-1 truncate text-[13px] text-[#8b8b94]">Last used {formatDateTime(device.lastSeenAt)}</p>
                            </div>
                          </div>
                          <div className="flex items-center gap-2 self-start sm:self-auto">
                              <button
                                type="button"
                                onClick={() => startEditingDevice(device)}
                                className="inline-flex h-10 items-center gap-1.5 rounded-[10px] border border-[#2c2c31] bg-[#111113] px-3 text-[13px] font-semibold text-zinc-200 transition-colors hover:border-zinc-500 hover:text-white focus-visible:ring-2 focus-visible:ring-emerald-500 focus-visible:outline-none"
                              >
                                <Pencil className="h-3.5 w-3.5 text-zinc-400" /> Rename
                              </button>
                              <button
                                type="button"
                                onClick={() => revokeDevice(device.id)}
                                className="inline-flex h-10 items-center rounded-[10px] border border-rose-500/30 px-3 text-[13px] font-semibold text-rose-300 transition-colors hover:bg-rose-500/10 focus-visible:ring-2 focus-visible:ring-rose-500 focus-visible:outline-none"
                              >
                                Revoke
                              </button>
                          </div>
                        </>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </article>
          ))}
        </div>
      )}

      {isOwner && invitation && (
        <div className="fixed inset-0 z-50 grid place-items-center bg-black/70 px-5 backdrop-blur-sm animate-fade-in">
          <section role="dialog" aria-modal="true" aria-labelledby="invite-title" className="w-full max-w-lg rounded-3xl border border-[#2c2c31] bg-[#111113] p-7 shadow-2xl animate-modal-enter">
            <div className="flex items-start justify-between">
              <div>
                <p className="text-[13px] font-semibold text-emerald-300">Single-Use Enrollment Link</p>
                <h2 id="invite-title" className="mt-1.5 text-xl font-bold">Send This to {invitation.name}</h2>
              </div>
              <button type="button" onClick={() => setInvitation(null)} aria-label="Close dialog" className="-mr-2 -mt-2 grid h-11 w-11 place-items-center rounded-lg text-zinc-400 hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-zinc-400">
                <X aria-hidden="true" />
              </button>
            </div>
            <p className="mt-3 text-sm leading-6 text-[#a1a1aa]">They must open it on the phone and browser they want to authorize. The link expires {formatDateTime(invitation.expiresAt)}.</p>
            <div className="mt-5 break-all rounded-xl border border-[#2c2c31] bg-[#0c0c0e] p-4 font-mono text-[13px] text-zinc-300">{invitation.enrollmentUrl}</div>
            <button
              type="button"
              onClick={copyInvitation}
              className="mt-4 inline-flex h-12 w-full items-center justify-center gap-2 rounded-xl bg-emerald-500 px-5 font-semibold text-emerald-950 transition-colors hover:bg-emerald-400 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-300"
            >
              {copied ? <Check className="h-4 w-4" /> : <Copy className="h-4 w-4" />}
              {copied ? 'Copied' : 'Copy enrollment link'}
            </button>
          </section>
        </div>
      )}
    </div>
  );
}
