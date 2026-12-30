"""Verify the launcher and ControlCenter resource selection without a device."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

main = Path(__file__).resolve().parents[2] / 'app/src/main'
res = main / 'res'
android = '{http://schemas.android.com/apk/res/android}'


class CenterColors(unittest.TestCase):
    def test_launcher(self):
        app = ET.parse(main / 'AndroidManifest.xml').find('application')
        self.assertEqual(app.get(android+'icon'), '@mipmap/fuxi_launcher')
        themed = [a.get(android+'name') for a in app.findall('activity')
                  if a.get(android+'theme') == '@style/Fuxi.Center']
        self.assertEqual(themed, ['.ControlCenter'])
        def icon(api):
            return ET.parse(res / f'mipmap-anydpi-v{api}/fuxi_launcher.xml')
        for layer in ('background', 'foreground'):
            self.assertEqual(*[ET.tostring(icon(api).find(layer)).strip() for api in (26,33)])
        self.assertEqual(icon(33).find('monochrome').get(android+'drawable'), '@drawable/fuxi_mono')

    def test_palettes(self):
        for mode in ('', '-night'):
            def palette(api):
                return {e.get('name'): e.text for e in
                        ET.parse(res / f'values{mode}{api}/center.xml').findall('color')}
            static, dynamic = palette(''), palette('-v31')
            self.assertEqual(static.keys() | {'center_window'}, dynamic.keys())
            self.assertTrue(all(c.startswith('#') for c in static.values()))
            self.assertTrue(all(c.startswith('@android:color/system_') for c in dynamic.values()))
            self.assertTrue(dynamic['center_accent'].endswith('_200' if mode else '_700'))


if __name__ == '__main__':
    unittest.main()
