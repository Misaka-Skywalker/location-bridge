"""Read local pairings for the Android picker. Stdout is the private Termux result."""
import json
import sys
from pathlib import Path

from bridge_service import target_snapshot
from bridge_targets import canonical_udid, catalog


def directory(root, paired, snapshot):
    rows = {}
    for entry in paired(root):
        device = dict(entry)
        key = canonical_udid(device['id'])
        if not key or key in rows:
            raise ValueError('Invalid pairing directory')
        device['id'] = key
        device['state'] = 'idle'
        rows[key] = device
    active_run, states = snapshot()
    for raw, state in states.items():
        key = canonical_udid(raw)
        if not key:
            continue
        if key not in rows and state in ('connecting', 'connected', 'stopping', 'clear_pending'):
            rows[key] = dict(id=key, name='', usb=False, wifi=False)
        if key in rows:
            rows[key]['state'] = state
    result = {'version': 1, 'devices': list(rows.values())}
    if active_run:
        result['active_run'] = active_run
    return result


if __name__ == '__main__':
    try:
        result = directory(Path.home() / 'location-bridge', catalog, target_snapshot)
        print(json.dumps(result, ensure_ascii=False, separators=(',', ':')))
    except (OSError, ValueError, RuntimeError):
        sys.exit(1)
