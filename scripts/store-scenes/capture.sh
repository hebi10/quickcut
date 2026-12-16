#!/usr/bin/env bash
# Dedicated, non-publishing capture on the workflow's ephemeral emulator only.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${CAPTURE_SCOPE:-}" == store ]]
adb shell wm size 1080x1920
adb shell wm density 320
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME
if ! gradle --no-daemon -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
  :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.storeScenes=005 \
  -Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.ui.StoreScenes; then
  mkdir -p quickcut-design-review/diagnostics
  for n in 01 02 03 04 05 06 07 08; do
    for file in "$n.png" "inspect-$n.png"; do
      if adb shell run-as com.hebi.quickcut test -s "files/store-005/$file"; then
        timeout 20s adb exec-out run-as com.hebi.quickcut cat "files/store-005/$file" \
          > "quickcut-design-review/diagnostics/$file"
      fi
    done
  done
  exit 1
fi

output=quickcut-design-review
mkdir -p "$output"/{original,ko-KR}
STORE_AUDIO_ENTRIES=$(adb exec-out run-as com.hebi.quickcut cat files/store-audio-entries.txt)
[[ "$STORE_AUDIO_ENTRIES" == 1 || "$STORE_AUDIO_ENTRIES" == 2 ]]
export STORE_AUDIO_ENTRIES
for n in 01 02 03 04 05 06 07 08; do
  timeout 20s adb exec-out run-as com.hebi.quickcut cat "files/store-005/$n.png" > "$output/original/$n.png"
  # Drop only the opaque alpha channel. No layout replacement, text overlay or rescaling.
  ffmpeg -nostdin -hide_banner -loglevel error -n -i "$output/original/$n.png" \
    -frames:v 1 -pix_fmt rgb24 -update 1 "$output/ko-KR/$n.png"
done

python3 - <<'PY'
import hashlib
import json
import os
from pathlib import Path
from runpy import run_path
from xml.etree import ElementTree

verify = run_path('scripts/stage20-evidence-verify.py')['verify_png']
directory = Path('quickcut-design-review')
screens = json.loads(Path('scripts/store-scenes/ko-KR.json').read_text())
reports = Path('app/build/outputs/androidTest-results/connected').rglob('TEST-*.xml')
cases = [c for report in reports for c in ElementTree.parse(report).iter('testcase')]
expected = {'quick', 'batch', 'segments', 'detail', 'crop', 'audio', 'caption', 'home'}
if len(cases) != 8 or {c.attrib.get('name') for c in cases} != expected or any(
    c.find(tag) is not None for c in cases for tag in ('failure', 'error', 'skipped')):
    raise SystemExit("Missing or failed store scene")
for stage in ('original', 'ko-KR'):
    folder = directory / stage
    if sorted(p.name for p in folder.glob('*.png')) != [f'{n:02d}.png' for n in range(1, 9)]:
        raise SystemExit('Missing or extra PNG')
    if [s['name'] for s in screens] != [f'{n:02d}.png' for n in range(1, 9)]:
        raise SystemExit('Incorrect scene order')
    seen = set()
    for item in screens:
        file = folder / item['name']
        data = file.read_bytes()
        if verify(file) != (1080, 1920) or not item['alt'].strip():
            raise SystemExit(f'Unexpected size or missing description {file}')
        if stage == 'ko-KR' and (data[24:26] != bytes((8, 2)) or b'tRNS' in data[:128]):
            raise SystemExit(f'Expected RGB24 PNG {file}')
        digest = hashlib.sha256(data).hexdigest()
        if digest in seen:
            raise SystemExit(f'Duplicate capture {file}')
        seen.add(digest)
        item[stage + '_sha256'] = digest
manifest = dict(commit=os.environ['GITHUB_SHA'], run=os.environ['GITHUB_RUN_ID'], api=36,
                emulator='pixel_6', density=320, dimensions=[1080, 1920], locale='ko-KR',
                media='QuickCut coastal artwork, generated MP4/AAC samples',
                audio_screen_entries=int(os.environ['STORE_AUDIO_ENTRIES']),
                published=False, screenshots=screens)
(directory / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
print("Verified 8 XML cases, 8 original captures and 8 Korean RGB24 candidates.")
PY
