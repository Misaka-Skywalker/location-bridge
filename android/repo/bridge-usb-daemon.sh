#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
: "${TERMUX_USB_FD:?USB permission is required}"
session=$(dirname -- "$0")
exec {lease_fd}<"$session/usb.lock"
# Only the supervisor owns the exclusive lease. A late permission reply has no work left.
if flock -sn "$lease_fd"; then exit 1; fi
usbmuxd -f -p -S "$session/mux.sock" -P "$session/mux.pid" {lease_fd}<&- >>"$session/../usbmuxd.log" 2>&1 &
daemon=$!
flock -s "$lease_fd" &
lease_end=$!
finish() {
  kill "$daemon" "$lease_end" 2>/dev/null || :
  wait "$daemon" "$lease_end" 2>/dev/null || :
}
trap finish EXIT
trap 'exit 1' TERM INT
wait -n "$daemon" "$lease_end"
