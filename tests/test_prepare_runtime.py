from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from scripts import prepare_runtime


class WheelCacheTests(unittest.TestCase):
    def test_offline_rebuild_uses_the_verified_wheels_from_first_download(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cache = root / 'wheels'
            cache.mkdir()
            (cache / 'requirements.txt').write_text('demo==1\n')
            filename = 'demo-1-py3-none-any.whl'

            def download(command, *, check):
                destination = Path(command[command.index('--dest') + 1]) / filename
                self.assertIn('--require-hashes', command)
                if '--no-index' in command:
                    source = Path(command[command.index('--find-links') + 1])
                    destination.write_bytes((source / filename).read_bytes())
                else:
                    destination.write_bytes(b'verified wheel')

            with patch.object(prepare_runtime, 'ROOT', root), patch.object(subprocess, 'run', download):
                first = prepare_runtime.prepare_wheels(False).read_bytes()
                (cache / 'obsolete.whl').write_bytes(b'unrelated')
                bundle = prepare_runtime.prepare_wheels(True)
                self.assertEqual(bundle.read_bytes(), first)
                with tarfile.open(bundle) as archive:
                    self.assertEqual(archive.getnames(), ['wheels/requirements.txt', 'wheels/' + filename])
