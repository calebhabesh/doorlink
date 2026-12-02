'use client';

/**
 * VisitActionsMenu: the visit page's "More actions" (⋯) menu.
 *
 * Actions: copy the session ID, and open the photo on screen full size in a
 * new tab (the cleaned copy when the gateway has one, as VisitorPhoto shows).
 *
 * Keyboard: the button opens the menu and focuses the first item; arrow keys,
 * Home and End move between items; Escape closes it and returns focus to the
 * button; Tab or a click outside closes it.
 */

import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { Check, Copy, ExternalLink, MoreHorizontal } from 'lucide-react';
import { copyText } from '../lib/copyText';

const MEDIA_BASE_URL = '/api/events/media';

interface VisitActionsMenuProps {
  sessionId: string;
  /** Media key of the photo on screen, cleaned copy preferred; null when the visit has none. */
  photoKey: string | null;
  /** Classes for the ⋯ button, so each header can size and frame it. */
  buttonClassName: string;
}

type CopyState = 'idle' | 'copied' | 'failed';

export default function VisitActionsMenu({ sessionId, photoKey, buttonClassName }: VisitActionsMenuProps) {
  const [open, setOpen] = useState(false);
  const [copyState, setCopyState] = useState<CopyState>('idle');
  const rootRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const closeTimer = useRef<number | null>(null);
  const menuId = useId();

  const items = () => Array.from(menuRef.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? []);

  const close = (returnFocus: boolean) => {
    if (closeTimer.current !== null) window.clearTimeout(closeTimer.current);
    closeTimer.current = null;
    setOpen(false);
    setCopyState('idle');
    if (returnFocus) buttonRef.current?.focus();
  };

  // Focus the first item when the menu opens.
  useEffect(() => {
    if (open) items()[0]?.focus();
  }, [open]);

  // A press outside the menu closes it without stealing focus back.
  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) close(false);
    };
    document.addEventListener('pointerdown', onPointerDown);
    return () => document.removeEventListener('pointerdown', onPointerDown);
  }, [open]);

  useEffect(() => () => {
    if (closeTimer.current !== null) window.clearTimeout(closeTimer.current);
  }, []);

  const onMenuKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const list = items();
    const index = list.indexOf(document.activeElement as HTMLElement);
    const move = (next: number) => {
      event.preventDefault();
      list[(next + list.length) % list.length]?.focus();
    };
    switch (event.key) {
      case 'ArrowDown': move(index + 1); break;
      case 'ArrowUp': move(index - 1); break;
      case 'Home': move(0); break;
      case 'End': move(list.length - 1); break;
      case 'Escape': event.preventDefault(); close(true); break;
      case 'Tab': close(false); break;
    }
  };

  const copyId = async () => {
    const copied = await copyText(sessionId);
    setCopyState(copied ? 'copied' : 'failed');
    // Leave the result on screen briefly, then close.
    closeTimer.current = window.setTimeout(() => close(true), copied ? 900 : 1600);
  };

  const item = 'flex min-h-11 w-full items-center gap-3 rounded-xl px-3 text-left text-[15px] font-medium text-zinc-200 hover:bg-[#1c1c20] focus-visible:bg-[#1c1c20] focus-visible:outline-none';

  return (
    <div ref={rootRef} className="relative">
      <button
        ref={buttonRef}
        type="button"
        aria-label="More actions"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? menuId : undefined}
        onClick={() => (open ? close(false) : setOpen(true))}
        onKeyDown={(event) => {
          if (!open && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
            event.preventDefault();
            setOpen(true);
          }
        }}
        className={buttonClassName}
      >
        <MoreHorizontal aria-hidden="true" className="h-5 w-5" />
      </button>

      {open && (
        <div
          ref={menuRef}
          id={menuId}
          role="menu"
          aria-label="More actions"
          onKeyDown={onMenuKeyDown}
          className="absolute right-0 top-[calc(100%+6px)] z-50 flex w-[240px] flex-col gap-0.5 rounded-2xl border border-[#2c2c31] bg-[#111113] p-1.5 shadow-[0_12px_32px_rgba(0,0,0,0.5)]"
        >
          <button type="button" role="menuitem" tabIndex={-1} onClick={() => void copyId()} className={item}>
            {copyState === 'copied'
              ? <Check aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-emerald-400" />
              : <Copy aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-[#a1a1aa]" />}
            {copyState === 'copied' ? 'Session ID copied' : copyState === 'failed' ? 'Copy blocked by browser' : 'Copy session ID'}
          </button>
          {photoKey && (
            <a
              role="menuitem"
              tabIndex={-1}
              href={`${MEDIA_BASE_URL}/${photoKey}`}
              target="_blank"
              rel="noopener noreferrer"
              onClick={() => close(false)}
              className={item}
            >
              <ExternalLink aria-hidden="true" className="h-[18px] w-[18px] shrink-0 text-[#a1a1aa]" />
              Open photo full size
            </a>
          )}
          <span aria-live="polite" className="sr-only">
            {copyState === 'copied' ? 'Session ID copied' : copyState === 'failed' ? 'Copy blocked by browser' : ''}
          </span>
        </div>
      )}
    </div>
  );
}
