#!/usr/bin/env python3
"""Install the staged service and confirm a target in the existing guest runtime."""
import asyncio
import contextlib
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
from uuid import UUID, uuid4
from bridge_targets import (
    canonical_udid, configured_targets, mobile_model, read_record,
    remote_fields, remote_key_matches, safe_name,
)

BUNDLE = Path(__file__).resolve().parent
GUEST_SETUP = '/mnt/lb-setup/setup-target.py'
GUEST_PYTHON = '/opt/location-bridge/bin/python'
GUEST_MUX = '/mnt/lb-usbmuxd'
GUEST_WIFI_HOME = '/mnt/lb-pair'
WIFI_HOST_NAME = 'Location Bridge'
WIFI_TIMEOUT = 120
FILES = (
    'bridge-launch.sh', 'bridge-usb-daemon.sh', 'bridge_discovery.py', 'bridge_external.py',
    'bridge_fusion.py', 'bridge_group.py', 'bridge_service.py', 'bridge_status.py', 'bridge_targets.py',
    'bridge_usb.py', 'bridge_worker.py', 'configure-app-launch.py', 'configure-source.sh',
    'external_location.py', 'list-targets.py',
)
UDID = re.compile(r'[A-Za-z0-9-]{1,128}')
PIN = re.compile(r'Enter this code on your device: ([0-9]{6})')


class SetupError(Exception):
    def __init__(self, status):
        self.status = status


def target_config(root):
    try:
        value = configured_targets(root / 'bridge-config.json')
        if 'udid' in value and not valid_udid(value['udid']):
            raise ValueError('Invalid target configuration')
        return value
    except ValueError:
        raise SetupError(23) from None


def source_key(root):
    from bridge_service import fusion_key

    try:
        return fusion_key(json.loads((root / 'source-config.json').read_text(encoding='utf-8')))
    except (OSError, ValueError):
        raise SetupError(26) from None


def deploy(root):
    if any(not (BUNDLE / name).is_file() for name in FILES):
        raise SetupError(22)

    # The existing source token is a trust credential and may never be replaced implicitly.
    source = root / 'source-config.json'
    if source.exists() or source.is_symlink():
        source_key(root)

    old_service = root / 'bridge_service.py'
    target = root / 'bridge-config.json'
    if old_service.is_file() and not target.exists() and not target.is_symlink():
        legacy_target = re.search(r"^TARGET\s*=\s*['\"][A-Za-z0-9-]{1,128}['\"]\s*$",
                                  old_service.read_text(encoding='utf-8'), re.MULTILINE)
        if legacy_target:
            result = subprocess.run([sys.executable, str(BUNDLE / 'migrate-target.py')],
                                    stdout=subprocess.DEVNULL, timeout=10)
            if result.returncode != 0:
                raise SetupError(23)

    with tempfile.TemporaryDirectory(prefix='.deploy-', dir=root) as tmp:
        staged = Path(tmp)
        for name in FILES:
            destination = root / name
            if destination.is_dir():
                raise SetupError(22)
            shutil.copyfile(BUNDLE / name, staged / name)
            (staged / name).chmod(0o700 if name.endswith('.sh') else 0o600)
        for name in FILES:
            os.replace(staged / name, root / name)


def valid_udid(value):
    return isinstance(value, str) and UDID.fullmatch(value) is not None


def same_udid(left, right):
    if not valid_udid(left) or not valid_udid(right):
        return False
    return (canonical_udid(left) or left.lower()) == (canonical_udid(right) or right.lower())


def guest(*command, binds=()):
    return ['proot-distro', 'login', '--isolated', '--bind', f'{BUNDLE}:/mnt/lb-setup',
            *(part for bind in binds for part in ('--bind', bind)), 'lb-python', '--', *command]


def run(*command, timeout, capture=False):
    return subprocess.run(command, timeout=timeout, stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                          stdout=subprocess.PIPE if capture else subprocess.DEVNULL, text=True)


def guest_confirmation(step, udid, *, status_on_failure, binds=(), variables=()):
    result = run(*guest('env', *variables, GUEST_PYTHON, GUEST_SETUP, step, udid, binds=binds),
                 timeout=80, capture=True)
    if result.returncode:
        if result.returncode in {22, 23, 24, 25, 26, 27, 29, 30}:
            raise SetupError(result.returncode)
        raise SetupError(status_on_failure)
    try:
        confirmed = json.loads(result.stdout)
    except ValueError:
        raise SetupError(23) from None
    if (not isinstance(confirmed, dict) or not canonical_udid(confirmed.get('id'))
            or (udid and not same_udid(confirmed['id'], udid))):
        raise SetupError(23)
    return confirmed


def only_usb_path(root):
    try:
        result = run('termux-usb', '-l', timeout=15, capture=True)
        devices = json.loads(result.stdout)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        raise SetupError(24) from None
    if result.returncode or not isinstance(devices, list):
        raise SetupError(24)
    if not devices:
        from bridge_usb import request

        # Auto preserves an active USB debugging connection and filters Apple mobile devices.
        try:
            role = asyncio.run(request(source_key(root), operation='auto'))
        except (SetupError, OSError, TimeoutError, ValueError):
            raise SetupError(24) from None
        if role['result'] != 'host':
            raise SetupError(24)
        devices = role['devices']
    if (len(devices) != 1
            or not isinstance(devices[0], str) or not re.fullmatch(r'/dev/bus/usb/[0-9]+/[0-9]+', devices[0])):
        raise SetupError(24)
    return devices[0]


def usb_pair(root, expected):
    device = only_usb_path(root)
    with tempfile.TemporaryDirectory(prefix='.usb-', dir=root) as tmp:
        attempt = Path(tmp)
        callback = attempt / 'open-usb'
        shutil.copyfile(BUNDLE / 'setup-target-usb.sh', callback)
        callback.chmod(0o700)
        start = attempt / 'start'
        start.touch()
        sock = attempt / 'mux.sock'
        pidfile = attempt / 'mux.pid'
        with subprocess.Popen(['termux-usb', '-r', '-E', '-e', str(callback), device],
                              stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                              stderr=subprocess.DEVNULL, start_new_session=True) as opener:
            try:
                stop_at = time.monotonic() + 65
                while not sock.is_socket():
                    if time.monotonic() >= stop_at or opener.poll() not in (None, 0):
                        raise SetupError(24)
                    time.sleep(0.1)
                return guest_confirmation('usb-guest', expected, status_on_failure=24,
                                          binds=(f'{sock}:{GUEST_MUX}',),
                                          variables=(f'USBMUXD_SOCKET_ADDRESS={GUEST_MUX}',))
            finally:
                start.unlink(missing_ok=True)
                if opener.poll() is None:
                    with contextlib.suppress(ProcessLookupError):
                        os.killpg(opener.pid, signal.SIGTERM)
                    try:
                        opener.wait(timeout=3)
                    except subprocess.TimeoutExpired:
                        with contextlib.suppress(ProcessLookupError):
                            os.killpg(opener.pid, signal.SIGKILL)
                if pidfile.is_file():
                    # Only this invocation can write this PID file.
                    with contextlib.suppress(OSError, subprocess.TimeoutExpired):
                        run('usbmuxd', '-X', '-P', str(pidfile), timeout=4)


async def usb_guest(expected):
    from pymobiledevice3 import usbmux
    from pymobiledevice3.lockdown import create_using_usbmux
    from pymobiledevice3.pair_records import get_preferred_pair_record

    deadline = time.monotonic() + 6
    while True:
        devices = [item for item in await usbmux.list_devices() if item.connection_type == 'USB']
        if devices or time.monotonic() >= deadline:
            break
        await asyncio.sleep(0.25)
    if len(devices) != 1:
        raise SetupError(24)
    serial = devices[0].serial
    if not canonical_udid(serial) or (expected and not same_udid(serial, expected)):
        raise SetupError(23)
    client = await create_using_usbmux(serial=serial, connection_type='USB', autopair=False)
    async with client:
        model = client.all_values.get('ProductType') or await client.get_value('', 'ProductType')
        if not mobile_model(model):
            raise SetupError(23)
        if not client.paired:
            await client.pair(timeout=50)
            if not await client.validate_pairing():
                raise SetupError(26)
        if not same_udid(client.udid, serial) or not mobile_model(client.all_values.get('ProductType')):
            raise SetupError(23)
        recorded = await get_preferred_pair_record(client.identifier, client.pairing_records_cache_folder)
        if (not isinstance(recorded, dict) or not recorded.get('HostPrivateKey')
                or recorded.get('HostID') != client.host_id):
            raise SetupError(26)
        return dict(id=client.udid, name=safe_name(client.all_values.get('DeviceName')), model=model)


def remote_record(path, expected, *, require_peer):
    if path.suffix != '.plist' or not path.stem.startswith('remote_'):
        return None
    if not same_udid(path.stem.removeprefix('remote_'), expected):
        return None
    value = read_record(path)
    if not remote_fields(value):
        return None
    peer = value.get('peer_udid')
    model = value.get('peer_model')
    if require_peer or peer is not None or model is not None:
        return value if same_udid(peer, expected) and mobile_model(model) else None
    # Older records are keyed by the library-authenticated remote identifier.
    return value


def matching_record(records, expected):
    for path in sorted(records.glob('remote_*.plist')):
        value = remote_record(path, expected, require_peer=False)
        if value is not None and remote_key_matches(value):
            return path, value
    return None


def remote_metadata(path, value):
    return dict(id=path.stem.removeprefix('remote_'), name=safe_name(value.get('peer_name')),
                model=value.get('peer_model') or '')


def existing_repair_path(records, expected):
    matches = [path for path in records.glob('remote_*.plist')
               if same_udid(path.stem.removeprefix('remote_'), expected)]
    if len(matches) != 1 or not stat.S_ISREG(matches[0].lstat().st_mode):
        raise SetupError(30)
    return matches[0]


def wifi_guest(step, expected):
    from pymobiledevice3.common import get_home_folder

    records = get_home_folder()
    repair = step in ('wifi-repair-check', 'wifi-replace')
    if repair and canonical_udid(expected) is None:
        raise SetupError(23)
    if step == 'wifi-repair-check':
        existing_repair_path(records, expected)
        return dict(id=expected)
    if step == 'wifi-existing':
        existing = matching_record(records, expected)
        if existing:
            return remote_metadata(*existing)
        raise SetupError(26)

    staged = list(Path(f'{GUEST_WIFI_HOME}/.pymobiledevice3').iterdir())
    if not staged:
        raise SetupError(26)
    if len(staged) != 1:
        raise SetupError(23)
    path = staged[0]
    serial = path.stem.removeprefix('remote_')
    if canonical_udid(serial) is None or (expected and not same_udid(serial, expected)):
        raise SetupError(23)
    value = remote_record(path, serial, require_peer=True)
    if value is None or not remote_key_matches(value):
        raise SetupError(23)
    # Pair-Verify needs the exact host identity registered during the PIN handshake.
    host_identifier = value.get('host_identifier')
    host_alt_irk = value.get('host_alt_irk')
    if not isinstance(host_identifier, str) or not isinstance(host_alt_irk, bytes) or len(host_alt_irk) != 16:
        raise SetupError(23)
    try:
        host_id = UUID(host_identifier)
    except ValueError:
        raise SetupError(23) from None
    if host_id.version != 4:
        raise SetupError(23)
    if repair:
        destination = existing_repair_path(records, expected)
    else:
        if matching_record(records, serial):
            raise SetupError(29)
        if any(same_udid(old.stem.removeprefix('remote_'), serial) for old in records.glob('remote_*.plist')):
            raise SetupError(26)
        destination = records / path.name

    metadata = remote_metadata(destination, value)
    stream = tempfile.NamedTemporaryFile(dir=records, prefix='.setup-', delete=False)
    temporary = Path(stream.name)
    try:
        with stream:
            plistlib.dump(value, stream)
            if repair:
                stream.flush()
                os.fsync(stream.fileno())
        if repair:
            os.replace(temporary, destination)
        else:
            os.link(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    return metadata


async def wifi_pair_host():
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    from pymobiledevice3.remote.tunnel_service import PairableHostInfo, serve_pairable_host

    # The default host ID is derived from the hostname. A fresh ID lets the device
    # start Pair-Setup and protects its existing pairing with this host.
    host = PairableHostInfo(name=WIFI_HOST_NAME, identifier=str(uuid4()).upper())
    await serve_pairable_host(
        host, timeout=WIFI_TIMEOUT, ed25519_private_key=Ed25519PrivateKey.generate(),
        pin_callback=lambda pin: print(f'Enter this code on your device: {pin}', flush=True),
    )


def wifi_pair(root, expected, *, repair=False):
    if expected and not repair:
        try:
            return guest_confirmation('wifi-existing', expected, status_on_failure=22)
        except SetupError as error:
            if error.status != 26:
                raise
    if not sys.stdout.isatty():
        raise SetupError(27)
    if repair:
        guest_confirmation('wifi-repair-check', expected, status_on_failure=26)
    with tempfile.TemporaryDirectory(prefix='.wifi-', dir=root) as tmp:
        # An existing legacy cache takes precedence over XDG in this guest library.
        (Path(tmp) / '.pymobiledevice3').mkdir(mode=0o700)
        binds = (f'{tmp}:{GUEST_WIFI_HOME}',)
        command = guest('env', '-u', 'SUDO_USER', '-u', 'SUDO_UID', '-u', 'SUDO_GID',
                        f'HOME={GUEST_WIFI_HOME}', f'XDG_DATA_HOME={GUEST_WIFI_HOME}',
                        GUEST_PYTHON, GUEST_SETUP, 'wifi-pair-host', '', binds=binds)
        if repair:
            print(f'Repairing Wi-Fi pairing for the device whose UDID ends in {expected[-8:]}.\n'
                  'Enter the PIN shown below on that device. The saved record will be replaced once pairing succeeds.', flush=True)
        print(
            'Wi-Fi pairing requires iOS or iPadOS 27 or later.\n'
            'Enable Developer Mode in Settings > Privacy & Security and restart the device if prompted.\n'
            'Connect it to the same Wi-Fi network as this Android device.\n'
            f'Open Settings > Developer > Paired Macs > Other Devices, tap {WIFI_HOST_NAME}, then Pair.\n'
            f'Waiting up to {WIFI_TIMEOUT} seconds for pairing; enter the PIN shown below on that device.',
            flush=True,
        )
        displayed_pin = False
        with subprocess.Popen(['timeout', '-k', '3', '150', *command],
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, text=True, errors='replace') as proc:
            for line in proc.stdout:
                match = PIN.fullmatch(line.strip())
                if match and not displayed_pin:
                    print('Location Bridge PIN:', match[1], flush=True)
                    displayed_pin = True
            if proc.wait() != 0 or not displayed_pin:
                raise SetupError(26 if displayed_pin else 27)
        step = 'wifi-replace' if repair else 'wifi-import'
        return guest_confirmation(step, expected, status_on_failure=26, binds=binds)


def main(action, expected):
    if expected and not valid_udid(expected):
        raise SetupError(23)
    if action == 'usb-guest':
        from pymobiledevice3.exceptions import PairingDialogResponsePendingError, PasswordRequiredError, UserDeniedPairingError
        try:
            print(json.dumps(asyncio.run(asyncio.wait_for(usb_guest(expected), 70))))
        except (PairingDialogResponsePendingError, PasswordRequiredError, UserDeniedPairingError, TimeoutError):
            raise SetupError(25) from None
        return
    if action in ('wifi-existing', 'wifi-import', 'wifi-repair-check', 'wifi-replace'):
        print(json.dumps(wifi_guest(action, expected)))
        return
    if action == 'wifi-pair-host':
        asyncio.run(wifi_pair_host())
        return

    root = Path.home() / 'location-bridge'
    if action == 'deploy':
        deploy(root)
        return
    if action == 'source-fingerprint':
        fingerprint = hashlib.sha256(bytes.fromhex(source_key(root))).hexdigest()[:12]
        print('LB_SETUP_FINGERPRINT=' + fingerprint)
        return

    if action == 'wifi_repair' and canonical_udid(expected) is None:
        raise SetupError(23)

    from bridge_service import atomic_json

    if run('proot-distro', 'login', '--isolated', 'lb-python', '--', GUEST_PYTHON, '--version',
           timeout=15).returncode:
        raise SetupError(22)
    if action == 'wifi_repair':
        # Repair only the credential. Existing target metadata and defaults already describe this device.
        wifi_pair(root, expected, repair=True)
        return
    config = target_config(root)
    if action == 'usb_pair':
        confirmed = usb_pair(root, expected)
        transport = 'usb'
    elif action == 'wifi_pair':
        confirmed = wifi_pair(root, expected)
        transport = 'wifi'
    else:
        raise SetupError(23)
    identifier = canonical_udid(confirmed['id'])
    if identifier is None:
        raise SetupError(23)
    targets = config.setdefault('targets', [])
    target = next((entry for entry in targets
                   if isinstance(entry, dict) and canonical_udid(entry.get('id')) == identifier), None)
    if target is None:
        target = {}
        targets.append(target)
    target.update(id=identifier, **{transport: True})
    if name := safe_name(confirmed.get('name')):
        target['name'] = name
    if mobile_model(confirmed.get('model')):
        target['model'] = confirmed['model']
    config.setdefault('udid', confirmed['id'])
    atomic_json(root / 'bridge-config.json', config)


if __name__ == '__main__':
    os.umask(0o077)
    try:
        main(*sys.argv[1:])
    except SetupError as exc:
        sys.exit(exc.status)
    except KeyboardInterrupt:
        sys.exit(26)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        sys.exit(22 if sys.argv[1] == 'deploy' else 26)
