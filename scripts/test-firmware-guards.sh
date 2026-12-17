#!/usr/bin/env bash
# Builds and runs the firmware's host tests: firmware logic compiled for this
# PC with tests/firmware/host/ standing in for the few ESP-IDF headers it needs.
set -euo pipefail

repo_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
build_dir="$(mktemp -d "${TMPDIR:-/tmp}/smart-doorbell-host-tests.XXXXXX")"
trap 'rm -rf "$build_dir"' EXIT

cxx_flags=(-std=c++17 -Wall -Wextra -Wpedantic -Werror
  -I"$repo_dir/main" -I"$repo_dir/tests/firmware/host")

run_test() {
  local name="$1"
  shift
  echo "== $name"
  ${CXX:-c++} "${cxx_flags[@]}" "$@" -o "$build_dir/$name"
  "$build_dir/$name"
}

run_test intercom_protocol_test \
  "$repo_dir/main/services/intercom_protocol.cpp" \
  "$repo_dir/tests/firmware/intercom_protocol_test.cpp"

run_test controller_logic_test \
  "$repo_dir/tests/firmware/controller_logic_test.cpp"

run_test ota_logic_test \
  "$repo_dir/tests/firmware/ota_logic_test.cpp"

run_test camera_tuning_logic_test \
  "$repo_dir/tests/firmware/camera_tuning_logic_test.cpp"

run_test chime_policy_test \
  "$repo_dir/tests/firmware/chime_policy_test.cpp"

run_test camera_white_balance_test \
  "$repo_dir/tests/firmware/camera_white_balance_test.cpp"

run_test wifi_connect_detail_test \
  "$repo_dir/tests/firmware/wifi_connect_detail_test.cpp"
