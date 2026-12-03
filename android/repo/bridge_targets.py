"""List target metadata from local pairing records without accessing any device."""
import json
import os
from pathlib import Path
import plistlib
import re
import stat
import subprocess
import sys
import unicodedata
from xml.parsers.expat import ExpatError


MODERN_UDID = re.compile(r'([0-9a-fA-F]{8})-?([0-9a-fA-F]{16})')
LEGACY_UDID = re.compile(r'[0-9a-fA-F]{40}')
MOBILE_MODEL = re.compile(r'i(?:Pad|Phone)[0-9]+,[0-9]+')
MAX_RECORD_BYTES = 256 * 1024
MAX_RECORD_FILES = 512


class TargetInventoryError(ValueError):
    """The local records could not be queried."""


def canonical_udid(value):
    if not isinstance(value, str):
        return None
    modern = MODERN_UDID.fullmatch(value)
    if modern:
        return '-'.join(modern.groups()).upper()
    return value.lower() if LEGACY_UDID.fullmatch(value) else None


def mobile_model(value):
    return isinstance(value, str) and len(value) <= 32 and MOBILE_MODEL.fullmatch(value) is not None


def safe_name(value):
    if not isinstance(value, str):
        return ''
    characters = (
        ' ' if ch.isspace() else ch for ch in value[:256]
        if ch.isspace() or not unicodedata.category(ch).startswith('C')
    )
    return ' '.join(''.join(characters).split())[:48].rstrip()


def read_record(path):
    try:
        if not stat.S_ISREG(path.lstat().st_mode):
            return None
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(descriptor, 'rb') as stream:
            if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                return None
            data = stream.read(MAX_RECORD_BYTES + 1)
    except FileNotFoundError:
        return None
    if len(data) > MAX_RECORD_BYTES:
        return None
    try:
        value = plistlib.loads(data)
    except (ValueError, plistlib.InvalidFileException, ExpatError, OverflowError, TypeError, RecursionError):
        return None
    return value if isinstance(value, dict) else None


def remote_key_matches(value):
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

    derived = Ed25519PrivateKey.from_private_bytes(value['private_key']).public_key().public_bytes_raw()
    return derived == value['public_key']


def remote_fields(value):
    return isinstance(value, dict) and all(
        isinstance(value.get(key), bytes) and len(value[key]) == size
        for key, size in (('private_key', 32), ('public_key', 32), ('peer_alt_irk', 16))
    )


def usb_fields(value):
    return isinstance(value, dict) and all(
        isinstance(value.get(key), kind) and value[key]
        for key, kind in (('HostID', str), ('SystemBUID', str), ('HostPrivateKey', bytes),
                          ('HostCertificate', bytes), ('DeviceCertificate', bytes))
    )


def guest_folders():
    from pymobiledevice3.osu.os_utils import get_os_utils

    ops = get_os_utils()
    return ops.get_home_folder_path(), ops.pair_record_path


def pair_records(home, lockdown, *, target_id=None, transport=None):
    """Yield verified record filenames and public metadata in cache preference order."""
    for folder, allow_wifi in ((home, True), (lockdown, False)):
        if transport == 'wifi' and not allow_wifi:
            continue
        try:
            with os.scandir(folder) as entries:
                candidates = []
                for entry in entries:
                    remote = entry.name.startswith('remote_')
                    if not entry.name.endswith('.plist') or (remote and not allow_wifi):
                        continue
                    serial = entry.name[:-6].removeprefix('remote_')
                    identifier = canonical_udid(serial)
                    if identifier is None or (target_id is not None and identifier != target_id):
                        continue
                    if transport is not None and (transport == 'wifi') != remote:
                        continue
                    if entry.is_file(follow_symlinks=False):
                        candidates.append((entry.name, serial, identifier, remote))
                    if len(candidates) > MAX_RECORD_FILES:
                        raise TargetInventoryError('Too many local pairing records')
        except FileNotFoundError:
            continue
        for filename, serial, identifier, remote in sorted(candidates):
            value = read_record(folder / filename)
            if remote:
                if not remote_fields(value):
                    continue
                peer, model = value.get('peer_udid'), value.get('peer_model')
                if (peer is not None or model is not None) and (
                        canonical_udid(peer) != identifier or not mobile_model(model)):
                    continue
                if not remote_key_matches(value):
                    continue
                yield identifier, 'wifi', serial, safe_name(value.get('peer_name')), model or ''
            elif usb_fields(value):
                model = value.get('ProductType')
                if model is not None and not mobile_model(model):
                    continue
                if 'UniqueDeviceID' in value and canonical_udid(value['UniqueDeviceID']) != identifier:
                    continue
                yield identifier, 'usb', serial, safe_name(value.get('DeviceName')), model or ''


def guest_inventory(home, lockdown):
    targets = {}
    for identifier, transport, _, name, model in pair_records(home, lockdown):
        target = targets.setdefault(identifier, dict(id=identifier, usb=False, wifi=False, name='', model=''))
        target[transport] = True
        target['name'] = target['name'] or name
        target['model'] = target['model'] or model
    return [targets[identifier] for identifier in sorted(targets)]


def guest_target_id(identifier, transport):
    """Find the exact cache spelling accepted by the transport library."""
    identifier = canonical_udid(identifier)
    if identifier is None or transport not in ('usb', 'wifi'):
        return None
    return next((serial for _, _, serial, _, _ in
                 pair_records(*guest_folders(), target_id=identifier, transport=transport)), None)


def configured_targets(path):
    try:
        with path.open(encoding='utf-8') as stream:
            config = json.load(stream)
    except FileNotFoundError:
        if path.is_symlink():
            raise TargetInventoryError('Broken local target configuration') from None
        return {}
    except (OSError, ValueError, RecursionError):
        raise TargetInventoryError('Cannot read local target configuration') from None
    if not isinstance(config, dict) or not isinstance(config.get('targets', []), list):
        raise TargetInventoryError('Invalid local target configuration')
    return config


def catalog(root):
    metadata = {
        canonical_udid(target.get('id')): target
        for target in configured_targets(Path(root) / 'bridge-config.json').get('targets', [])
        if isinstance(target, dict)
    }
    module = Path(__file__).resolve()
    command = [
        'proot-distro', 'login', '--isolated', '--bind', f'{module}:/mnt/lb-targets.py',
        'lb-python', '--', '/opt/location-bridge/bin/python', '/mnt/lb-targets.py', '--guest-inventory',
    ]
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, text=True, timeout=8)
        if result.returncode != 0:
            raise TargetInventoryError('Guest target inventory failed')
        saved = json.loads(result.stdout)
    except (OSError, subprocess.SubprocessError, ValueError, RecursionError):
        raise TargetInventoryError('Guest target inventory unavailable') from None
    if not isinstance(saved, list) or len(saved) > MAX_RECORD_FILES * 2:
        raise TargetInventoryError('Invalid guest target inventory')

    targets = []
    for entry in saved:
        if not isinstance(entry, dict) or not (identifier := canonical_udid(entry.get('id'))):
            raise TargetInventoryError('Invalid guest target inventory')
        if type(entry.get('usb')) is not bool or type(entry.get('wifi')) is not bool:
            raise TargetInventoryError('Invalid guest target inventory')
        if not (entry['usb'] or entry['wifi']):
            raise TargetInventoryError('Invalid guest target inventory')
        details = metadata.get(identifier, {})
        base = safe_name(entry.get('name')) or safe_name(details.get('name'))
        if not base:
            base = next((model for model in (entry.get('model'), details.get('model'))
                         if mobile_model(model)), 'iPhone / iPad')
        targets.append(dict(id=identifier, name=base, usb=entry['usb'], wifi=entry['wifi']))
    return targets


if __name__ == '__main__':
    if sys.argv[1:] != ['--guest-inventory']:
        sys.exit(2)
    try:
        print(json.dumps(guest_inventory(*guest_folders())))
    except (OSError, ImportError, ValueError):
        sys.exit(1)
