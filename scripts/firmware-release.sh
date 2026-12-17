#!/usr/bin/env bash
# Builds, signs, and USB-flashes doorbell firmware for over-the-air updates.
# Publish a signed build to the Pi with:
#   ./scripts/build-pi-production.sh --firmware-only --deploy
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KEY="${DOORBELL_FIRMWARE_SIGNING_KEY:-$HOME/.config/smart-doorbell/firmware-signing-key.pem}"
IDF_EXPORT="${DOORBELL_IDF_EXPORT:-$HOME/.espressif/v6.0.1/esp-idf/export.sh}"
OUT_DIR="${DOORBELL_FIRMWARE_OUTPUT_DIR:-$ROOT_DIR/dist/firmware}"
SETTLE_SECONDS="${DOORBELL_USB_SETTLE_SECONDS:-12}"

usage() {
  cat <<'EOF'
Usage: ./scripts/firmware-release.sh <command>

Commands:
  generate-key   Create the RSA-3072 signing key (refuses to overwrite one).
  build          Build the production app from a clean sdkconfig, sign it, and
                 write dist/firmware/smart-doorbell-<version>.bin, manifest.json,
                 and (for real releases) the USB flash set in dist/firmware/usb/.
  flash-usb      Wait for the doorbell on USB, then write the bootloader,
                 partition table, empty otadata, and signed app from the last
                 real build. Read-only data such as NVS is kept.

Environment:
  DOORBELL_FIRMWARE_SIGNING_KEY  default ~/.config/smart-doorbell/firmware-signing-key.pem
  DOORBELL_USB_PORT              default: the first Espressif USB serial device
  DOORBELL_USB_SETTLE_SECONDS    wait after the doorbell appears (default 12)

Bench-test images only (never publish these as releases):
  DOORBELL_FIRMWARE_VERSION=N    build with version N instead of version.txt
  DOORBELL_FIRMWARE_TEST=fail-self-test | corrupt | wrong-key
  DOORBELL_FIRMWARE_ALLOW_DIRTY=1  allow uncommitted changes
EOF
}

die() {
  echo "ERROR: $*" >&2
  exit 1
}

load_idf() {
  [[ -f "$IDF_EXPORT" ]] || die "ESP-IDF export script not found: $IDF_EXPORT"
  # shellcheck disable=SC1090
  source "$IDF_EXPORT" >/dev/null 2>&1 || die "could not load ESP-IDF from $IDF_EXPORT"
  command -v idf.py >/dev/null || die "ESP-IDF did not load from $IDF_EXPORT"
}

cmd_generate_key() {
  [[ -e "$KEY" ]] && die "$KEY already exists. Every image must be signed by the key the running firmware trusts, so it is never replaced here."
  load_idf
  local dir
  dir="$(dirname "$KEY")"
  mkdir -p "$dir"
  chmod 700 "$dir"
  (umask 077 && espsecure generate-signing-key --version 2 --scheme rsa3072 "$KEY")
  chmod 600 "$KEY"
  echo "Created $KEY"
  echo "Back it up somewhere safe. Without it, the next update has to go over USB."
}

# Reads the version string embedded in an app image (see main/ota_logic.hpp).
image_version() {
  python3 - "$1" <<'PY'
import struct, sys
data = open(sys.argv[1], 'rb').read(0x20 + 48)
if len(data) < 0x20 + 48 or data[0] != 0xE9 or struct.unpack_from('<I', data, 0x20)[0] != 0xABCD5432:
    sys.exit("not an ESP-IDF app image")
print(data[0x30:0x50].split(b'\0')[0].decode())
PY
}

require_sdkconfig() {
  local sdkconfig="$1"
  shift
  local option
  for option in "$@"; do
    grep -qxF -- "$option" "$sdkconfig" || die "$sdkconfig is missing $option"
  done
}

cmd_build() {
  [[ -f "$KEY" ]] || die "signing key not found: $KEY (run: $0 generate-key)"
  [[ -f "$ROOT_DIR/main/config.h" ]] || die "main/config.h is missing; copy main/config.example.h and fill in the real values"

  local version test_kind revision dirty
  version="${DOORBELL_FIRMWARE_VERSION:-$(tr -d '[:space:]' < "$ROOT_DIR/version.txt")}"
  [[ "$version" =~ ^[1-9][0-9]{0,8}$ ]] || die "version must be a positive integer, got '$version'"
  test_kind="${DOORBELL_FIRMWARE_TEST:-}"
  case "$test_kind" in
    ""|fail-self-test|corrupt|wrong-key) ;;
    *) die "unknown DOORBELL_FIRMWARE_TEST '$test_kind'" ;;
  esac

  # Only the firmware's own inputs must be committed; unrelated dashboard or
  # gateway work in progress does not change the image. main/config.h is
  # gitignored and holds the secrets, so it never counts.
  revision="$(git -C "$ROOT_DIR" rev-parse HEAD)"
  dirty="$(git -C "$ROOT_DIR" status --porcelain -- main components CMakeLists.txt \
    partitions.csv sdkconfig.defaults config/firmware version.txt dependencies.lock)"
  if [[ -n "$dirty" ]]; then
    [[ "${DOORBELL_FIRMWARE_ALLOW_DIRTY:-0}" == 1 ]] || die "firmware sources have uncommitted changes:
$dirty
Commit first so the image matches a commit, or set DOORBELL_FIRMWARE_ALLOW_DIRTY=1 for a bench test."
    revision="${revision}-dirty"
  fi

  local build_dir="$ROOT_DIR/build-release"
  [[ -n "$test_kind" ]] && build_dir="$ROOT_DIR/build-release-test"
  # A fresh sdkconfig every time: an existing one would keep old values
  # (rollback off, factory partition table) over the committed defaults.
  rm -rf "$build_dir"
  mkdir -p "$build_dir"
  local defaults="sdkconfig.defaults;config/firmware/sdkconfig.production.defaults"
  if [[ "$test_kind" == fail-self-test ]]; then
    printf 'CONFIG_SMART_DOORBELL_OTA_TEST_FAIL_SELF_TEST=y\n' > "$build_dir/sdkconfig.test"
    defaults="$defaults;$build_dir/sdkconfig.test"
  fi

  load_idf
  echo "Building firmware version $version (${test_kind:-release}) from $revision..."
  (
    cd "$ROOT_DIR"
    idf.py -B "$build_dir" -D SDKCONFIG="$build_dir/sdkconfig" \
      -D "SDKCONFIG_DEFAULTS=$defaults" -D PROJECT_VER="$version" build
  ) > "$build_dir.log" 2>&1 || {
    tail -40 "$build_dir.log" >&2
    die "build failed; full log in $build_dir.log"
  }

  require_sdkconfig "$build_dir/sdkconfig" \
    CONFIG_SMART_DOORBELL_PRODUCTION_APP=y \
    CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE=y \
    CONFIG_SECURE_SIGNED_APPS_NO_SECURE_BOOT=y \
    CONFIG_SECURE_SIGNED_APPS_RSA_SCHEME=y \
    CONFIG_SECURE_SIGNED_ON_UPDATE_NO_SECURE_BOOT=y \
    'CONFIG_PARTITION_TABLE_CUSTOM_FILENAME="partitions.csv"' \
    'CONFIG_ESPTOOLPY_FLASHSIZE="16MB"'
  if [[ "$test_kind" != fail-self-test ]] &&
     grep -q '^CONFIG_SMART_DOORBELL_OTA_TEST_FAIL_SELF_TEST=y' "$build_dir/sdkconfig"; then
    die "a release build has the self-test failure hook enabled"
  fi
  [[ "$(image_version "$build_dir/smart-doorbell.bin")" == "$version" ]] ||
    die "the built image does not carry version $version"

  mkdir -p "$OUT_DIR"
  local image="$OUT_DIR/smart-doorbell-$version.bin"
  local sign_key="$KEY"
  if [[ "$test_kind" == wrong-key ]]; then
    sign_key="$build_dir/untrusted-test-key.pem"
    espsecure generate-signing-key --version 2 --scheme rsa3072 "$sign_key" >/dev/null
  fi
  espsecure sign-data --version 2 --keyfile "$sign_key" \
    --output "$image.tmp" "$build_dir/smart-doorbell.bin" >/dev/null
  if [[ "$test_kind" != wrong-key ]]; then
    espsecure verify-signature --version 2 --keyfile "$KEY" "$image.tmp" >/dev/null ||
      die "the signed image does not verify against $KEY"
  fi
  if [[ "$test_kind" == corrupt ]]; then
    # Flip one byte in the middle of the signed image. The device must refuse it.
    python3 - "$image.tmp" <<'PY'
import sys
path = sys.argv[1]
data = bytearray(open(path, 'rb').read())
data[len(data) // 2] ^= 0xFF
open(path, 'wb').write(data)
PY
  fi
  mv -f "$image.tmp" "$image"

  local size sha256 built_at
  size="$(stat -c %s "$image")"
  sha256="$(sha256sum "$image" | cut -d' ' -f1)"
  built_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  python3 - "$OUT_DIR/manifest.json" "$version" "smart-doorbell-$version.bin" \
    "$size" "$sha256" "$revision" "$built_at" "$test_kind" <<'PY'
import json, os, sys
path, version, file, size, sha256, commit, built_at, test = sys.argv[1:]
manifest = {"version": int(version), "file": file, "size": int(size),
            "sha256": sha256, "commit": commit, "builtAt": built_at}
if test:
    manifest["test"] = test
with open(path + ".tmp", "w") as out:
    json.dump(manifest, out, indent=2)
    out.write("\n")
os.replace(path + ".tmp", path)
PY

  if [[ -z "$test_kind" ]]; then
    local usb="$OUT_DIR/usb"
    rm -rf "$usb"
    mkdir -p "$usb"
    cp "$build_dir/bootloader/bootloader.bin" "$usb/bootloader.bin"
    cp "$build_dir/partition_table/partition-table.bin" "$usb/partition-table.bin"
    cp "$build_dir/ota_data_initial.bin" "$usb/ota_data_initial.bin"
    cp "$image" "$usb/app.bin"
    printf 'version=%s\ncommit=%s\nbuilt_at=%s\n' "$version" "$revision" "$built_at" > "$usb/release.txt"
  fi

  echo "Signed image: $image ($size bytes, sha256 $sha256)"
  [[ -n "$test_kind" ]] && echo "This is a '$test_kind' bench-test image. Do not leave it published."
  return 0
}

find_port() {
  if [[ -n "${DOORBELL_USB_PORT:-}" ]]; then
    [[ -e "$DOORBELL_USB_PORT" ]] && printf '%s\n' "$DOORBELL_USB_PORT"
    return 0
  fi
  compgen -G '/dev/serial/by-id/*Espressif*' | head -1 || true
}

wait_for_port() {
  local timeout_s="$1" deadline=$((SECONDS + $1)) port
  while (( SECONDS < deadline )); do
    port="$(find_port)"
    if [[ -n "$port" ]]; then
      printf '%s\n' "$port"
      return 0
    fi
    sleep 0.3
  done
  echo "ERROR: no doorbell on USB after ${timeout_s} s" >&2
  return 1
}

cmd_flash_usb() {
  local usb="$OUT_DIR/usb" file
  for file in bootloader.bin partition-table.bin ota_data_initial.bin app.bin release.txt; do
    [[ -f "$usb/$file" ]] || die "missing $usb/$file; run: $0 build"
  done
  if grep -q '^commit=.*-dirty$' "$usb/release.txt" && [[ "${DOORBELL_FIRMWARE_ALLOW_DIRTY:-0}" != 1 ]]; then
    die "$usb/release.txt was built from uncommitted changes; commit first and rerun '$0 build' (or set DOORBELL_FIRMWARE_ALLOW_DIRTY=1 for a bench test)."
  fi
  load_idf
  espsecure verify-signature --version 2 --keyfile "$KEY" "$usb/app.bin" >/dev/null ||
    die "$usb/app.bin is not signed with $KEY"
  echo "Flashing:"
  sed 's/^/  /' "$usb/release.txt"
  echo "Plug the doorbell in the working way up, press the button once, then leave the cable alone."

  local port
  port="$(wait_for_port 600)"
  echo "Doorbell found on $port; waiting ${SETTLE_SECONDS} s for its photo upload..."
  sleep "$SETTLE_SECONDS"

  # Once esptool has the chip in download mode it stays awake, so a dropped
  # link can be retried. Each attempt rewrites and hash-checks every region.
  local attempt
  for attempt in 1 2 3 4 5; do
    port="$(wait_for_port 60)" || continue
    if python -m esptool --chip esp32s3 -p "$port" --before default-reset \
        --after no-reset write-flash --flash-mode dio --flash-size keep \
        --flash-freq 80m \
        0x0 "$usb/bootloader.bin" \
        0x8000 "$usb/partition-table.bin" \
        0xf000 "$usb/ota_data_initial.bin" \
        0x20000 "$usb/app.bin"; then
      # Reset only after every region verified, so a failed attempt never
      # boots a half-written flash.
      port="$(wait_for_port 60)"
      python -m esptool --chip esp32s3 -p "$port" --after hard-reset chip-id >/dev/null
      echo "Flashed and reset. The doorbell boots the new image and goes back to sleep."
      return 0
    fi
    echo "Attempt $attempt failed; retrying..." >&2
    sleep 2
  done
  die "flashing failed after 5 attempts. The chip may still be in download mode: rerun this command."
}

case "${1:-}" in
  generate-key) cmd_generate_key ;;
  build) cmd_build ;;
  flash-usb) cmd_flash_usb ;;
  -h|--help|"") usage ;;
  *) usage >&2; exit 2 ;;
esac
