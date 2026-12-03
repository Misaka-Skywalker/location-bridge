import importlib.util
from pathlib import Path
import sys
import unittest

REPO = Path(__file__).resolve().parents[1] / 'android/repo'
sys.path.insert(0, str(REPO))
spec = importlib.util.spec_from_file_location('list_targets', REPO / 'list-targets.py')
picker = importlib.util.module_from_spec(spec)


class TargetDirectoryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec.loader.exec_module(picker)

    def test_status_does_not_create_selectable_device_without_pair_record(self):
        one, two, three = 'a' * 40, 'b' * 40, 'c' * 40
        paired = lambda _: [dict(id=one, name='iPad', usb=True, wifi=False)]
        run_id = 'run-' + 'a' * 32
        states = lambda: (run_id, {one.upper(): 'connected', two: 'stopping', three: 'stopped'})
        value = picker.directory(None, paired, states)
        self.assertEqual(value['version'], 1)
        self.assertEqual(value['active_run'], run_id)
        self.assertEqual(value['devices'], [
            dict(id=one, name='iPad', usb=True, wifi=False, state='connected'),
            dict(id=two, name='', usb=False, wifi=False, state='stopping'),
        ])

    def test_failed_inventory_is_not_reported_as_no_pairings(self):
        def failed(_):
            raise OSError('runtime unavailable')
        with self.assertRaises(OSError):
            picker.directory(None, failed, lambda: (None, {}))
        self.assertEqual(picker.directory(None, lambda _: [], lambda: (None, {})),
                         {'version': 1, 'devices': []})
