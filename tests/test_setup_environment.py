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

    def test_wifi_without_explicit_or_saved_target_cannot_start_pairing(self):
        result = self.invoke('wifi_pair')
        self.assertEqual(result.returncode, 23)
        self.assertFalse(any('pair-host' in call for call in self.logged()))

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

    def test_wifi_shows_only_the_pin_and_imports_from_the_attempt_directory(self):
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
                             side_effect=[setup_target.SetupError(26), paired]) as verify, \
                patch.object(setup_target.subprocess, 'Popen', side_effect=start_pair) as start:
            self.assertEqual(setup_target.wifi_pair(Path(tmp), 'device-123'), paired)
        self.assertEqual(terminal.getvalue(), 'Location Bridge PIN: 123456\n')
        command = start.call_args.args[0]
        self.assertIn('HOME=/mnt/lb-pair', command)
        self.assertIn('pair-host', command)
        self.assertEqual(verify.call_args.args, ('wifi-import', 'device-123'))
        self.assertTrue(verify.call_args.kwargs['binds'][0].endswith(':/mnt/lb-pair'))
