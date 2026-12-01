'use client';

import { useEffect, useState } from 'react';
import { Activity, BatteryMedium, Camera, Cpu, Database, Download, HardDrive, Radio, Server } from 'lucide-react';
import BatteryHistoryChart, { type BatteryReadingPoint } from '../../../components/BatteryHistoryChart';
import { formatDate, formatDateTime, formatTime } from '../../../lib/dateFormat';

type ComponentStatus = 'UP' | 'DOWN' | 'UNKNOWN';

interface SystemHealthData {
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

interface FirmwareHealth {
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

interface ChargeCycle {
  index: number;
  startedAt: string;
  lastReadingAt: string;
  startMillivolts: number;
  latestMillivolts: number;
  latestPercentEstimate: number | null;
  readings: number;
  presses: number;
  daysElapsed: number;
  percentPerWeekEstimate: number | null;
  projectedDaysRemainingEstimate: number | null;
  chargeDetected: boolean;
  current: boolean;
}

interface PhotoDelivery {
  windowDays: number;
  presses: number;
  photosUploaded: number;
  medianSeconds: number | null;
  p90Seconds: number | null;
}

interface DeviceMetricsData {
  generatedAt: string;
  battery: {
    deviceId: string | null;
    lowAlertMillivolts: number;
    chargeJumpMillivolts: number;
    readings: BatteryReadingPoint[];
    cycles: ChargeCycle[];
    currentCycle: ChargeCycle | null;
  };
  photoDelivery: PhotoDelivery[];
}

const volts = (millivolts: number) => `${(millivolts / 1000).toFixed(3)} V`;

function statusClasses(status?: string) {
  if (status === 'UP' || status === 'KNOWN') {
    return 'bg-emerald-500/10 border-emerald-500/20 text-emerald-400';
  }
  if (status === 'DOWN') {
    return 'bg-rose-500/10 border-rose-500/20 text-rose-400';
  }
  return 'bg-zinc-500/10 border-zinc-500/20 text-zinc-400';
}

function formatDuration(seconds?: number) {
  if (seconds === undefined) return 'Unknown';
  const days = Math.floor(seconds / 86400);
  const hours = Math.floor((seconds % 86400) / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  return days > 0 ? `${days}d ${hours}h` : `${hours}h ${minutes}m`;
}

function StatusBadge({ status }: { status?: string }) {
  return (
    <span className={`px-3 py-1 rounded-full text-xs font-bold border ${statusClasses(status)}`}>
      {status ?? 'UNKNOWN'}
    </span>
  );
}

export default function SystemHealth() {
  const [health, setHealth] = useState<SystemHealthData | null>(null);
  const [error, setError] = useState(false);
  const [metrics, setMetrics] = useState<DeviceMetricsData | null>(null);
  const [metricsError, setMetricsError] = useState(false);

  useEffect(() => {
    const fetchHealth = async () => {
      try {
        const response = await fetch('/api/system/health', { cache: 'no-store' });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        setHealth(await response.json() as SystemHealthData);
        setError(false);
      } catch (fetchError) {
        console.error('Failed to fetch health data', fetchError);
        setError(true);
      }
    };

    const fetchMetrics = async () => {
      try {
        const response = await fetch('/api/system/device-metrics', { cache: 'no-store' });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        setMetrics(await response.json() as DeviceMetricsData);
        setMetricsError(false);
      } catch (fetchError) {
        console.error('Failed to fetch device metrics', fetchError);
        setMetricsError(true);
      }
    };

    void fetchHealth();
    void fetchMetrics();
    const interval = setInterval(fetchHealth, 30000);
    const metricsInterval = setInterval(fetchMetrics, 60000);
    return () => {
      clearInterval(interval);
      clearInterval(metricsInterval);
    };
  }, []);

  const gatewayStatus = error ? 'DOWN' : health?.gateway.status;

  return (
    <div className="w-full max-w-[1200px] mx-auto flex flex-col h-full flex-1">
      <div className="mb-8 flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="flex items-center gap-3">
          <div className="p-3 bg-emerald-500/10 rounded-xl border border-emerald-500/20">
            <Activity className="w-6 h-6 text-emerald-400" />
          </div>
          <div>
            <h2 className="text-2xl font-black tracking-tight text-white">Infrastructure & Device Health</h2>
            <p className="text-sm text-zinc-400 font-medium">Measured gateway components and last reported physical doorbell telemetry</p>
          </div>
        </div>
        <p className="shrink-0 text-xs text-zinc-500 font-mono">
          {health?.checkedAt ? `Checked ${formatTime(health.checkedAt)}` : 'Awaiting probe'}
        </p>
      </div>

      <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-6">
        <HealthCard icon={<Server className="w-5 h-5 text-blue-400" />} title="Gateway" status={gatewayStatus} value={gatewayStatus === 'UP' ? 'Online' : error ? 'Unreachable' : 'Checking'} detail={`Process uptime: ${formatDuration(health?.gateway.uptimeSeconds)}`} />
        <HealthCard icon={<Database className="w-5 h-5 text-indigo-400" />} title="PostgreSQL" status={health?.database.status} value={health?.database.status === 'UP' ? 'Connected' : 'Unavailable'} detail={health?.database.detail ?? 'Probe pending'} />
        <HealthCard icon={<HardDrive className="w-5 h-5 text-purple-400" />} title="MinIO" status={health?.storage.status} value={health?.storage.status === 'UP' ? 'Available' : 'Unavailable'} detail={health?.storage.detail ?? 'Probe pending'} />
        <HealthCard icon={<Radio className="w-5 h-5 text-rose-400" />} title="MQTT" status={health?.mqtt.status} value={health?.mqtt.status === 'UP' ? 'Subscribed' : health?.mqtt.status === 'DOWN' ? 'Disconnected' : 'Unknown'} detail={health?.mqtt.lastChangedAt ? `Last state change: ${formatDateTime(health.mqtt.lastChangedAt)}` : 'No connection event observed yet'} />

        <div className="md:col-span-2 lg:col-span-4 bg-zinc-950 border border-zinc-800 p-6 rounded-3xl shadow-lg">
          <div className="flex justify-between items-start mb-5">
            <Cpu className="w-5 h-5 text-emerald-400" />
            <StatusBadge status={health?.device.status} />
          </div>
          <h3 className="text-zinc-500 text-sm font-bold uppercase tracking-widest mb-3">Doorbell Device</h3>
          {health?.device.status === 'KNOWN' ? (
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4 text-sm">
              <Metric label="Device" value={health.device.deviceId ?? 'Not reported'} />
              <Metric label="Last contact" value={health.device.lastSeen ? formatDateTime(health.device.lastSeen) : 'Not reported'} />
              <Metric label="Firmware" value={health.device.firmwareVersion ?? 'Not reported'} />
              <Metric label="Last event" value={health.device.lastEventType?.replaceAll('_', ' ') ?? 'Not reported'} />
              <Metric label="Wi-Fi RSSI at contact" value={health.device.wifiRssiDbm !== null && health.device.wifiRssiDbm !== undefined ? `${health.device.wifiRssiDbm} dBm` : 'Not reported'} />
              <Metric label="Battery voltage" value={health.device.batteryMillivolts !== null && health.device.batteryMillivolts !== undefined ? `${(health.device.batteryMillivolts / 1000).toFixed(3)} V` : 'Not reported'} />
              <Metric label="Estimated charge" value={health.device.batteryPercentageEstimate !== null && health.device.batteryPercentageEstimate !== undefined ? `~${health.device.batteryPercentageEstimate}%` : 'Not reported'} />
              <Metric label="Battery sampled" value={health.device.batteryReportedAt ? formatDateTime(health.device.batteryReportedAt) : 'Not reported'} />
            </div>
          ) : (
            <p className="text-zinc-400">No production firmware telemetry has reached this gateway yet.</p>
          )}
          <p className="text-xs text-zinc-500 mt-5 font-mono">
            Device contact and battery voltage are reported when an event wakes the doorbell. Charge percentage is an estimate from voltage, not a fuel-gauge measurement; charging state and battery temperature are not available.
          </p>
        </div>

        <FirmwareSection firmware={health?.firmware} />
        <BatterySection metrics={metrics} error={metricsError} />
        <PhotoDeliverySection metrics={metrics} error={metricsError} />
      </div>
    </div>
  );
}

function HealthCard({ icon, title, status, value, detail }: { icon: React.ReactNode; title: string; status?: string; value: string; detail: string }) {
  return (
    <div className="bg-zinc-950 border border-zinc-800 p-6 rounded-3xl shadow-lg">
      <div className="flex justify-between items-start mb-6">{icon}<StatusBadge status={status} /></div>
      <h3 className="text-zinc-500 text-sm font-bold uppercase tracking-widest mb-1">{title}</h3>
      <p className="text-2xl font-black text-white">{value}</p>
      <p className="text-xs text-zinc-500 mt-2 font-mono">{detail}</p>
    </div>
  );
}

function Metric({ label, value, detail }: { label: string; value: string; detail?: string }) {
  return (
    <div className="bg-zinc-900 border border-zinc-800 rounded-xl p-3">
      <span className="text-zinc-500 block text-xs uppercase tracking-wider mb-1">{label}</span>
      <span className="text-zinc-200 font-mono">{value}</span>
      {detail && <span className="text-zinc-500 block text-xs mt-1">{detail}</span>}
    </div>
  );
}

function SectionCard({ icon, title, children }: { icon: React.ReactNode; title: string; children: React.ReactNode }) {
  return (
    <div className="md:col-span-2 lg:col-span-4 bg-zinc-950 border border-zinc-800 p-6 rounded-3xl shadow-lg">
      <div className="flex items-center gap-2 mb-4">
        {icon}
        <h3 className="text-zinc-500 text-sm font-bold uppercase tracking-widest">{title}</h3>
      </div>
      {children}
    </div>
  );
}

function firmwareResultText(firmware: FirmwareHealth) {
  const version = firmware.lastResultVersion ? ` v${firmware.lastResultVersion}` : '';
  const detail = firmware.lastResultDetail ? ` (${firmware.lastResultDetail.replaceAll('_', ' ')})` : '';
  switch (firmware.lastResult) {
    case 'installed': return `Installed${version}`;
    case 'failed': return `Failed${version}${detail}`;
    case 'rolled_back': return `Rolled back${version}${detail}`;
    default: return 'None reported';
  }
}

function FirmwareSection({ firmware }: { firmware?: FirmwareHealth }) {
  const running = firmware?.runningVersion ?? null;
  const published = firmware?.publishedVersion ?? null;
  let state = 'No release published';
  if (published !== null && running === String(published)) state = 'Up to date';
  else if (published !== null && firmware?.rolledBackVersion === published) state = `v${published} rolled back; publish a new version to retry`;
  else if (published !== null) state = `v${published} waiting for the next press`;

  return (
    <SectionCard icon={<Download className="w-5 h-5 text-sky-400" />} title="Firmware Updates">
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4 text-sm">
        <Metric label="Running" value={running ?? 'Not reported'} />
        <Metric
          label="Published on gateway"
          value={published !== null ? `v${published}` : 'None'}
          detail={firmware?.publishedBuiltAt ? `Built ${formatDateTime(firmware.publishedBuiltAt)}${firmware.publishedCommit ? ` from ${firmware.publishedCommit.slice(0, 12)}` : ''}` : undefined}
        />
        <Metric label="Status" value={state} />
        <Metric
          label="Last update result"
          value={firmware ? firmwareResultText(firmware) : 'None reported'}
          detail={firmware?.lastResultAt ? formatDateTime(firmware.lastResultAt) : undefined}
        />
      </div>
      <p className="text-xs text-zinc-500 mt-5 font-mono">
        The doorbell checks for a newer signed image after each visitor session and installs it only when the battery reads at least 3.5 V. A new image must reach Wi-Fi and this gateway after restarting, or the doorbell returns to the previous one.
        {firmware?.lastCheckAt ? ` Last check: ${formatDateTime(firmware.lastCheckAt)}.` : ' No update check has reached this gateway yet.'}
      </p>
    </SectionCard>
  );
}

function BatterySection({ metrics, error }: { metrics: DeviceMetricsData | null; error: boolean }) {
  const icon = <BatteryMedium className="w-5 h-5 text-sky-400" />;
  if (!metrics) {
    return (
      <SectionCard icon={icon} title="Battery">
        <p className="text-zinc-400 text-sm">{error ? 'Battery history is unavailable.' : 'Loading battery history...'}</p>
      </SectionCard>
    );
  }

  const { battery } = metrics;
  const current = battery.currentCycle;
  const completed = battery.cycles.filter((cycle) => !cycle.current);
  const chargeObserved = current?.chargeDetected ?? false;

  return (
    <SectionCard icon={icon} title="Battery">
      {current && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4 text-sm mb-6">
          <Metric
            label={chargeObserved ? 'Charged' : 'Last charge'}
            value={chargeObserved ? formatDate(current.startedAt) : 'Not observed yet'}
            detail={chargeObserved
              ? `${current.daysElapsed.toFixed(1)} days ago at ${volts(current.startMillivolts)}`
              : `History starts ${formatDate(current.startedAt)}; the next charge is detected automatically`}
          />
          <Metric
            label={chargeObserved ? 'Presses on this charge' : 'Presses since history start'}
            value={`${current.presses}`}
            detail={`${current.readings} battery ${current.readings === 1 ? 'reading' : 'readings'}`}
          />
          <Metric
            label="Estimated drain"
            value={current.percentPerWeekEstimate !== null ? `~${current.percentPerWeekEstimate}% / week` : 'Not enough data'}
            detail={current.percentPerWeekEstimate !== null ? 'Fit to voltage-based percentages' : 'Needs 3 readings over 3+ days'}
          />
          <Metric
            label="Projected time left"
            value={current.projectedDaysRemainingEstimate !== null ? `~${Math.round(current.projectedDaysRemainingEstimate)} days` : 'Not enough data'}
            detail={`Latest ${volts(current.latestMillivolts)}${current.latestPercentEstimate !== null ? `, ~${current.latestPercentEstimate}%` : ''}`}
          />
        </div>
      )}

      <h4 className="text-zinc-300 text-sm font-semibold mb-1">Battery voltage at each wake</h4>
      <p className="text-xs text-zinc-500 mb-3">Sampled before Wi-Fi, camera, or speaker load. Gaps between lines are detected charges.</p>
      <BatteryHistoryChart
        readings={battery.readings}
        cycles={battery.cycles}
        lowAlertMillivolts={battery.lowAlertMillivolts}
        now={metrics.generatedAt}
      />

      {completed.length > 0 && (
        <div className="mt-6 overflow-x-auto">
          <h4 className="text-zinc-300 text-sm font-semibold mb-2">Previous charges</h4>
          <table className="w-full text-sm text-left whitespace-nowrap">
            <thead className="text-xs uppercase tracking-wider text-zinc-500">
              <tr>
                <th className="py-2 pr-4 font-medium">Started</th>
                <th className="py-2 pr-4 font-medium">Last reading</th>
                <th className="py-2 pr-4 font-medium text-right">Days</th>
                <th className="py-2 pr-4 font-medium text-right">Voltage</th>
                <th className="py-2 font-medium text-right">Presses</th>
              </tr>
            </thead>
            <tbody className="text-zinc-300 font-mono" style={{ fontVariantNumeric: 'tabular-nums' }}>
              {completed.slice().reverse().map((cycle) => (
                <tr key={cycle.index} className="border-t border-zinc-800">
                  <td className="py-2 pr-4">
                    {formatDate(cycle.startedAt)}
                    {!cycle.chargeDetected && <span className="ml-2 text-xs text-zinc-500 font-sans">history start, not a charge</span>}
                  </td>
                  <td className="py-2 pr-4">{formatDate(cycle.lastReadingAt)}</td>
                  <td className="py-2 pr-4 text-right">{cycle.daysElapsed.toFixed(1)}</td>
                  <td className="py-2 pr-4 text-right">{volts(cycle.startMillivolts)} → {volts(cycle.latestMillivolts)}</td>
                  <td className="py-2 text-right">{cycle.presses}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <details className="mt-6 text-sm">
        <summary className="cursor-pointer text-zinc-400 hover:text-zinc-200">Show all readings</summary>
        <div className="mt-3 max-h-72 overflow-y-auto">
          <table className="w-full text-left">
            <thead className="text-xs uppercase tracking-wider text-zinc-500 sticky top-0 bg-zinc-950">
              <tr>
                <th className="py-2 pr-4 font-medium">Sampled</th>
                <th className="py-2 pr-4 font-medium text-right">Voltage</th>
                <th className="py-2 font-medium text-right">Estimate</th>
              </tr>
            </thead>
            <tbody className="text-zinc-300 font-mono" style={{ fontVariantNumeric: 'tabular-nums' }}>
              {battery.readings.slice().reverse().map((reading, index) => (
                <tr key={`${reading.sampledAt}-${index}`} className="border-t border-zinc-800">
                  <td className="py-1.5 pr-4">{formatDateTime(reading.sampledAt)}</td>
                  <td className="py-1.5 pr-4 text-right">{volts(reading.millivolts)}</td>
                  <td className="py-1.5 text-right">{reading.percentEstimate !== null ? `~${reading.percentEstimate}%` : '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>

      <p className="text-xs text-zinc-500 mt-5 font-mono">
        Voltages are measured. A charge is inferred when a reading rises at least {battery.chargeJumpMillivolts} mV above the previous one, and starts at the first reading after it. Percentages, drain, and time left are estimates from a coarse voltage curve, not a fuel gauge. One alert is sent per charge when a reading falls below {(battery.lowAlertMillivolts / 1000).toFixed(2)} V.
      </p>
    </SectionCard>
  );
}

function PhotoDeliverySection({ metrics, error }: { metrics: DeviceMetricsData | null; error: boolean }) {
  const icon = <Camera className="w-5 h-5 text-sky-400" />;
  return (
    <SectionCard icon={icon} title="Photo delivery">
      {!metrics ? (
        <p className="text-zinc-400 text-sm">{error ? 'Photo delivery metrics are unavailable.' : 'Loading photo delivery...'}</p>
      ) : (
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 text-sm">
          {metrics.photoDelivery.map((window) => {
            const rate = window.presses > 0
              ? `${((window.photosUploaded / window.presses) * 100).toFixed(window.photosUploaded === window.presses ? 0 : 1)}%`
              : null;
            return (
              <div key={window.windowDays} className="bg-zinc-900 border border-zinc-800 rounded-xl p-4">
                <span className="text-zinc-500 block text-xs uppercase tracking-wider mb-2">Last {window.windowDays} days</span>
                <p className="text-2xl font-black text-white">
                  {window.photosUploaded} of {window.presses}
                  <span className="text-sm font-medium text-zinc-400 ml-2">{window.presses === 1 ? 'press' : 'presses'} delivered a photo{rate ? ` (${rate})` : ''}</span>
                </p>
                <p className="text-xs text-zinc-400 mt-2 font-mono">
                  {window.medianSeconds !== null
                    ? `Median ${window.medianSeconds.toFixed(1)} s, 90th percentile ${window.p90Seconds?.toFixed(1)} s from press alert to photo stored`
                    : 'No timed uploads in this window'}
                </p>
              </div>
            );
          })}
        </div>
      )}
      <p className="text-xs text-zinc-500 mt-5 font-mono">
        Counts initial presses whose alert reached the gateway; a wake that never connected to Wi-Fi is not visible here. Presses still uploading are excluded for two minutes.
      </p>
    </SectionCard>
  );
}
