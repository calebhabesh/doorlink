'use client';

import { useEffect, useState } from 'react';
import { BatteryMedium, Camera, Cpu, Database, Download, HardDrive, Radio, Server } from 'lucide-react';
import BatteryHistoryChart, { type BatteryReadingPoint } from '../../../components/BatteryHistoryChart';
import { formatDate, formatDateTime, formatTime } from '../../../lib/dateFormat';
import { firmwareState, type FirmwareHealth } from '../../../lib/systemHealth';
import { useSessionContext } from '../../../context/SessionContext';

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

/** DOORBELL_PRESS -> "Doorbell press" */
const sentenceCase = (value: string) => {
  const words = value.toLowerCase().replaceAll('_', ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
};

const volts = (millivolts: number) => `${(millivolts / 1000).toFixed(3)} V`;

function statusTone(status?: string) {
  if (status === 'UP' || status === 'KNOWN') return { pill: 'border-emerald-400/30 bg-emerald-400/10 text-emerald-300', dot: 'bg-emerald-400' };
  if (status === 'DOWN') return { pill: 'border-rose-400/30 bg-rose-400/10 text-rose-300', dot: 'bg-rose-400' };
  return { pill: 'border-[#2c2c31] bg-[#17171a] text-zinc-300', dot: 'bg-zinc-500' };
}

/** UP -> "Up"; a missing status reads "Unknown". */
const statusLabel = (status?: string) => (status ? status.charAt(0) + status.slice(1).toLowerCase() : 'Unknown');

function formatDuration(seconds?: number) {
  if (seconds === undefined) return 'Unknown';
  const days = Math.floor(seconds / 86400);
  const hours = Math.floor((seconds % 86400) / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  return days > 0 ? `${days}d ${hours}h` : `${hours}h ${minutes}m`;
}

function StatusBadge({ status }: { status?: string }) {
  return (
    <span className={`inline-flex h-7 items-center gap-1.5 rounded-full border px-2.5 text-[13px] font-semibold ${statusTone(status).pill}`}>
      <span aria-hidden="true" className={`h-1.5 w-1.5 rounded-full ${statusTone(status).dot}`} />
      {statusLabel(status)}
    </span>
  );
}

export default function SystemHealth() {
  const { systemHealth: health, systemHealthError: error } = useSessionContext();
  const [metrics, setMetrics] = useState<DeviceMetricsData | null>(null);
  const [metricsError, setMetricsError] = useState(false);

  useEffect(() => {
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

    void fetchMetrics();
    const metricsInterval = setInterval(fetchMetrics, 60000);
    return () => clearInterval(metricsInterval);
  }, []);

  const gatewayStatus = error ? 'DOWN' : health?.gateway.status;

  return (
    <div className="mx-auto flex w-full max-w-[1200px] flex-1 flex-col">
      {/* The shell header carries the page title. */}
      <p className="mb-4 text-right text-[13px] tabular-nums text-[#a1a1aa]">
        {health?.checkedAt ? `Checked ${formatTime(health.checkedAt)}` : 'Waiting for the first check'}
      </p>

      <div className="grid grid-cols-2 gap-3 md:gap-4 xl:grid-cols-4 xl:gap-6">
        <HealthCard icon={<Server className="w-5 h-5 text-blue-400" />} title="Gateway" status={gatewayStatus} value={gatewayStatus === 'UP' ? 'Online' : error ? 'Unreachable' : 'Checking'} detail={`Process uptime: ${formatDuration(health?.gateway.uptimeSeconds)}`} />
        <HealthCard icon={<Database className="w-5 h-5 text-indigo-400" />} title="PostgreSQL" status={health?.database.status} value={health?.database.status === 'UP' ? 'Connected' : 'Unavailable'} detail={health?.database.detail ?? 'Probe pending'} />
        <HealthCard icon={<HardDrive className="w-5 h-5 text-purple-400" />} title="MinIO" status={health?.storage.status} value={health?.storage.status === 'UP' ? 'Available' : 'Unavailable'} detail={health?.storage.detail ?? 'Probe pending'} />
        <HealthCard icon={<Radio className="w-5 h-5 text-rose-400" />} title="MQTT" status={health?.mqtt.status} value={health?.mqtt.status === 'UP' ? 'Subscribed' : health?.mqtt.status === 'DOWN' ? 'Disconnected' : 'Unknown'} detail={health?.mqtt.lastChangedAt ? `Last state change: ${formatDateTime(health.mqtt.lastChangedAt)}` : 'No connection event observed yet'} />

        <section className="rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6 col-span-2 xl:col-span-4">
          <div className="mb-4 flex items-center justify-between gap-3">
            <h2 className="flex items-center gap-2.5 text-lg font-semibold"><Cpu aria-hidden="true" className="h-5 w-5 text-emerald-400" />Doorbell</h2>
            <StatusBadge status={health?.device.status} />
          </div>
          {health?.device.status === 'KNOWN' ? (
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
              <Metric label="Device" value={health.device.deviceId ?? 'Not reported'} />
              <Metric label="Last contact" value={health.device.lastSeen ? formatDateTime(health.device.lastSeen) : 'Not reported'} />
              <Metric label="Firmware" value={health.device.firmwareVersion ?? 'Not reported'} />
              <Metric label="Last event" value={health.device.lastEventType ? sentenceCase(health.device.lastEventType) : 'Not reported'} />
              <Metric label="Wi-Fi RSSI at contact" value={health.device.wifiRssiDbm !== null && health.device.wifiRssiDbm !== undefined ? `${health.device.wifiRssiDbm} dBm` : 'Not reported'} />
              <Metric label="Battery voltage" value={health.device.batteryMillivolts !== null && health.device.batteryMillivolts !== undefined ? `${(health.device.batteryMillivolts / 1000).toFixed(3)} V` : 'Not reported'} />
              <Metric label="Estimated charge" value={health.device.batteryPercentageEstimate !== null && health.device.batteryPercentageEstimate !== undefined ? `~${health.device.batteryPercentageEstimate}%` : 'Not reported'} />
              <Metric label="Battery sampled" value={health.device.batteryReportedAt ? formatDateTime(health.device.batteryReportedAt) : 'Not reported'} />
            </div>
          ) : (
            <p className="text-[15px] text-zinc-300">No production firmware telemetry has reached this gateway yet.</p>
          )}
          <p className="mt-5 text-[13px] leading-relaxed text-[#a1a1aa]">
            Device contact and battery voltage are reported when an event wakes the doorbell. Charge percentage is an estimate from voltage, not a fuel-gauge measurement; charging state and battery temperature are not available.
          </p>
        </section>

        <FirmwareSection firmware={health?.firmware} />
        <BatterySection metrics={metrics} error={metricsError} />
        <PhotoDeliverySection metrics={metrics} error={metricsError} />
      </div>
    </div>
  );
}

function HealthCard({ icon, title, status, value, detail }: { icon: React.ReactNode; title: string; status?: string; value: string; detail: string }) {
  return (
    // Two per row on phones, so the padding and value size shrink there.
    <section className="min-w-0 rounded-[20px] border border-[#232327] bg-[#0c0c0e] p-4 md:rounded-3xl md:p-6">
      <div className="mb-3 flex items-start justify-between gap-2 md:mb-5">{icon}<StatusBadge status={status} /></div>
      <h2 className="mb-1 text-[13px] font-medium text-[#a1a1aa]">{title}</h2>
      <p className="text-lg font-bold text-zinc-100 md:text-xl">{value}</p>
      <p className="mt-1.5 text-[13px] text-[#a1a1aa] [overflow-wrap:anywhere] md:mt-2">{detail}</p>
    </section>
  );
}

function Metric({ label, value, detail }: { label: string; value: string; detail?: string }) {
  return (
    <div className="rounded-2xl border border-[#232327] bg-[#111113] p-3.5">
      <span className="mb-1 block text-[13px] text-[#a1a1aa]">{label}</span>
      <span className="text-[15px] font-medium tabular-nums text-zinc-100">{value}</span>
      {detail && <span className="mt-1 block text-[13px] text-[#8b8b94]">{detail}</span>}
    </div>
  );
}

function SectionCard({ icon, title, children }: { icon: React.ReactNode; title: string; children: React.ReactNode }) {
  return (
    <section className="rounded-3xl border border-[#232327] bg-[#0c0c0e] p-6 col-span-2 xl:col-span-4">
      <h2 className="mb-4 flex items-center gap-2.5 text-lg font-semibold">{icon}{title}</h2>
      {children}
    </section>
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
  const state = {
    none: 'No release published',
    'up-to-date': 'Up to date',
    'rolled-back': `v${published} rolled back; publish a new version to retry`,
    waiting: `v${published} waiting for the next press`,
  }[firmwareState(firmware)];

  return (
    <SectionCard icon={<Download className="w-5 h-5 text-sky-400" />} title="Firmware Updates">
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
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
      <p className="mt-5 text-[13px] leading-relaxed text-[#a1a1aa]">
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
        <p className="text-sm text-zinc-300">{error ? 'Battery history is unavailable.' : 'Loading battery history…'}</p>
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
        <div className="mb-6 grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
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

      <h3 className="mb-1 text-[15px] font-semibold text-zinc-200">Battery Voltage at Each Wake</h3>
      <p className="mb-3 text-[13px] text-[#a1a1aa]">Sampled before Wi-Fi, camera, or speaker load. Gaps between lines are detected charges.</p>
      <BatteryHistoryChart
        readings={battery.readings}
        cycles={battery.cycles}
        lowAlertMillivolts={battery.lowAlertMillivolts}
        now={metrics.generatedAt}
      />

      {completed.length > 0 && (
        <div className="mt-6 overflow-x-auto">
          <h3 className="mb-2 text-[15px] font-semibold text-zinc-200">Previous Charges</h3>
          <table className="w-full text-sm text-left whitespace-nowrap">
            <thead className="text-[13px] text-[#a1a1aa]">
              <tr>
                <th className="py-2 pr-4 font-medium">Started</th>
                <th className="py-2 pr-4 font-medium">Last Reading</th>
                <th className="py-2 pr-4 font-medium text-right">Days</th>
                <th className="py-2 pr-4 font-medium text-right">Voltage</th>
                <th className="py-2 font-medium text-right">Presses</th>
              </tr>
            </thead>
            <tbody className="tabular-nums text-zinc-300">
              {completed.slice().reverse().map((cycle) => (
                <tr key={cycle.index} className="border-t border-[#1f1f23]">
                  <td className="py-2 pr-4">
                    {formatDate(cycle.startedAt)}
                    {!cycle.chargeDetected && <span className="ml-2 text-[13px] text-[#8b8b94]">history start, not a charge</span>}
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
        <summary className="inline-flex min-h-[44px] cursor-pointer items-center font-medium text-emerald-300 hover:text-emerald-200">Show all readings</summary>
        <div className="mt-3 max-h-72 overflow-y-auto">
          <table className="w-full text-left">
            <thead className="sticky top-0 bg-[#0c0c0e] text-[13px] text-[#a1a1aa]">
              <tr>
                <th className="py-2 pr-4 font-medium">Sampled</th>
                <th className="py-2 pr-4 font-medium text-right">Voltage</th>
                <th className="py-2 font-medium text-right">Estimate</th>
              </tr>
            </thead>
            <tbody className="tabular-nums text-zinc-300">
              {battery.readings.slice().reverse().map((reading, index) => (
                <tr key={`${reading.sampledAt}-${index}`} className="border-t border-[#1f1f23]">
                  <td className="py-1.5 pr-4">{formatDateTime(reading.sampledAt)}</td>
                  <td className="py-1.5 pr-4 text-right">{volts(reading.millivolts)}</td>
                  <td className="py-1.5 text-right">{reading.percentEstimate !== null ? `~${reading.percentEstimate}%` : '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>

      <p className="mt-5 text-[13px] leading-relaxed text-[#a1a1aa]">
        Voltages are measured. A charge is inferred when a reading rises at least {battery.chargeJumpMillivolts} mV above the previous one, and starts at the first reading after it. Percentages, drain, and time left are estimates from a coarse voltage curve, not a fuel gauge. One alert is sent per charge when a reading falls below {(battery.lowAlertMillivolts / 1000).toFixed(2)} V.
      </p>
    </SectionCard>
  );
}

function PhotoDeliverySection({ metrics, error }: { metrics: DeviceMetricsData | null; error: boolean }) {
  const icon = <Camera className="w-5 h-5 text-sky-400" />;
  return (
    <SectionCard icon={icon} title="Photo Delivery">
      {!metrics ? (
        <p className="text-sm text-zinc-300">{error ? 'Photo delivery metrics are unavailable.' : 'Loading photo delivery…'}</p>
      ) : (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          {metrics.photoDelivery.map((window) => {
            const rate = window.presses > 0
              ? `${((window.photosUploaded / window.presses) * 100).toFixed(window.photosUploaded === window.presses ? 0 : 1)}%`
              : null;
            return (
              <div key={window.windowDays} className="rounded-2xl border border-[#232327] bg-[#111113] p-4">
                <span className="mb-2 block text-[13px] text-[#a1a1aa]">Last {window.windowDays} days</span>
                <p className="text-2xl font-bold tabular-nums text-zinc-100">
                  {window.photosUploaded} of {window.presses}
                  <span className="ml-2 text-sm font-medium text-[#a1a1aa]">{window.presses === 1 ? 'press' : 'presses'} delivered a photo{rate ? ` (${rate})` : ''}</span>
                </p>
                <p className="mt-2 text-[13px] tabular-nums text-[#a1a1aa]">
                  {window.medianSeconds !== null
                    ? `Median ${window.medianSeconds.toFixed(1)} s, 90th percentile ${window.p90Seconds?.toFixed(1)} s from press alert to photo stored`
                    : 'No timed uploads in this window'}
                </p>
              </div>
            );
          })}
        </div>
      )}
      <p className="mt-5 text-[13px] leading-relaxed text-[#a1a1aa]">
        Counts initial presses whose alert reached the gateway; a wake that never connected to Wi-Fi is not visible here. Presses still uploading are excluded for two minutes.
      </p>
    </SectionCard>
  );
}
