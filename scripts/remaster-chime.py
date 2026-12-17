#!/usr/bin/env python3
"""Deterministically remaster main/assets/doorbell_chime.pcm for hallway loudness.

Input/output format: 44.1 kHz, 16-bit signed little-endian, stereo PCM.
Dependencies: Python 3 standard library + numpy (no scipy).

DSP chain:
  1. Trim leading silence, keeping ~2 ms cosine fade-in lead-in.
  2. 2nd-order Butterworth high-pass filter at 250 Hz.
  3. Peaking presence boost (+3.5 dB at 2.5 kHz, Q = 1.0).
  4. Stereo-linked soft-knee compressor (-10 dBFS, 3:1, 3 ms attack, 80 ms release)
     followed by +4.5 dB make-up gain and linear-below-0.55 soft ceiling limiter.
  5. Peak-normalize to -0.5 dBFS (<= 31200).
  6. Trim inaudible tail below -42 dBFS (20 ms RMS) with a 40 ms cosine fade-out.
"""

from __future__ import annotations

import argparse
import hashlib
import math
import os
import pathlib
import subprocess
import sys
import tempfile

import numpy as np

SAMPLE_RATE_HZ = 44100
CHANNELS = 2
BYTES_PER_FRAME = CHANNELS * 2
ORIGINAL_RAW_SHA256 = (
    "cbe165416750ce05885ecaddaa26d4a4a1ea6624ef190b601db919f9ddb9b5d0"
)
ORIGINAL_RAW_GIT_REF = (
    "6e7b39ffb98603379e5b1495e3c58b10afbdfe03:main/assets/doorbell_chime.pcm"
)


def biquad_filter(
    signal: np.ndarray,
    b: tuple[float, float, float],
    a: tuple[float, float, float],
) -> np.ndarray:
    """Apply a normalized 2nd-order IIR biquad filter channel-by-channel."""
    b0, b1, b2 = b
    _, a1, a2 = a
    out = np.empty_like(signal)
    for ch in range(signal.shape[1]):
        col = signal[:, ch].tolist()
        y = [0.0] * len(col)
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
        for i, x0 in enumerate(col):
            y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            y[i] = y0
            x2, x1 = x1, x0
            y2, y1 = y1, y0
        out[:, ch] = y
    return out


def butterworth_highpass_coeffs(
    cutoff_hz: float, sample_rate_hz: int
) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
    w0 = 2.0 * math.pi * cutoff_hz / sample_rate_hz
    alpha = math.sin(w0) / math.sqrt(2.0)
    cosw = math.cos(w0)
    a0 = 1.0 + alpha
    b = ((1.0 + cosw) / (2.0 * a0), -(1.0 + cosw) / a0, (1.0 + cosw) / (2.0 * a0))
    a = (1.0, -2.0 * cosw / a0, (1.0 - alpha) / a0)
    return b, a


def peaking_eq_coeffs(
    center_hz: float, gain_db: float, q: float, sample_rate_hz: int
) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
    w0 = 2.0 * math.pi * center_hz / sample_rate_hz
    amp = 10.0 ** (gain_db / 40.0)
    alpha = math.sin(w0) / (2.0 * q)
    cosw = math.cos(w0)
    a0 = 1.0 + alpha / amp
    b = (
        (1.0 + alpha * amp) / a0,
        (-2.0 * cosw) / a0,
        (1.0 - alpha * amp) / a0,
    )
    a = (1.0, (-2.0 * cosw) / a0, (1.0 - alpha / amp) / a0)
    return b, a


def soft_knee_compressor(
    signal: np.ndarray,
    sample_rate_hz: int,
    threshold_db: float = -10.0,
    ratio: float = 3.0,
    knee_db: float = 4.0,
    attack_ms: float = 3.0,
    release_ms: float = 80.0,
) -> np.ndarray:
    att_coeff = math.exp(-1.0 / ((attack_ms / 1000.0) * sample_rate_hz))
    rel_coeff = math.exp(-1.0 / ((release_ms / 1000.0) * sample_rate_hz))
    level = np.max(np.abs(signal), axis=1).tolist()
    gains = [1.0] * len(level)
    env = 0.0
    half_knee = knee_db / 2.0
    inv_ratio_minus_one = (1.0 / ratio) - 1.0

    for i, sample_peak in enumerate(level):
        if sample_peak > env:
            env = att_coeff * env + (1.0 - att_coeff) * sample_peak
        else:
            env = rel_coeff * env + (1.0 - rel_coeff) * sample_peak

        db = 20.0 * math.log10(max(env, 1e-9))
        if db <= threshold_db - half_knee:
            out_db = db
        elif db >= threshold_db + half_knee:
            out_db = threshold_db + (db - threshold_db) / ratio
        else:
            delta = db - threshold_db + half_knee
            out_db = db + inv_ratio_minus_one * (delta * delta) / (2.0 * knee_db)
        gains[i] = 10.0 ** ((out_db - db) / 20.0)

    return signal * np.asarray(gains, dtype=np.float64)[:, None]


def remaster_pcm(raw_bytes: bytes) -> bytes:
    if len(raw_bytes) == 0 or (len(raw_bytes) % BYTES_PER_FRAME) != 0:
        raise ValueError(
            f"Input PCM byte length ({len(raw_bytes)}) must be a non-zero multiple of {BYTES_PER_FRAME}"
        )

    x = (
        np.frombuffer(raw_bytes, dtype="<i2")
        .astype(np.float64)
        .reshape(-1, CHANNELS)
        / 32768.0
    )

    # 1. Trim leading silence, keeping a clean ~2 ms lead-in with cosine fade-in.
    abs_lr = np.max(np.abs(x), axis=1)
    onset_thresh = 10.0 ** (-45.0 / 20.0)
    above_onset = np.where(abs_lr >= onset_thresh)[0]
    onset = int(above_onset[0]) if len(above_onset) > 0 else 0
    lead_frames = int(round(0.002 * SAMPLE_RATE_HZ))
    start = max(0, onset - lead_frames)
    x = x[start:].copy()
    if lead_frames > 0 and len(x) >= lead_frames:
        ramp = 0.5 * (1.0 - np.cos(np.pi * np.arange(lead_frames) / lead_frames))
        x[:lead_frames] *= ramp[:, None]

    # 2. 2nd-order Butterworth HPF at 250 Hz.
    b_hp, a_hp = butterworth_highpass_coeffs(250.0, SAMPLE_RATE_HZ)
    x = biquad_filter(x, b_hp, a_hp)

    # 3. Gentle presence peaking boost (+3.5 dB @ 2.5 kHz, Q = 1.0).
    b_pk, a_pk = peaking_eq_coeffs(2500.0, 3.5, 1.0, SAMPLE_RATE_HZ)
    x = biquad_filter(x, b_pk, a_pk)

    # 4. Soft-knee compressor + make-up gain + linear-below-threshold soft limiter.
    x = soft_knee_compressor(
        x,
        SAMPLE_RATE_HZ,
        threshold_db=-10.0,
        ratio=3.0,
        knee_db=4.0,
        attack_ms=3.0,
        release_ms=80.0,
    )
    x *= 10.0 ** (4.5 / 20.0)
    limit_knee = 0.55
    ax = np.abs(x)
    over = ax > limit_knee
    x = np.where(
        over,
        np.sign(x)
        * (limit_knee + (1.0 - limit_knee) * np.tanh((ax - limit_knee) / (1.0 - limit_knee))),
        x,
    )

    # 5. Peak-normalize to -0.5 dBFS.
    peak_now = float(np.max(np.abs(x)))
    if peak_now <= 0.0:
        raise ValueError("Processed signal is silent")
    target_norm = 10.0 ** (-0.5 / 20.0)
    x *= target_norm / peak_now

    # 6. Trim inaudible tail below -42 dBFS (20 ms sliding RMS) + 40 ms cosine fade-out.
    win = int(round(0.020 * SAMPLE_RATE_HZ))
    fade_frames = int(round(0.040 * SAMPLE_RATE_HZ))
    if len(x) > win + fade_frames:
        sq = np.mean(x * x, axis=1)
        cs = np.cumsum(np.insert(sq, 0, 0.0))
        win_rms_db = 10.0 * np.log10(
            np.maximum((cs[win:] - cs[:-win]) / win, 1e-18)
        )
        above_tail = np.where(win_rms_db >= -42.0)[0]
        if len(above_tail) > 0:
            end_frame = min(len(x), int(above_tail[-1]) + win + fade_frames)
            x = x[:end_frame].copy()
    actual_fade = min(fade_frames, len(x))
    if actual_fade > 0:
        fade_out = 0.5 * (1.0 + np.cos(np.pi * np.arange(actual_fade) / actual_fade))
        x[-actual_fade:] *= fade_out[:, None]

    pcm = np.clip(np.rint(x * 32768.0), -32768, 32767).astype("<i2")
    return pcm.tobytes()


def _load_git_blob_if_original(repo_root: pathlib.Path, rev_spec: str) -> bytes | None:
    proc = subprocess.run(
        ["git", "-C", str(repo_root), "show", rev_spec],
        capture_output=True,
        check=False,
    )
    if proc.returncode == 0 and hashlib.sha256(proc.stdout).hexdigest() == ORIGINAL_RAW_SHA256:
        return proc.stdout
    return None


def load_default_source(repo_root: pathlib.Path, default_path: pathlib.Path, force: bool) -> bytes:
    if default_path.is_file():
        disk_bytes = default_path.read_bytes()
        disk_sha = hashlib.sha256(disk_bytes).hexdigest()
        if disk_sha == ORIGINAL_RAW_SHA256 or force:
            return disk_bytes

    pinned = _load_git_blob_if_original(repo_root, ORIGINAL_RAW_GIT_REF)
    if pinned is not None:
        return pinned

    log_proc = subprocess.run(
        ["git", "-C", str(repo_root), "log", "--format=%H", "--", "main/assets/doorbell_chime.pcm"],
        capture_output=True,
        text=True,
        check=False,
    )
    if log_proc.returncode == 0:
        for commit in log_proc.stdout.splitlines():
            commit = commit.strip()
            if not commit:
                continue
            candidate = _load_git_blob_if_original(
                repo_root, f"{commit}:main/assets/doorbell_chime.pcm"
            )
            if candidate is not None:
                return candidate

    raise RuntimeError(
        f"{default_path} is missing or does not match original SHA-256 ({ORIGINAL_RAW_SHA256}) "
        "and git history does not hold the original asset; pass --input or --force explicitly."
    )


def write_bytes_atomic(path: pathlib.Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path: pathlib.Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="wb",
            dir=path.parent,
            prefix=f".{path.name}.",
            suffix=".tmp",
            delete=False,
        ) as tmp:
            tmp_path = pathlib.Path(tmp.name)
            tmp.write(data)
            tmp.flush()
            os.fsync(tmp.fileno())
        os.replace(tmp_path, path)
        tmp_path = None
    finally:
        if tmp_path is not None:
            tmp_path.unlink(missing_ok=True)


def main() -> int:
    repo_root = pathlib.Path(__file__).resolve().parent.parent
    default_asset = repo_root / "main" / "assets" / "doorbell_chime.pcm"

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--input",
        type=pathlib.Path,
        default=None,
        help="Input 44.1 kHz 16-bit LE stereo PCM path (defaults to original doorbell_chime.pcm).",
    )
    parser.add_argument(
        "--output",
        type=pathlib.Path,
        default=default_asset,
        help=f"Output PCM path (default: {default_asset}).",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Process default input path even if its SHA-256 does not match the original asset.",
    )
    args = parser.parse_args()

    if args.input is not None:
        raw_bytes = args.input.read_bytes()
    else:
        raw_bytes = load_default_source(repo_root, default_asset, args.force)

    out_bytes = remaster_pcm(raw_bytes)
    pcm = np.frombuffer(out_bytes, dtype="<i2").reshape(-1, CHANNELS)
    frames = pcm.shape[0]
    duration_s = frames / float(SAMPLE_RATE_HZ)
    peak = int(np.max(np.abs(pcm)))
    peak_dbfs = 20.0 * math.log10(peak / 32768.0)
    rms_dbfs = 20.0 * math.log10(
        float(np.sqrt(np.mean((pcm.astype(np.float64) / 32768.0) ** 2)))
    )

    if len(out_bytes) % BYTES_PER_FRAME != 0:
        raise AssertionError("Output is not 4-byte aligned")
    if peak > 31200:
        raise AssertionError(f"Output peak {peak} exceeds 31200 (-0.43 dBFS)")
    if args.input is None and not args.force:
        if not (-14.0 <= rms_dbfs <= -12.0):
            raise AssertionError(f"Output RMS {rms_dbfs:.2f} dBFS outside [-14, -12] dBFS")
        if not (1.5 <= duration_s <= 1.9):
            raise AssertionError(f"Output duration {duration_s:.3f} s outside [1.5, 1.9] s")

    write_bytes_atomic(args.output, out_bytes)
    sha = hashlib.sha256(out_bytes).hexdigest()
    print(
        f"Remastered {args.output}: {len(out_bytes)} bytes ({frames} frames, "
        f"{duration_s:.3f} s), peak={peak} ({peak_dbfs:.2f} dBFS), "
        f"rms={rms_dbfs:.2f} dBFS, sha256={sha}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
