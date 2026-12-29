"""Repository checks. Run the Android JVM suite for behavioral tests."""
from pathlib import Path
from xml.etree import ElementTree as ET
root = Path(__file__).resolve().parents[1] / 'app/src/main'
manifest = ET.parse(root/'AndroidManifest.xml')
assert manifest.find('application').get('{http://schemas.android.com/apk/res/android}label') == '雾漫'
assert len(list((root/'assets').glob('*.jpg'))) == 12
assert not list((root/'assets').glob('*.js'))
assert not list((root/'assets').glob('*.html'))
assert (root/'res/drawable-nodpi/mist.webp').stat().st_size > 1000
# Native screen code must never become browser UI or expose a JS bridge.
# The bounded 4.5 experimental DOM worker is the only WebView exception,
# and must be private, OS-isolated and deny network before construction.
ns = '{http://schemas.android.com/apk/res/android}'
app = manifest.find('application')
services = [v for v in app.findall('service') if v.get(ns+'name') == 'cn.mist.reader.NativeDomRenderService']
assert len(services) == 1 and services[0].get(ns+'isolatedProcess') == 'true' and services[0].get(ns+'exported') == 'false'
for path in (root/'java').rglob('*.kt'):
    source = path.read_text()
    if path.name != 'Migration.kt':
        assert 'addJavascriptInterface(' not in source, path.name
    if path.name not in {'Migration.kt','DynamicPageRenderer.kt','DynamicWebRenderer.kt'}:
        assert 'WebView' not in source, path.name
    if path.name == 'DynamicWebRenderer.kt':
        assert 'checkSelfPermission(Manifest.permission.INTERNET)' in source
        assert 'blockNetworkLoads = true' in source
        assert 'allowFileAccess = false' in source
print("PASS native screens, isolated DOM guard, label, launcher and sample pages")
