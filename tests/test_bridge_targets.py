import importlib.util
import json
from pathlib import Path
import plistlib
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'android' / 'repo'))

MODERN = '00112233-0123456789ABCDEF'
USB_ONLY = 'aabbccddfedcba9876543210'
LEGACY = '0123456789abcdef000000000000000000006789'
CONFIG_ONLY = '12345678-0011223344556677'
USB_RECORD = {
    'DeviceCertificate': b'device-certificate', 'HostCertificate': b'host-certificate',
    'HostPrivateKey': b'private-credential', 'HostID': 'host-id', 'SystemBUID': 'system-id',
}
REMOTE = {
    'private_key': bytes.fromhex('9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60'),
    'public_key': bytes.fromhex('d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a'),
    'peer_alt_irk': b'a' * 16,
}


class TargetCatalogTests(unittest.TestCase):
    def test_saved_usb_records_require_a_valid_device_id_and_pairing_material(self):
        from bridge_targets import guest_inventory
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            (home / f'{USB_ONLY}.plist').write_bytes(plistlib.dumps(USB_RECORD))
            (home / 'hostname.plist').write_bytes(plistlib.dumps(USB_RECORD))
            (home / f'{LEGACY}.plist').write_bytes(plistlib.dumps(USB_RECORD | {'ProductType': 'AppleTV11,1'}))
            (home / f'{CONFIG_ONLY}.plist').write_bytes(plistlib.dumps({'DeviceName': 'Unpaired'}))
            (home / f'{MODERN}.plist').symlink_to(home / f'{USB_ONLY}.plist')
            (home / f'{MODERN.replace("-", "")}.plist').write_bytes(b'<?xml version="1.0"?><plist><dict>')
            self.assertEqual(guest_inventory(home, home / 'lockdown'), [
                {'id': 'AABBCCDD-FEDCBA9876543210', 'usb': True, 'wifi': False, 'name': '', 'model': ''},
            ])

    @unittest.skipUnless(importlib.util.find_spec('cryptography'), 'guest crypto dependency unavailable')
    def test_guest_merges_usb_and_wifi_preserving_legacy_records(self):
        from bridge_targets import guest_inventory, guest_target_id
        with tempfile.TemporaryDirectory() as tmp:
            records = Path(tmp)
            usb = records / f'{MODERN.lower().replace("-", "")}.plist'
            alias = MODERN.lower()
            wifi = records / f'remote_{alias}.plist'
            usb.write_bytes(plistlib.dumps(USB_RECORD))
            wifi.write_bytes(plistlib.dumps(REMOTE | {
                'peer_udid': MODERN, 'peer_name': 'Deck\u202e\n iPad', 'peer_model': 'iPad16,4',
            }))
            (records / f'remote_{LEGACY.upper()}.plist').write_bytes(plistlib.dumps(REMOTE))
            (records / f'remote_{CONFIG_ONLY}.plist').write_bytes(plistlib.dumps(REMOTE | {'public_key': b'!' * 32}))
            (records / f'remote_{USB_ONLY}.plist').write_bytes(plistlib.dumps(REMOTE | {
                'peer_udid': CONFIG_ONLY, 'peer_model': 'iPad16,4',
            }))
            self.assertEqual(guest_inventory(records, records / 'lockdown'), [
                {'id': MODERN, 'usb': True, 'wifi': True, 'name': 'Deck iPad', 'model': 'iPad16,4'},
                {'id': LEGACY, 'usb': False, 'wifi': True, 'name': '', 'model': ''},
            ])
            with patch('bridge_targets.guest_folders', return_value=(records, records / 'lockdown')):
                self.assertEqual(guest_target_id(MODERN, 'wifi'), alias)
                self.assertEqual(guest_target_id(LEGACY, 'wifi'), LEGACY.upper())
                self.assertIsNone(guest_target_id(CONFIG_ONLY, 'wifi'))

    def test_catalog_uses_only_verified_ids_and_safe_labels(self):
        from bridge_targets import catalog
        guest = [
            {'id': MODERN, 'name': '', 'model': 'iPad16,4', 'usb': True, 'wifi': True},
            {'id': LEGACY, 'name': '', 'model': '', 'usb': True, 'wifi': False},
        ]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'bridge-config.json').write_text(json.dumps({
                'udid': CONFIG_ONLY,
                'targets': [{'id': CONFIG_ONLY, 'usb': True, 'name': 'Configured only'},
                            {'id': MODERN.lower(), 'name': 'Deck\u202e\n iPad'}],
            }))
            with patch('bridge_targets.subprocess.run', return_value=subprocess.CompletedProcess(
                    ['proot-distro'], 0, stdout=json.dumps(guest))):
                self.assertEqual(catalog(root), [
                    {'id': MODERN, 'name': 'Deck iPad', 'usb': True, 'wifi': True},
                    {'id': LEGACY, 'name': 'iPhone / iPad', 'usb': True, 'wifi': False},
                ])

    def test_unavailable_guest_does_not_look_like_an_empty_catalog(self):
        from bridge_targets import TargetInventoryError, catalog
        with tempfile.TemporaryDirectory() as tmp:
            for result in (
                subprocess.CompletedProcess(['proot-distro'], 1, stdout='[]'),
                subprocess.CompletedProcess(['proot-distro'], 0, stdout='not JSON'),
            ):
                with self.subTest(result=result), patch('bridge_targets.subprocess.run', return_value=result):
                    with self.assertRaises(TargetInventoryError):
                        catalog(Path(tmp))
