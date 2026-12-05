import asyncio
from contextlib import redirect_stdout
import errno
import fcntl
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import plistlib
import pty
import select
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, MagicMock, patch

REPO = Path(__file__).resolve().parents[1] / 'android' / 'repo'
sys.path.insert(0, str(REPO))
FILES = (
    'bridge-launch.sh', 'bridge-usb-daemon.sh', 'bridge_discovery.py', 'bridge_external.py',
    'bridge_fusion.py', 'bridge_group.py', 'bridge_service.py', 'bridge_status.py', 'bridge_targets.py', 'bridge_usb.py',
    'bridge_worker.py', 'configure-app-launch.py', 'configure-source.sh',
    'external_location.py', 'list-targets.py', 'migrate-target.py',
)

COMMAND = """\
import json, os
from pathlib import Path
import sys

command = Path(sys.argv[0]).name
args = sys.argv[1:]
with open(os.environ['SETUP_TEST_COMMANDS'], 'a') as out:
    out.write(json.dumps([command, *args] if command != 'am' else [command]) + '\\n')
if command == 'dpkg':
    print(os.environ.get('SETUP_TEST_ARCH', 'aarch64'))
elif command == 'dpkg-query':
    sys.exit(1)
elif command == 'apt-get':
    sys.exit(int(os.environ.get('SETUP_TEST_APT_EXIT', 0)))
elif command == 'proot-distro':
    if args == ['list', '--quiet']:
        print(os.environ.get('SETUP_TEST_EXISTING_GUEST', ''))
    elif 'venv' in args and os.environ.get('SETUP_TEST_FAIL_VENV'):
        sys.exit(1)
elif command == 'termux-usb':
    if args == ['-l']:
        print(os.environ.get('SETUP_TEST_USB_DEVICES', '[]'))
    else:
        sys.exit(1)
"""


class SetupEnvironmentTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base = Path(tmp.name)
        self.home = base / 'home'
        self.home.mkdir()
        self.bridge = self.home / 'location-bridge'
        self.bridge.mkdir()
        self.stage = self.bridge / 'stage'
        self.stage.mkdir()
        self.outside = base / 'outside'
        self.outside.mkdir()
        self.commands = base / 'commands'
        self.commands.touch()
        for name in (*FILES, 'setup-environment.sh', 'setup-target.py', 'setup-target-usb.sh'):
            source = REPO / name
            if source.is_file():
                shutil.copyfile(source, self.stage / name)
        shutil.copyfile(REPO / 'wheels' / 'requirements.txt', self.stage / 'requirements.txt')

        tools = base / 'bin'
        tools.mkdir()
        for name in ('apt-get', 'dpkg', 'dpkg-query', 'proot-distro', 'am', 'termux-usb'):
            tool = tools / name
            tool.write_text('#!' + sys.executable + '\n' + COMMAND)
            tool.chmod(0o700)
        flock = tools / 'flock'
        flock.write_text('#!' + sys.executable + '\n'
                         'import fcntl, sys\n'
                         'try: fcntl.flock(int(sys.argv[-1]), fcntl.LOCK_EX | fcntl.LOCK_NB)\n'
                         'except BlockingIOError: sys.exit(1)\n')
        flock.chmod(0o700)
        (tools / 'python').symlink_to(sys.executable)
        self.env = dict(os.environ, HOME=str(self.home), PATH=f"{tools}:{os.environ['PATH']}",
                        SETUP_TEST_COMMANDS=str(self.commands))

    def invoke(self, action='install', udid='', **environment):
        return subprocess.run(
            ['bash', str(self.stage / 'setup-environment.sh'), action, udid],
            cwd=self.outside, env=dict(self.env, **environment), text=True,
            capture_output=True, timeout=12,
        )

    def logged(self):
        return [json.loads(line) for line in self.commands.read_text().splitlines()]

    def test_install_can_run_twice_without_overwriting_key_or_target(self):
        target = self.bridge / 'bridge-config.json'
        target.write_text('{"udid":"old-target", "options":{"custom":true}}')
        original_target = target.read_bytes()
        fake_key = '12' * 32
        key_path = self.bridge / 'source-config.json'
        key_path.write_text(json.dumps({'package': 'org.locationbridge.source', 'helper_key': fake_key}))
        original_key = key_path.read_bytes()
        old_log = self.bridge / 'service' / 'existing-log'
        old_log.parent.mkdir()
        old_log.write_text('original')
        for _ in range(2):
            result = self.invoke(udid='another-device')
            self.assertEqual(result.returncode, 0, result.stderr)
            fingerprint = hashlib.sha256(bytes.fromhex(fake_key)).hexdigest()[:12]
            self.assertEqual(result.stdout, 'LB_SETUP_FINGERPRINT=' + fingerprint + '\n')
            self.assertEqual(result.stderr, '')
            self.assertEqual(target.read_bytes(), original_target)
            self.assertEqual(key_path.read_bytes(), original_key)
            self.assertEqual(old_log.read_text(), 'original')
        self.assertTrue((self.bridge / 'bridge-launch.sh').stat().st_mode & 0o100)
        self.assertTrue(any('docker.io/library/python@sha256:aed314f1f0c7e988b7aee5d889414ec977430bad37770966c52aff5366a13a06'
                            in call for call in self.logged()))
        self.assertTrue(any('--require-hashes' in call and '--only-binary=:all:' in call
                            for call in self.logged()))

    def test_install_migrates_legacy_target_before_deployment(self):
        old_service = self.bridge / 'bridge_service.py'
        old_service.write_text('TARGET = "old-target"\n')
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads((self.bridge / 'bridge-config.json').read_text()), {'udid': 'old-target'})
        self.assertTrue((self.bridge / 'source-config.json').is_file())
        self.assertNotEqual(old_service.read_text(), 'TARGET = "old-target"\n')

    def test_service_lock_prevents_running_bridge_changes(self):
        lock = self.bridge / 'service' / 'service.lock'
        lock.parent.mkdir()
        with lock.open('w') as descriptor:
            fcntl.flock(descriptor, fcntl.LOCK_EX)
            result = self.invoke()
        self.assertEqual(result.returncode, 20)
        self.assertEqual(self.logged(), [['dpkg', '--print-architecture']])
        self.assertFalse((self.bridge / 'bridge_service.py').exists())

    def test_incompatible_architecture_returns_28_before_installing(self):
        result = self.invoke(SETUP_TEST_ARCH='arm')
        self.assertEqual(result.returncode, 28)
        self.assertEqual(self.logged(), [['dpkg', '--print-architecture']])

    def test_malformed_target_returns_23_before_running_commands(self):
        result = self.invoke(udid='../../not-a-target')
        self.assertEqual(result.returncode, 23)
        self.assertEqual(self.logged(), [])

    def test_missing_unique_usb_device_does_not_set_target(self):
        result = self.invoke('usb_pair', SETUP_TEST_USB_DEVICES='["/dev/bus/usb/1/1", "/dev/bus/usb/1/2"]')
        self.assertEqual(result.returncode, 24)
        self.assertFalse((self.bridge / 'bridge-config.json').exists())
        self.assertEqual(result.stdout, '')

    def test_wifi_without_udid_still_requires_a_foreground_terminal(self):
        result = self.invoke('wifi_pair')
        self.assertEqual(result.returncode, 27)
        self.assertFalse(any('wifi-pair-host' in call for call in self.logged()))
        self.assertEqual(result.stdout, '')

    def test_wifi_repair_requires_a_specific_device_before_running_commands(self):
        for target in ('', 'not-a-device'):
            self.assertEqual(self.invoke('wifi_repair', target).returncode, 23)
        self.assertEqual(self.logged(), [])

    def test_wifi_repair_routes_through_setup_and_requires_a_foreground_terminal(self):
        self.assertEqual(self.invoke('wifi_repair', '00112233-0123456789ABCDEF').returncode, 27)
        self.assertFalse(any('wifi-pair-host' in call for call in self.logged()))

    def test_install_reports_package_failure_without_deploying(self):
        result = self.invoke(SETUP_TEST_APT_EXIT='100')
        self.assertEqual(result.returncode, 21)
        self.assertFalse((self.bridge / 'bridge_service.py').exists())
        self.assertEqual(result.stdout, '')
        self.assertEqual(result.stderr, '')

    def test_install_preserves_a_corrupt_source_credential_for_recovery(self):
        key = self.bridge / 'source-config.json'
        key.write_text('{"helper_key":"old-invalid-value"}')
        result = self.invoke()
        self.assertEqual(result.returncode, 26)
        self.assertEqual(key.read_text(), '{"helper_key":"old-invalid-value"}')
        self.assertFalse(any(call == ['am'] for call in self.logged()))

    def test_foreground_install_displays_fingerprint_and_structured_result(self):
        master, terminal = pty.openpty()
        try:
            with subprocess.Popen(
                ['bash', str(self.stage / 'setup-environment.sh'), 'install', ''],
                cwd=self.outside, env=self.env, stdout=terminal, stderr=terminal,
            ) as command:
                os.close(terminal)
                terminal = None
                chunks = []
                while select.select([master], [], [], 12)[0]:
                    try:
                        data = os.read(master, 8192)
                    except OSError as exc:
                        if exc.errno != errno.EIO:
                            raise
                        break
                    if not data:
                        break
                    chunks.append(data)
                self.assertEqual(command.wait(timeout=12), 0)
            transcript = b''.join(chunks).decode()
        finally:
            os.close(master)
            if terminal is not None:
                os.close(terminal)
        self.assertIn('Preparing the Linux runtime', transcript)
        fingerprint = transcript.split('LB_SETUP_FINGERPRINT=')[1][:12]
        self.assertRegex(fingerprint, r'^[0-9a-f]{12}$')
        self.assertIn('Termux 配对指纹：' + fingerprint, transcript)

    def test_install_can_retry_after_runtime_failure(self):
        result = self.invoke(SETUP_TEST_FAIL_VENV='1')
        self.assertEqual(result.returncode, 22)
        self.assertFalse((self.bridge / 'bridge_service.py').exists())
        result = self.invoke(SETUP_TEST_EXISTING_GUEST='lb-python')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.bridge / 'bridge_service.py').exists())


class RemotePairingTests(unittest.TestCase):
    def load_target(self):
        original = REPO / 'setup-target.py'
        self.assertTrue(original.is_file(), 'Termux target pairing script is missing')
        spec = importlib.util.spec_from_file_location('setup_target', original)
        setup_target = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(setup_target)
        return setup_target

    def write_remote_record(self, folder, udid, **changes):
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

        key = Ed25519PrivateKey.generate()
        data = {
            'private_key': key.private_bytes_raw(), 'public_key': key.public_key().public_bytes_raw(),
            'peer_alt_irk': b'3' * 16, 'host_alt_irk': b'4' * 16,
            'host_identifier': '256D8FB1-C3AE-4B48-89A4-BEF5691D9765',
            'remote_unlock_host_key': '',
            'peer_udid': udid, 'peer_model': 'iPad16,4', 'peer_name': 'Navigation iPad',
        }
        data.update(changes)
        path = folder / f'remote_{udid}.plist'
        path.write_bytes(plistlib.dumps(data))
        return path

    def import_wifi_record(self, setup_target, records, staged, expected='', *, step='wifi-import'):
        modules = {'pymobiledevice3.common': SimpleNamespace(get_home_folder=lambda: records)}
        def guest_path(path):
            return staged if path == '/mnt/lb-pair/.pymobiledevice3' else Path(path)

        with patch.dict(sys.modules, modules), patch.object(setup_target, 'Path', side_effect=guest_path):
            return setup_target.wifi_guest(step, expected)

    def test_pair_host_record_requires_exact_identity_and_mobile_model(self):
        setup_target = self.load_target()
        with tempfile.TemporaryDirectory() as temp:
            record = Path(temp) / 'remote_device-123.plist'
            data = {'private_key': b'1' * 32, 'public_key': b'2' * 32, 'peer_alt_irk': b'3' * 16,
                    'peer_udid': 'device-123', 'peer_model': 'iPhone18,1'}
            record.write_bytes(plistlib.dumps(data))
            self.assertIsNotNone(setup_target.remote_record(record, 'device-123', require_peer=True))
            self.assertTrue(setup_target.same_udid('00112233-0123456789ABCDEF', '001122330123456789abcdef'))
            self.assertFalse(setup_target.same_udid('device-123', 'device123'))
            for invalid in (
                dict(data, peer_udid='other-target'),
                dict(data, peer_model='AppleTV16,1'),
                dict(data, peer_alt_irk=b''),
                dict(data, private_key=b''),
            ):
                record.write_bytes(plistlib.dumps(invalid))
                self.assertIsNone(setup_target.remote_record(record, 'device-123', require_peer=True))

    def test_usb_pair_checks_host_role_only_when_usb_list_is_empty(self):
        module = self.load_target()
        path = '/dev/bus/usb/001/002'
        root = Path('setup-test')
        for initial, role, candidates, expected in [
            ([path], None, [], path),
            ([], 'host', [path], path),
            ([], 'adb_active', [], None),
            ([], 'permission_required', [], None),
            ([], 'host', [path, '/dev/bus/usb/001/003'], None),
            ([path, '/dev/bus/usb/001/003'], None, [], None),
        ]:
            with self.subTest(initial=initial, role=role, candidates=candidates):
                reply = SimpleNamespace(returncode=0, stdout=json.dumps(initial))
                probe = AsyncMock(return_value={'result': role, 'devices': candidates})
                with patch.object(module, 'run', return_value=reply), patch.object(module, 'source_key', return_value='key'), patch('bridge_usb.request', probe):
                    if expected is None:
                        with self.assertRaises(module.SetupError) as error:
                            module.only_usb_path(root)
                        self.assertEqual(error.exception.status, 24)
                    else:
                        self.assertEqual(module.only_usb_path(root), expected)
                    if not initial:
                        probe.assert_awaited_once_with('key', operation='auto')
                    else:
                        probe.assert_not_awaited()

    def test_usb_pair_checks_the_actual_device_and_durable_lockdown_record(self):
        setup_target = self.load_target()
        udid = '00112233-0123456789ABCDEF'
        devices = [
            SimpleNamespace(connection_type='USB', serial=udid.replace('-', '')),
            SimpleNamespace(connection_type='Network', serial='network-device'),
        ]
        client = MagicMock()
        client.__aenter__.return_value = client
        client.all_values = {'ProductType': 'iPad16,4', 'DeviceName': 'Navigation iPad'}
        client.udid = udid
        client.paired = False
        client.pair = AsyncMock()
        client.validate_pairing = AsyncMock(return_value=True)
        client.host_id = 'test-host'
        open_device = AsyncMock(return_value=client)
        lookup_record = AsyncMock(return_value={'HostPrivateKey': b'test', 'HostID': 'test-host'})
        modules = {
            'pymobiledevice3': SimpleNamespace(usbmux=SimpleNamespace(list_devices=AsyncMock(return_value=devices))),
            'pymobiledevice3.lockdown': SimpleNamespace(create_using_usbmux=open_device),
            'pymobiledevice3.pair_records': SimpleNamespace(get_preferred_pair_record=lookup_record),
        }
        with patch.dict(sys.modules, modules):
            with self.assertRaises(setup_target.SetupError) as wrong_target:
                asyncio.run(setup_target.usb_guest('unrelated-target'))
            self.assertEqual(wrong_target.exception.status, 23)
            open_device.assert_not_awaited()
            client.pair.assert_not_awaited()

            with self.assertRaises(setup_target.SetupError) as no_record:
                lookup_record.return_value = None
                asyncio.run(setup_target.usb_guest(udid.lower()))
            self.assertEqual(no_record.exception.status, 26)

            lookup_record.return_value = {'HostPrivateKey': b'test', 'HostID': 'test-host'}
            self.assertEqual(asyncio.run(setup_target.usb_guest(udid.lower())), {
                'id': udid, 'name': 'Navigation iPad', 'model': 'iPad16,4',
            })

    def test_usb_pair_with_empty_input_keeps_default_and_adds_second_target(self):
        setup_target = self.load_target()
        old = '00112233-0123456789ABCDEF'
        new = 'aabbccddfedcba9876543210'
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            bridge = home / 'location-bridge'
            bridge.mkdir()
            source = bridge / 'source-config.json'
            source.write_text('existing credential')
            config = bridge / 'bridge-config.json'
            config.write_text(json.dumps({'udid': old, 'custom': True,
                                          'targets': [{'id': old, 'name': 'Old iPad', 'wifi': True}]}))
            def checked_pair(root, expected):
                self.assertEqual(root, bridge)
                self.assertEqual(expected, '')
                return {'id': new, 'name': 'New iPad', 'model': 'iPad16,4'}

            with patch.object(Path, 'home', return_value=home), \
                    patch.object(setup_target, 'run', return_value=SimpleNamespace(returncode=0)), \
                    patch.object(setup_target, 'usb_pair', side_effect=checked_pair):
                setup_target.main('usb_pair', '')

            self.assertEqual(source.read_text(), 'existing credential')
            self.assertEqual(json.loads(config.read_text()), {
                'udid': old, 'custom': True,
                'targets': [{'id': old, 'name': 'Old iPad', 'wifi': True},
                            {'id': 'AABBCCDD-FEDCBA9876543210', 'name': 'New iPad',
                             'model': 'iPad16,4', 'usb': True}],
            })

    def test_wifi_pair_with_empty_input_preserves_default_and_adds_second_target(self):
        setup_target = self.load_target()
        old = '00112233-0123456789ABCDEF'
        new = 'aabbccddfedcba9876543210'
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            bridge = home / 'location-bridge'
            bridge.mkdir()
            config = bridge / 'bridge-config.json'
            config.write_text(json.dumps({'udid': old, 'custom': True,
                                          'targets': [{'id': old, 'name': 'Old iPad', 'wifi': True}]}))

            def pair_for_input(root, expected):
                if expected == old:
                    return {'id': old, 'name': 'Old iPad', 'model': 'iPad14,1'}
                return {'id': new, 'name': 'New iPad', 'model': 'iPad16,4'}

            with patch.object(Path, 'home', return_value=home), \
                    patch.object(setup_target, 'run', return_value=SimpleNamespace(returncode=0)), \
                    patch.object(setup_target, 'wifi_pair', side_effect=pair_for_input):
                setup_target.main('wifi_pair', '')

            self.assertEqual(json.loads(config.read_text()), {
                'udid': old, 'custom': True,
                'targets': [{'id': old, 'name': 'Old iPad', 'wifi': True},
                            {'id': 'AABBCCDD-FEDCBA9876543210', 'name': 'New iPad',
                             'model': 'iPad16,4', 'wifi': True}],
            })

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_import_uses_only_the_new_credential_and_preserves_the_old_one(self):
        setup_target = self.load_target()
        with tempfile.TemporaryDirectory() as tmp:
            records = Path(tmp) / 'real'
            staged = Path(tmp) / 'staged'
            records.mkdir()
            staged.mkdir()
            old = self.write_remote_record(records, '00112233-0123456789ABCDEF')
            new = self.write_remote_record(staged, 'aabbccdd-fedcba9876543210', peer_model='iPhone18,1')
            original = old.read_bytes()

            self.assertEqual(self.import_wifi_record(setup_target, records, staged), {
                'id': 'aabbccdd-fedcba9876543210', 'name': 'Navigation iPad', 'model': 'iPhone18,1',
            })
            self.assertEqual(old.read_bytes(), original)
            self.assertEqual((records / new.name).read_bytes(), new.read_bytes())
            self.assertEqual((records / new.name).stat().st_mode & 0o777, 0o600)
            self.assertEqual({path.name for path in records.iterdir()}, {old.name, new.name})

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_import_fails_closed_on_ambiguous_or_invalid_credentials(self):
        setup_target = self.load_target()
        first = '00112233-0123456789ABCDEF'
        second = 'AABBCCDD-FEDCBA9876543210'
        for label, expected, entries, status in (
            ('no record', first, [], 26),
            ('more than one candidate', first, [(first, {}), (second, {})], 23),
            ('different requested device', first, [(second, {})], 23),
            ('filename and peer disagree', '', [(first, {'peer_udid': second})], 23),
            ('wrong device type', '', [(first, {'peer_model': 'AppleTV16,1'})], 23),
            ('mismatched Ed25519 key', '', [(first, {'public_key': b'1' * 32})], 23),
            ('missing usable host identifier', '', [(first, {'host_identifier': ''})], 23),
            ('missing host identity key', '', [(first, {'host_alt_irk': b''})], 23),
        ):
            with self.subTest(case=label), tempfile.TemporaryDirectory() as tmp:
                records = Path(tmp) / 'real'
                staged = Path(tmp) / 'staged'
                records.mkdir()
                staged.mkdir()
                for udid, changes in entries:
                    self.write_remote_record(staged, udid, **changes)
                with self.assertRaises(setup_target.SetupError) as error:
                    self.import_wifi_record(setup_target, records, staged, expected)
                self.assertEqual(error.exception.status, status)
                self.assertEqual(list(records.iterdir()), [])

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_import_rejects_a_different_credential_for_existing_device(self):
        setup_target = self.load_target()
        with tempfile.TemporaryDirectory() as tmp:
            records = Path(tmp) / 'real'
            staged = Path(tmp) / 'staged'
            records.mkdir()
            staged.mkdir()
            old = self.write_remote_record(records, '00112233-0123456789ABCDEF')
            self.write_remote_record(staged, '001122330123456789abcdef')
            original = old.read_bytes()

            with self.assertRaises(setup_target.SetupError) as error:
                self.import_wifi_record(setup_target, records, staged, '00112233-0123456789ABCDEF')
            self.assertEqual(error.exception.status, 29)
            self.assertEqual(list(records.iterdir()), [old])
            self.assertEqual(old.read_bytes(), original)

            old.write_bytes(b'invalid plist')
            with self.assertRaises(setup_target.SetupError) as damaged:
                self.import_wifi_record(setup_target, records, staged)
            self.assertEqual(damaged.exception.status, 26)
            self.assertEqual(list(records.iterdir()), [old])
            self.assertEqual(old.read_bytes(), b'invalid plist')

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_repair_atomically_replaces_only_the_requested_record(self):
        setup_target = self.load_target()
        wanted = '00112233-0123456789ABCDEF'
        with tempfile.TemporaryDirectory() as tmp:
            records = Path(tmp) / 'real'
            staged = Path(tmp) / 'staged'
            records.mkdir()
            staged.mkdir()
            old = self.write_remote_record(records, wanted)
            other = self.write_remote_record(records, 'AABBCCDD-FEDCBA9876543210')
            replacement = self.write_remote_record(staged, '001122330123456789abcdef', peer_name='Fresh iPad')
            originals = {path: path.read_bytes() for path in (old, other)}

            def unavailable_replace(source, destination):
                self.assertEqual(destination, old)
                self.assertEqual(old.read_bytes(), originals[old])
                self.assertEqual(Path(source).read_bytes(), replacement.read_bytes())
                raise OSError('filesystem error')

            with patch.object(setup_target.os, 'replace', side_effect=unavailable_replace):
                with self.assertRaises(OSError):
                    self.import_wifi_record(setup_target, records, staged, wanted, step='wifi-replace')
            self.assertEqual({path: path.read_bytes() for path in records.iterdir()}, originals)

            confirmed = self.import_wifi_record(setup_target, records, staged, wanted, step='wifi-replace')
            self.assertEqual(confirmed['name'], 'Fresh iPad')
            self.assertEqual(old.read_bytes(), replacement.read_bytes())
            self.assertEqual(other.read_bytes(), originals[other])
            self.assertEqual(old.stat().st_mode & 0o777, 0o600)
            self.assertEqual(set(records.iterdir()), {old, other})

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_repair_rejects_wrong_peer_invalid_pairing_and_missing_or_ambiguous_old_record(self):
        setup_target = self.load_target()
        wanted = '00112233-0123456789ABCDEF'
        other = 'AABBCCDD-FEDCBA9876543210'
        for label, old_ids, staged_id, changes, status in (
            ('wrong device', [wanted], other, {}, 23),
            ('invalid host identity', [wanted], wanted, {'host_alt_irk': b''}, 23),
            ('missing original', [other], wanted, {}, 30),
            ('duplicate original', [wanted, wanted.replace('-', '').lower()], wanted, {}, 30),
        ):
            with self.subTest(label=label), tempfile.TemporaryDirectory() as tmp:
                records = Path(tmp) / 'real'
                staged = Path(tmp) / 'staged'
                records.mkdir()
                staged.mkdir()
                for udid in old_ids:
                    self.write_remote_record(records, udid)
                originals = {path: path.read_bytes() for path in records.iterdir()}
                self.write_remote_record(staged, staged_id, **changes)
                with self.assertRaises(setup_target.SetupError) as error:
                    self.import_wifi_record(setup_target, records, staged, wanted, step='wifi-replace')
                self.assertEqual(error.exception.status, status)
                self.assertEqual({path: path.read_bytes() for path in records.iterdir()}, originals)

    def test_wifi_repair_preserves_config_and_imports_only_after_successful_pin_pairing(self):
        setup_target = self.load_target()
        udid = '00112233-0123456789ABCDEF'
        terminal = io.StringIO()
        terminal.isatty = lambda: True
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            bridge = home / 'location-bridge'
            bridge.mkdir()
            config = bridge / 'bridge-config.json'
            original = json.dumps({'udid': udid, 'custom': True, 'targets': [
                {'id': udid, 'name': 'Original iPad', 'model': 'iPad16,4', 'wifi': True, 'usb': True},
            ]}).encode()
            config.write_bytes(original)
            for label, host_exit, output, expected_steps, error_code in (
                ('host error after PIN', 1, 'Enter this code on your device: 123456\n', ['wifi-repair-check'], 26),
                ('no PIN', 0, '', ['wifi-repair-check'], 27),
                ('fresh handshake', 0, 'Enter this code on your device: 123456\n', ['wifi-repair-check', 'wifi-replace'], None),
            ):
                with self.subTest(label=label):
                    process = MagicMock()
                    process.__enter__.return_value = process
                    process.wait.return_value = host_exit
                    process.stdout = io.StringIO(output)
                    with patch.object(Path, 'home', return_value=home), redirect_stdout(terminal), \
                            patch.object(setup_target, 'run', return_value=SimpleNamespace(returncode=0)), \
                            patch.object(setup_target.subprocess, 'Popen', return_value=process), \
                            patch.object(setup_target, 'guest_confirmation', return_value={
                                'id': udid, 'name': 'New iPad', 'model': 'iPad16,4',
                            }) as verify:
                        if error_code:
                            with self.assertRaises(setup_target.SetupError) as failure:
                                setup_target.main('wifi_repair', udid)
                            self.assertEqual(failure.exception.status, error_code)
                        else:
                            setup_target.main('wifi_repair', udid)
                    self.assertEqual([call.args for call in verify.call_args_list],
                                     [(step, udid) for step in expected_steps])
                    self.assertEqual(config.read_bytes(), original)

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_explicit_target_reuses_a_verified_existing_record(self):
        setup_target = self.load_target()
        udid = '00112233-0123456789ABCDEF'
        with tempfile.TemporaryDirectory() as tmp:
            records = Path(tmp)
            self.write_remote_record(records, udid)
            modules = {'pymobiledevice3.common': SimpleNamespace(get_home_folder=lambda: records)}

            def confirm(step, expected, *, status_on_failure):
                return setup_target.wifi_guest(step, expected)

            with patch.dict(sys.modules, modules), patch.object(setup_target, 'guest_confirmation', side_effect=confirm), \
                    patch.object(setup_target.subprocess, 'Popen', side_effect=AssertionError('Unexpected new pairing')):
                self.assertEqual(setup_target.wifi_pair(records, udid.lower()), {
                    'id': udid, 'name': 'Navigation iPad', 'model': 'iPad16,4',
                })

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_wifi_pair_host_uses_a_fresh_identifier_for_each_attempt(self):
        setup_target = self.load_target()
        host_ids = []

        async def serve_host(host, *, pin_callback, ed25519_private_key, timeout):
            self.assertEqual(host.name, 'Location Bridge')
            self.assertEqual(timeout, 120)
            self.assertEqual(len(ed25519_private_key.private_bytes_raw()), 32)
            host_ids.append(host.identifier)
            pin_callback('123456')

        modules = {'pymobiledevice3.remote.tunnel_service': SimpleNamespace(
            PairableHostInfo=SimpleNamespace, serve_pairable_host=serve_host)}
        stream = io.StringIO()
        with patch.dict(sys.modules, modules), redirect_stdout(stream):
            setup_target.main('wifi-pair-host', '')
            setup_target.main('wifi-pair-host', '')
        self.assertEqual(len(set(host_ids)), 2)
        self.assertEqual(stream.getvalue().splitlines(), ['Enter this code on your device: 123456'] * 2)

    def test_wifi_shows_only_progress_and_one_pin_then_imports_the_attempt(self):
        setup_target = self.load_target()
        process = MagicMock()
        process.__enter__.return_value = process
        process.wait.return_value = 0
        process.stdout = iter([
            'Advertising Location Bridge\n',
            '  Enter this code on your device: 123456\n',
            '  Enter this code on your device: 234567\n',
            'Pairing record written to a private location\n',
        ])
        terminal = io.StringIO()
        terminal.isatty = lambda: True
        paired = {'id': 'device-123', 'name': 'iPad', 'model': 'iPad16,4'}
        def start_pair(command, **kwargs):
            bind = next(argument for argument in command if argument.endswith(':/mnt/lb-pair'))
            staged_home = Path(bind.removesuffix(':/mnt/lb-pair'))
            self.assertTrue((staged_home / '.pymobiledevice3').is_dir())
            return process

        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(terminal), \
                patch.object(setup_target, 'guest_confirmation',
                             return_value=paired) as verify, \
                patch.object(setup_target.subprocess, 'Popen', side_effect=start_pair) as start:
            self.assertEqual(setup_target.wifi_pair(Path(tmp), ''), paired)
        output = terminal.getvalue()
        self.assertIn('Developer Mode', output)
        self.assertIn('Paired Macs', output)
        self.assertIn('Other Devices', output)
        self.assertIn('Location Bridge PIN: 123456\n', output)
        self.assertNotIn('234567', output)
        self.assertNotIn('Advertising Location Bridge', output)
        self.assertNotIn('Pairing record written to', output)
        command = start.call_args.args[0]
        self.assertIn('HOME=/mnt/lb-pair', command)
        self.assertIn('wifi-pair-host', command)
        verify.assert_called_once()
        self.assertEqual(verify.call_args.args, ('wifi-import', ''))
        self.assertTrue(verify.call_args.kwargs['binds'][0].endswith(':/mnt/lb-pair'))
