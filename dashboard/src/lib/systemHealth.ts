export type ComponentStatus = 'UP' | 'DOWN' | 'UNKNOWN';

export interface FirmwareHealth {
  runningVersion?: string | null;
  publishedVersion?: number | null;
  publishedBuiltAt?: string | null;
  publishedCommit?: string | null;
  lastCheckAt?: string | null;
  rolledBackVersion?: number | null;
  lastResult?: 'installed' | 'failed' | 'rolled_back' | null;
  lastResultDetail?: string | null;
  lastResultVersion?: number | null;
  lastResultAt?: string | null;
}

export interface SystemHealthData {
  checkedAt: string;
  gateway: { status: ComponentStatus; uptimeSeconds: number };
  database: { status: ComponentStatus; detail: string };
  storage: { status: ComponentStatus; detail: string };
  mqtt: { status: ComponentStatus; lastChangedAt?: string | null };
  device: {
    status: 'KNOWN' | 'UNKNOWN';
    deviceId?: string | null;
    lastSeen?: string | null;
    firmwareVersion?: string | null;
    lastEventType?: string | null;
    lastEventId?: string | null;
    wifiRssiDbm?: number | null;
    batteryMillivolts?: number | null;
    batteryPercentageEstimate?: number | null;
    batteryReportedAt?: string | null;
    batteryStatus: 'NOT_REPORTED' | 'REPORTED';
  };
  firmware?: FirmwareHealth;
}

export type FirmwareState = 'up-to-date' | 'rolled-back' | 'waiting' | 'none';

/** runningVersion is a string and publishedVersion a number, so compare as strings. */
export function firmwareState(firmware?: FirmwareHealth): FirmwareState {
  const published = firmware?.publishedVersion ?? null;
  if (published === null) return 'none';
  if (firmware?.runningVersion === String(published)) return 'up-to-date';
  if (firmware?.rolledBackVersion === published) return 'rolled-back';
  return 'waiting';
}

/** "6" -> "v6"; leaves an already-prefixed or non-numeric version alone. */
export function formatFirmwareVersion(version: string): string {
  return /^\d+$/.test(version) ? `v${version}` : version;
}

/** Number of lit bars (0-4) for a Wi-Fi RSSI reading. */
export function wifiBars(rssiDbm: number): number {
  if (rssiDbm >= -55) return 4;
  if (rssiDbm >= -67) return 3;
  if (rssiDbm >= -75) return 2;
  if (rssiDbm >= -85) return 1;
  return 0;
}

/** Uses a real minus sign: −61 dBm */
export function formatDbm(rssiDbm: number): string {
  return `${rssiDbm < 0 ? '−' : ''}${Math.abs(rssiDbm)} dBm`;
}
