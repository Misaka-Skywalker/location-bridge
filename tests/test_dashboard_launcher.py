from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


HELPER = Path(__file__).resolve().parents[1] / 'android/helper'
ANDROID = '{http://schemas.android.com/apk/res/android}'
ICONS = {'.StandardLauncher': 'ic_launcher', '.ProLauncher': 'ic_launcher_pro'}


class DashboardLauncherTests(unittest.TestCase):
    def test_only_aliases_launch_and_explicit_termux_target_stays_enabled(self):
        manifest = ET.parse(HELPER / 'AndroidManifest.xml').getroot()
        self.assertEqual(manifest.get('package'), 'org.locationbridge.source')
        app = manifest.find('application')
        main = app.find(f"activity[@{ANDROID}name='.MainActivity']")
        self.assertEqual(main.get(ANDROID + 'exported'), 'true')
        self.assertEqual(main.get(ANDROID + 'enabled', 'true'), 'true')
        # Android can finish an activity when its launcher alias is disabled.
        # Only a short-lived entry point may run under a switchable alias.
        entry = app.find(f"activity[@{ANDROID}name='.LauncherActivity']")
        self.assertIsNotNone(entry)
        self.assertEqual(entry.get(ANDROID + 'taskAffinity'), '')
        self.assertEqual(entry.get(ANDROID + 'excludeFromRecents'), 'true')
        self.assertEqual(entry.get(ANDROID + 'noHistory'), 'true')

        launchers = []
        for component in app:
            for intent in component.findall('intent-filter'):
                if intent.find(f"category[@{ANDROID}name='android.intent.category.LAUNCHER']") is None:
                    continue
                self.assertIsNotNone(intent.find(f"action[@{ANDROID}name='android.intent.action.MAIN']"))
                self.assertEqual(component.tag, 'activity-alias')
                self.assertLess(list(app).index(entry), list(app).index(component))
                self.assertEqual(component.get(ANDROID + 'targetActivity'), '.LauncherActivity')
                self.assertEqual(component.get(ANDROID + 'exported'), 'true')
                name = component.get(ANDROID + 'name')
                launchers.append(name)
                default = 'true' if name == '.StandardLauncher' else 'false'
                self.assertEqual(component.get(ANDROID + 'enabled'), default)
                for attribute in ('icon', 'roundIcon'):
                    self.assertEqual(component.get(ANDROID + attribute), '@mipmap/' + ICONS[name])
        self.assertCountEqual(launchers, ICONS.keys())

    def test_adaptive_and_themed_icons_use_distinct_artwork(self):
        resources = HELPER / 'res'
        for folder, layers in [('mipmap-anydpi', ['foreground']),
                               ('mipmap-anydpi-v33', ['foreground', 'monochrome'])]:
            for layer in layers:
                with self.subTest(folder=folder, layer=layer):
                    artwork = set()
                    for name in ICONS.values():
                        icon = ET.parse(resources / folder / (name + '.xml')).getroot()
                        self.assertEqual(icon.tag, 'adaptive-icon')
                        reference = icon.find(layer).get(ANDROID + 'drawable')
                        self.assertTrue(reference.startswith('@drawable/'))
                        artwork.add((resources / (reference[1:] + '.xml')).read_bytes())
                    self.assertEqual(len(artwork), 2)
                    # Pro keeps the 1.0 navigation display, including its themed layer.
                    pro = ET.parse(resources / folder / 'ic_launcher_pro.xml').getroot()
                    self.assertEqual(pro.find(layer).get(ANDROID + 'drawable'), '@drawable/ic_nd_' + layer)
                    self.assertEqual(pro.find('background').get(ANDROID + 'drawable'), '@color/icon_background')
