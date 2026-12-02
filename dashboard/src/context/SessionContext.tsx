'use client';

import React, { createContext, useContext, useEffect, useMemo, useRef, useState, useCallback } from 'react';
import { usePathname, useRouter } from 'next/navigation';
import {
  VisitorSession,
  upsertSession,
  reconcileSnapshot,
} from '../lib/visitorSessions';
import type { SystemHealthData } from '../lib/systemHealth';

export type StreamConnectionStatus = 'connecting' | 'connected' | 'disconnected';

export interface NewVisitorNotice {
  sessionId: string;
  startedAt: string;
  pressCount: number;
}

interface SessionContextType {
  sessions: VisitorSession[];
  activeSessionId: string | null;
  setActiveSessionId: (id: string | null) => void;
  connectionStatus: StreamConnectionStatus;
  /** Latest /api/system/health payload, polled every 30 s; null until the first response. */
  systemHealth: SystemHealthData | null;
  systemHealthError: boolean;
  isLoadingSessions: boolean;
  sessionError: string | null;
  refreshSessions: () => Promise<void>;
  /** False once the gateway returned fewer visits than asked for (every saved visit is loaded) or the 1000 cap is reached. */
  hasOlderSessions: boolean;
  isLoadingOlderSessions: boolean;
  /** Ask the gateway for 100 more visits than are loaded now. */
  loadOlderSessions: () => Promise<void>;
  newVisitorNotice: NewVisitorNotice | null;
  clearNewVisitorNotice: () => void;
  dismissNoticeAndSelect: (sessionId: string) => void;
  // Preserved filter state for Event Log
  eventLogSearch: string;
  setEventLogSearch: (search: string) => void;
  eventLogDate: string;
  setEventLogDate: (date: string) => void;
  // Sign-out cleanup
  clearPrivateData: () => void;
}

const SessionContext = createContext<SessionContextType | null>(null);

const API_BASE_URL = '/api/events';
const SESSIONS_INITIAL_LIMIT = 100;
const SESSIONS_PAGE = 100;
// The gateway clamps `size` to 1000.
const SESSIONS_MAX_LIMIT = 1000;
const HISTORY_RETRY_DELAY_MS = 5000;
const STREAM_RETRY_DELAY_MS = 3000;
const STREAM_STALL_TIMEOUT_MS = 25000;
const PRESENTATION_STORAGE_KEY = 'doorlink.presentationSince';

// Presentation mode (`?present`) hides every session that started before the
// mode was enabled, so a screen recording only shows new visitors. The cutoff
// is kept for the tab's lifetime; `?present=0` turns it off.
function readPresentationSince(): number | null {
  if (typeof window === 'undefined') return null;
  try {
    const param = new URLSearchParams(window.location.search).get('present');
    if (param === '0' || param === 'off') {
      window.sessionStorage.removeItem(PRESENTATION_STORAGE_KEY);
      return null;
    }
    const stored = Number(window.sessionStorage.getItem(PRESENTATION_STORAGE_KEY));
    if (param === null) return stored > 0 ? stored : null;
    if (stored > 0) return stored;
    const since = Date.now();
    window.sessionStorage.setItem(PRESENTATION_STORAGE_KEY, String(since));
    return since;
  } catch {
    return null;
  }
}

export function SessionProvider({ children }: { children: React.ReactNode }) {
  const [sessions, setSessions] = useState<VisitorSession[]>([]);
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null);
  const [connectionStatus, setConnectionStatus] = useState<StreamConnectionStatus>('connecting');
  const [systemHealth, setSystemHealth] = useState<SystemHealthData | null>(null);
  const [systemHealthError, setSystemHealthError] = useState(false);
  const [isLoadingSessions, setIsLoadingSessions] = useState(true);
  const [sessionError, setSessionError] = useState<string | null>(null);
  const [newVisitorNotice, setNewVisitorNotice] = useState<NewVisitorNotice | null>(null);
  const [hasOlderSessions, setHasOlderSessions] = useState(true);
  const [isLoadingOlderSessions, setIsLoadingOlderSessions] = useState(false);
  const sessionLimitRef = useRef(SESSIONS_INITIAL_LIMIT);
  const reloadAfterInFlightRef = useRef<Array<() => void>>([]);
  const [presentationSince] = useState(readPresentationSince);

  // Preserved filters for Event Log across navigation
  const [eventLogSearch, setEventLogSearch] = useState('');
  const [eventLogDate, setEventLogDate] = useState('');

  const pathname = usePathname();
  const router = useRouter();

  const pathnameRef = useRef(pathname);
  pathnameRef.current = pathname;

  const activeSessionIdRef = useRef(activeSessionId);
  activeSessionIdRef.current = activeSessionId;

  const historyLoadInFlightRef = useRef(false);
  const inFlightBufferRef = useRef<VisitorSession[]>([]);
  const eventSourceRef = useRef<EventSource | null>(null);
  const retryTimerRef = useRef<number | undefined>();
  const unmountedRef = useRef(false);

  // Clear all in-memory private session data on sign-out
  const clearPrivateData = useCallback(() => {
    if (eventSourceRef.current) {
      eventSourceRef.current.close();
      eventSourceRef.current = null;
    }
    if (retryTimerRef.current !== undefined) {
      window.clearTimeout(retryTimerRef.current);
    }
    setSessions([]);
    setActiveSessionId(null);
    setConnectionStatus('disconnected');
    setSystemHealth(null);
    setNewVisitorNotice(null);
    sessionLimitRef.current = SESSIONS_INITIAL_LIMIT;
    setHasOlderSessions(true);
    setEventLogSearch('');
    setEventLogDate('');
  }, []);

  const loadSessionHistory = useCallback(async (): Promise<void> => {
    if (historyLoadInFlightRef.current) {
      // A load is running, possibly with a smaller limit. Run again after it.
      return new Promise((resolve) => { reloadAfterInFlightRef.current.push(resolve); });
    }
    historyLoadInFlightRef.current = true;
    inFlightBufferRef.current = [];
    const limit = sessionLimitRef.current;

    try {
      const response = await fetch(`${API_BASE_URL}/sessions?size=${limit}`, {
        cache: 'no-store',
      });
      if (!response.ok) throw new Error(`Session history returned ${response.status}`);
      const data: VisitorSession[] = await response.json();
      if (unmountedRef.current) return;

      setSessions((current) => {
        const buffered = inFlightBufferRef.current;
        const reconciled = reconcileSnapshot(current, data, buffered);
        inFlightBufferRef.current = [];
        return reconciled;
      });

      setHasOlderSessions(data.length >= limit && limit < SESSIONS_MAX_LIMIT);
      // Default activeSessionId to the latest session if not already selected
      setActiveSessionId((current) => current ?? data[0]?.sessionId ?? null);
      setSessionError(null);
      setIsLoadingSessions(false);
    } catch (err) {
      if (unmountedRef.current) return;
      console.error('Failed to fetch visitor sessions; retrying', err);
      setSessionError(err instanceof Error ? err.message : 'Session history unavailable');
      setIsLoadingSessions(false);
      if (retryTimerRef.current !== undefined) window.clearTimeout(retryTimerRef.current);
      retryTimerRef.current = window.setTimeout(loadSessionHistory, HISTORY_RETRY_DELAY_MS);
    } finally {
      historyLoadInFlightRef.current = false;
      const waiting = reloadAfterInFlightRef.current;
      reloadAfterInFlightRef.current = [];
      if (waiting.length > 0 && !unmountedRef.current) {
        void loadSessionHistory().finally(() => waiting.forEach((resolve) => resolve()));
      }
    }
  }, []);

  const loadOlderSessions = useCallback(async () => {
    sessionLimitRef.current = Math.min(SESSIONS_MAX_LIMIT, sessionLimitRef.current + SESSIONS_PAGE);
    setIsLoadingOlderSessions(true);
    try {
      await loadSessionHistory();
    } finally {
      setIsLoadingOlderSessions(false);
    }
  }, [loadSessionHistory]);

  // Poll gateway and device health for the header readout and the Health page
  useEffect(() => {
    let cancelled = false;
    const loadHealth = async () => {
      try {
        const response = await fetch('/api/system/health', { cache: 'no-store' });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const data = await response.json() as SystemHealthData;
        if (!cancelled) {
          setSystemHealth(data);
          setSystemHealthError(false);
        }
      } catch (err) {
        console.error('Failed to fetch health data', err);
        if (!cancelled) setSystemHealthError(true);
      }
    };

    void loadHealth();
    const healthTimer = window.setInterval(loadHealth, 30000);
    return () => {
      cancelled = true;
      window.clearInterval(healthTimer);
    };
  }, []);

  // Main EventSource connection and lifecycle management
  useEffect(() => {
    unmountedRef.current = false;
    void loadSessionHistory();

    let source: EventSource | null = null;
    let stallTimer: number | undefined;
    let reconnectTimer: number | undefined;

    // A stream closed by sign-out or unmount must not be reopened.
    const streamStopped = () => unmountedRef.current || eventSourceRef.current === null;

    const reconnect = (delayMs: number) => {
      window.clearTimeout(stallTimer);
      window.clearTimeout(reconnectTimer);
      source?.close();
      setConnectionStatus('connecting');
      reconnectTimer = window.setTimeout(() => {
        if (!streamStopped()) connect();
      }, delayMs);
    };

    // The gateway sends a heartbeat every 10 seconds. Silence means the
    // connection died without an error (sleep, network change, proxy drop).
    const markAlive = () => {
      window.clearTimeout(stallTimer);
      stallTimer = window.setTimeout(() => {
        if (!streamStopped()) reconnect(0);
      }, STREAM_STALL_TIMEOUT_MS);
    };

    const connect = () => {
      const eventSource = new EventSource('/stream');
      source = eventSource;
      eventSourceRef.current = eventSource;
      markAlive();

      // Notice: HTTP open does not mark "connected" yet.
      // The brief requires: "Model stream state as connecting, connected, or disconnected.
      // Mark Updates Live only after the application-level init event."
      eventSource.onopen = () => {
        // Stay in 'connecting' until the application-level 'init' event confirms backend readiness
      };

      eventSource.onerror = () => {
        setConnectionStatus('connecting');
        void loadSessionHistory();
        // The browser retries transient drops itself, but gives up for good
        // after a non-stream response such as a proxy 502.
        if (eventSource.readyState === EventSource.CLOSED && !streamStopped()) {
          reconnect(STREAM_RETRY_DELAY_MS);
        }
      };

      eventSource.addEventListener('init', () => {
        markAlive();
        setConnectionStatus('connected');
        // Reconcile immediately after initial connect or reconnect
        void loadSessionHistory();
      });

      eventSource.addEventListener('heartbeat', markAlive);

      eventSource.addEventListener('session-update', (event) => {
        markAlive();
        setConnectionStatus('connected');
        try {
          const incoming: VisitorSession = JSON.parse(event.data);

          // If history request is in flight, buffer this update so it gets replayed after the snapshot
          if (historyLoadInFlightRef.current) {
            inFlightBufferRef.current.push(incoming);
          }

          setSessions((current) => {
            const wasEmpty = current.length === 0;
            const previousLatest = current[0]?.sessionId ?? null;
            const isNewSession = !current.some((s) => s.sessionId === incoming.sessionId);
            const nextSessions = upsertSession(current, incoming);

            // Handle auto-selection & new visitor notice
            const currentActive = activeSessionIdRef.current;
            const isViewingLatest = wasEmpty || currentActive === null || currentActive === previousLatest;
            const isDashboard = pathnameRef.current === '/';

            if (isNewSession) {
              if (isDashboard && isViewingLatest) {
                setActiveSessionId(incoming.sessionId);
                setNewVisitorNotice(null);
              } else {
                // User was viewing older history on Dashboard, or is on another route
                setNewVisitorNotice({
                  sessionId: incoming.sessionId,
                  startedAt: incoming.startedAt,
                  pressCount: incoming.pressCount,
                });
              }
            }

            return nextSessions;
          });
        } catch (err) {
          console.error('Failed to parse session-update', err);
        }
      });
    };

    connect();

    const reconcileWhenVisible = () => {
      if (document.visibilityState !== 'visible') return;
      void loadSessionHistory();
      if (source?.readyState === EventSource.CLOSED && !streamStopped()) reconnect(0);
    };
    const reconnectWhenOnline = () => {
      if (!streamStopped()) reconnect(0);
    };
    window.addEventListener('focus', reconcileWhenVisible);
    window.addEventListener('online', reconnectWhenOnline);
    document.addEventListener('visibilitychange', reconcileWhenVisible);

    return () => {
      unmountedRef.current = true;
      if (retryTimerRef.current !== undefined) window.clearTimeout(retryTimerRef.current);
      window.clearTimeout(stallTimer);
      window.clearTimeout(reconnectTimer);
      source?.close();
      eventSourceRef.current = null;
      window.removeEventListener('focus', reconcileWhenVisible);
      window.removeEventListener('online', reconnectWhenOnline);
      document.removeEventListener('visibilitychange', reconcileWhenVisible);
    };
  }, [loadSessionHistory]);

  const clearNewVisitorNotice = useCallback(() => {
    setNewVisitorNotice(null);
  }, []);

  const dismissNoticeAndSelect = useCallback((sessionId: string) => {
    setActiveSessionId(sessionId);
    setNewVisitorNotice(null);
    if (pathnameRef.current !== '/') {
      router.push('/');
    }
  }, [router]);

  const visibleSessions = useMemo(
    () => presentationSince === null
      ? sessions
      : sessions.filter((session) => new Date(session.startedAt).getTime() >= presentationSince),
    [sessions, presentationSince],
  );

  return (
    <SessionContext.Provider
      value={{
        sessions: visibleSessions,
        activeSessionId,
        setActiveSessionId,
        connectionStatus,
        systemHealth,
        systemHealthError,
        isLoadingSessions,
        sessionError,
        refreshSessions: loadSessionHistory,
        hasOlderSessions,
        isLoadingOlderSessions,
        loadOlderSessions,
        newVisitorNotice,
        clearNewVisitorNotice,
        dismissNoticeAndSelect,
        eventLogSearch,
        setEventLogSearch,
        eventLogDate,
        setEventLogDate,
        clearPrivateData,
      }}
    >
      {children}
    </SessionContext.Provider>
  );
}

export function useSessionContext() {
  const context = useContext(SessionContext);
  if (!context) {
    throw new Error('useSessionContext must be used within a SessionProvider');
  }
  return context;
}
