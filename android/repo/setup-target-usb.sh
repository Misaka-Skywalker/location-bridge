#!/data/data/com.termux/files/usr/bin/bash
set -eu
umask 077
: "${TERMUX_USB_FD:?USB permission is required}"
# This script is copied into a private directory owned by the current pairing attempt.
cd -- "$(dirname -- "$0")"
[[ -f start ]] || exit 1
exec usbmuxd -f -p -S "$PWD/mux.sock" -P "$PWD/mux.pid"
