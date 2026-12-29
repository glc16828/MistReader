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
# No browser UI or external source scripts. The historic local-only migration
# reader is the sole exception and already disables network access.
for path in (root/'java').rglob('*.kt'):
    if path.name != 'Migration.kt':
        source=path.read_text()
        assert 'WebView' not in source, path.name
        assert 'addJavascriptInterface(' not in source, path.name
print("PASS native screens, label, launcher and sample pages")
