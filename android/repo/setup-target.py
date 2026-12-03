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
import subprocess
import sys
import tempfile
import time

BUNDLE = Path(__file__).resolve().parent
GUEST_SETUP = '/mnt/lb-setup/setup-target.py'
GUEST_PYTHON = '/opt/location-bridge/bin/python'
GUEST_MUX = '/mnt/lb-usbmuxd'
FILES = (
    'bridge-launch.sh', 'bridge-usb-daemon.sh', 'bridge_discovery.py', 'bridge_external.py',
    'bridge_fusion.py', 'bridge_service.py', 'bridge_status.py', 'bridge_usb.py',
    'bridge_worker.py', 'configure-app-launch.py', 'configure-source.sh', 'external_location.py',
)
UDID = re.compile(r'[A-Za-z0-9-]{1,128}')
MODEL = re.compile(r'i(?:Pad|Phone)[0-9]+,[0-9]+')
PIN = re.compile(r'Enter this code on your device: ([0-9]{6})')


class SetupError(Exception):
    def __init__(self, status):
        self.status = status


def target_config(root):
    path = root / 'bridge-config.json'
    try:
        value = json.loads(path.read_text(encoding='utf-8'))
        if not isinstance(value, dict) or not valid_udid(value.get('udid')):
            raise ValueError('Invalid target configuration')
        return value
    except FileNotFoundError:
        if path.is_symlink():
            raise SetupError(23) from None
        return {}
    except (OSError, ValueError):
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
    left, right = left.lower(), right.lower()
    # Some usbmuxd versions omit the dash in <ChipID>-<ECID>.
    modern = r'[0-9a-f]{8}-?[0-9a-f]{16}'
    if re.fullmatch(modern, left) and re.fullmatch(modern, right):
        return left.replace('-', '') == right.replace('-', '')
    return left == right


def mobile_model(value):
    return isinstance(value, str) and MODEL.fullmatch(value) is not None


def guest(*command, binds=()):
    return ['proot-distro', 'login', '--isolated', '--bind', f'{BUNDLE}:/mnt/lb-setup',
            *(part for bind in binds for part in ('--bind', bind)), 'lb-python', '--', *command]


def run(*command, timeout, capture=False):
    return subprocess.run(command, timeout=timeout, stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                          stdout=subprocess.PIPE if capture else subprocess.DEVNULL, text=True)


def guest_udid(step, udid, *, status_on_failure, binds=(), variables=()):
    result = run(*guest('env', *variables, GUEST_PYTHON, GUEST_SETUP, step, udid, binds=binds),
                 timeout=80, capture=True)
    if result.returncode:
        if result.returncode in {22, 23, 24, 25, 26, 27}:
            raise SetupError(result.returncode)
        raise SetupError(status_on_failure)
    confirmed = result.stdout.strip()
    if not valid_udid(confirmed) or (udid and not same_udid(confirmed, udid)):
        raise SetupError(23)
    return confirmed


def only_usb_path():
    try:
        result = run('termux-usb', '-l', timeout=15, capture=True)
        devices = json.loads(result.stdout)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        raise SetupError(24) from None
    if (result.returncode or not isinstance(devices, list) or len(devices) != 1
            or not isinstance(devices[0], str) or not re.fullmatch(r'/dev/bus/usb/[0-9]+/[0-9]+', devices[0])):
        raise SetupError(24)
    return devices[0]


def usb_pair(root, expected):
    device = only_usb_path()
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
                return guest_udid('usb-guest', expected, status_on_failure=24, binds=(f'{sock}:{GUEST_MUX}',),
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
    if not valid_udid(serial) or (expected and not same_udid(serial, expected)):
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
        return client.udid


def valid_remote_record(path, expected, *, require_peer):
    if path.is_symlink():
        return False
    try:
        value = plistlib.loads(path.read_bytes())
    except (OSError, ValueError, plistlib.InvalidFileException, OverflowError, TypeError):
        return False
    if not isinstance(value, dict):
        return False
    for key, size in (('private_key', 32), ('public_key', 32), ('peer_alt_irk', 16)):
        if not isinstance(value.get(key), bytes) or len(value[key]) != size:
            return False
    peer = value.get('peer_udid')
    model = value.get('peer_model')
    if require_peer or peer is not None or model is not None:
        return same_udid(peer, expected) and mobile_model(model)
    # Older records are keyed by the library-authenticated remote identifier.
    return path.suffix == '.plist' and same_udid(path.stem.removeprefix('remote_'), expected)


def matching_record(records, expected, *, require_peer):
    from pymobiledevice3.remote.tunnel_service import Ed25519PrivateKey

    matches = [path for path in records.glob('remote_*.plist')
               if same_udid(path.stem.removeprefix('remote_'), expected)]
    if len(matches) != 1 or not valid_remote_record(matches[0], expected, require_peer=require_peer):
        return None
    value = plistlib.loads(matches[0].read_bytes())
    derived = Ed25519PrivateKey.from_private_bytes(value['private_key']).public_key().public_bytes_raw()
    return matches[0] if derived == value['public_key'] else None


def wifi_guest(step, expected):
    from pymobiledevice3.common import get_home_folder

    records = get_home_folder()
    existing = matching_record(records, expected, require_peer=False)
    if existing:
        return existing.stem.removeprefix('remote_')
    if step == 'wifi-existing':
        raise SetupError(26)
    staged_records = Path('/mnt/lb-pair/.pymobiledevice3')
    verified = matching_record(staged_records, expected, require_peer=True)
    if verified is None:
        has_records = any(staged_records.glob('remote_*.plist'))
        raise SetupError(23 if has_records else 26)
    target = records / verified.name
    if any(same_udid(path.stem.removeprefix('remote_'), expected) for path in records.glob('remote_*.plist')):
        # A damaged or outdated existing credential is left intact for manual recovery.
        raise SetupError(26)
    with tempfile.NamedTemporaryFile(dir=records, prefix='.setup-', delete=False) as stream:
        temporary = Path(stream.name)
    try:
        shutil.copyfile(verified, temporary)
        os.link(temporary, target)
    finally:
        temporary.unlink(missing_ok=True)
    return verified.stem.removeprefix('remote_')


def wifi_pair(root, expected):
    if not expected:
        raise SetupError(23)
    try:
        return guest_udid('wifi-existing', expected, status_on_failure=22)
    except SetupError as error:
        if error.status != 26:
            raise
    if not sys.stdout.isatty():
        raise SetupError(27)
    with tempfile.TemporaryDirectory(prefix='.wifi-', dir=root) as tmp:
        binds = (f'{tmp}:/mnt/lb-pair',)
        command = guest('env', 'HOME=/mnt/lb-pair', 'PYTHONUNBUFFERED=1', 'NO_COLOR=1', 'TERM=dumb',
                        '/opt/location-bridge/bin/pymobiledevice3', 'remote', 'pair-host',
                        '--name', 'Location Bridge', '--timeout', '120', binds=binds)
        displayed_pin = False
        with subprocess.Popen(['timeout', '-k', '3', '150', *command],
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, text=True, errors='replace') as proc:
            for line in proc.stdout:
                match = PIN.fullmatch(line.strip())
                if match and not displayed_pin:
                    print('Location Bridge PIN:', match[1], flush=True)
                    displayed_pin = True
            if proc.wait() != 0:
                raise SetupError(26 if displayed_pin else 27)
        return guest_udid('wifi-import', expected, status_on_failure=26, binds=binds)


def main(action, expected):
    if expected and not valid_udid(expected):
        raise SetupError(23)
    if action == 'usb-guest':
        from pymobiledevice3.exceptions import PairingDialogResponsePendingError, PasswordRequiredError, UserDeniedPairingError
        try:
            print(asyncio.run(asyncio.wait_for(usb_guest(expected), 70)))
        except (PairingDialogResponsePendingError, PasswordRequiredError, UserDeniedPairingError, TimeoutError):
            raise SetupError(25) from None
        return
    if action in ('wifi-existing', 'wifi-import'):
        print(wifi_guest(action, expected))
        return

    root = Path.home() / 'location-bridge'
    if action == 'deploy':
        deploy(root)
        return
    if action == 'source-fingerprint':
        fingerprint = hashlib.sha256(bytes.fromhex(source_key(root))).hexdigest()[:12]
        print('LB_SETUP_FINGERPRINT=' + fingerprint)
        return

    from bridge_service import atomic_json

    if run('proot-distro', 'login', '--isolated', 'lb-python', '--', GUEST_PYTHON, '--version',
           timeout=15).returncode:
        raise SetupError(22)
    config = target_config(root)
    chosen = expected or config.get('udid', '')
    if action == 'usb_pair':
        confirmed = usb_pair(root, chosen)
    elif action == 'wifi_pair':
        confirmed = wifi_pair(root, chosen)
    else:
        raise SetupError(23)
    if config.get('udid') != confirmed:
        atomic_json(root / 'bridge-config.json', dict(config, udid=confirmed))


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
