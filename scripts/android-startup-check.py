#!/usr/bin/env python3
"""Acquire QuickCut foreground without mistaking an acknowledged launch for UI."""
from pathlib import Path
import argparse
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = 'com.hebi.quickcut/.MainActivity'
APP_COMPONENTS = {APP, 'com.hebi.quickcut/com.hebi.quickcut.MainActivity'}
HOME_COMPONENTS = {'com.google.android.apps.nexuslauncher/.NexusLauncherActivity',
                   'com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity'}


class StartupError(RuntimeError):
    pass


def resumed_component(report):
    components = set(re.findall(
        r'^[ \t]*(?:m?ResumedActivity[ \t]*:|topResumedActivity[ \t]*=)'
        r'[ \t]*ActivityRecord\{[^\n}]*?\bu[0-9]+[ \t]+([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)',
        report, flags=re.MULTILINE,
    ))
    if len(components) != 1:
        raise StartupError('Missing or ambiguous actual resumed activity; refusing startup recovery')
    return components.pop()


def app_failed(report):
    package = r'com\.hebi\.quickcut(?=$|[^A-Za-z0-9_.])'
    return any(
        re.search(r'Process:\s*' + package, line)
        or re.search(r'>>>\s*' + package, line)
        or re.search(r'\bam_(?:crash|anr)\b[^\n]*?\[\s*[0-9]+\s*,\s*[0-9]+\s*,\s*' + package, line)
        for line in report.splitlines())


def system_launcher_wait_target(tree):
    # Only the specified Pixel Launcher/System UI OS ANR dialogs may be acknowledged.
    # Any QuickCut crash/ANR still fails via guard(), and an arbitrary dialog never passes.
    nodes = list(tree.iter('node'))
    titles = [n for n in nodes if n.get('package') == 'android' and
              n.get('resource-id') == 'android:id/alertTitle' and
              n.get('text') in ("Pixel Launcher isn't responding", "System UI isn't responding")]
    waits = [n for n in nodes if n.get('package') == 'android' and
             n.get('resource-id') == 'android:id/aerr_wait' and
             n.get('text') == 'Wait' and n.get('enabled') == 'true']
    if len(titles) != 1 or len(waits) != 1:
        return None
    bounds = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', waits[0].get('bounds', ''))
    if bounds is None:
        return None
    left, top, right, bottom = map(int, bounds.groups())
    if not (0 <= left < right <= 10000 and 0 <= top < bottom <= 10000):
        return None
    return (left + right) // 2, (top + bottom) // 2


def quickcut_has_window_focus(report):
    windows = re.findall(r'(?m)^[ \t]*mCurrentFocus=([^\r\n]+)', report)
    if len(windows) != 1:
        return False
    focused = re.fullmatch(
        r'Window\{[0-9a-fA-F]+[ \t]+u[0-9]+[ \t]+([^\s{}]+)\}[ \t]*', windows[0],
    )
    return focused is not None and focused[1] in APP_COMPONENTS


def check_startup(directory, *, verify_input_focus=False):
    directory.mkdir(parents=True, exist_ok=True)
    deadline = time.monotonic() + 120

    def adb(args, filename=None):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise StartupError('Startup foreground acquisition exceeded its 120-second bound')
        try:
            result = subprocess.run(['adb', *args], capture_output=True, text=True,
                                    timeout=min(25, remaining))
        except (subprocess.TimeoutExpired, OSError):
            raise StartupError('Bounded adb startup command failed or timed out') from None
        if filename:
            (directory / filename).write_text(result.stdout + result.stderr, encoding='utf-8')
        if result.returncode:
            detail = (result.stderr or result.stdout or 'no command output').strip().replace('\\n', ' ')[:220]
            raise StartupError(
                'adb startup command failed; no relaunch will hide the failure: '
                f'{" ".join(args[:4])} (exit {result.returncode}; {detail})')
        return result.stdout

    def guard():
        evidence = adb(['logcat', '-d', '-b', 'crash', '-b', 'events', '-v', 'brief',
                        'AndroidRuntime:E', 'DEBUG:F', 'libc:F', 'am_crash:I', 'am_anr:I', '*:S'],
                       'crash-anr.txt')
        if app_failed(evidence):
            raise StartupError('QuickCut crash/native-crash/ANR evidence prevents startup recovery')

    def launch(number):
        # API 29 can stall on 'am start -W'. Non-blocking dispatch still
        # requires actual foreground activity and a verified QuickCut UI.
        use_wait = os.environ.get('QUICKCUT_EMULATOR_API') != '29'
        args = ['shell', 'am', 'start', '-W', '-n', APP] if use_wait else [
            'shell', 'am', 'start', '-n', APP]
        report = adb(args, f'launch-{number}.txt')
        if use_wait:
            acknowledged = bool(re.search(r'(?m)^Status:[ \t]*ok[ \t]*$', report))
        else:
            acknowledged = bool(re.search(r'(?m)^Starting: Intent[ \t]*\{', report))
        if not acknowledged:
            raise StartupError('Activity start was not acknowledged successfully')

    guard()
    launch(1)
    relaunched = False
    launcher_dialog_acknowledged = False
    for attempt in range(5):
        guard()
        component = resumed_component(adb(['shell', 'dumpsys', 'activity', 'activities'], 'activity.txt'))
        print('QuickCut startup actual resumed activity: ' + component)
        if component in APP_COMPONENTS:
            # Unique paths prevent a stale XML from satisfying a newer foreground probe.
            ui_path = f'/sdcard/quickcut-ui-{os.getpid()}-{attempt + 1}.xml'
            try:
                adb(['shell', 'uiautomator', 'dump', ui_path],
                    f'ui-dump-{attempt + 1}.txt')
                xml = adb(['shell', 'cat', ui_path], 'ui.xml')
            except StartupError as error:
                if attempt == 4:
                    raise StartupError(f'UI hierarchy unavailable after five probes: {error}') from None
                print(f'UI hierarchy unavailable on probe {attempt + 1}/5; '
                      'retrying without an app relaunch', flush=True)
                time.sleep(min(2, max(0, deadline - time.monotonic())))
                continue
            try:
                tree = ET.fromstring(xml)
            except ET.ParseError:
                raise StartupError('Malformed startup UI hierarchy') from None
            valid_start_labels = ('빠른 자르기', '영상 편집을 시작하세요',
                                  '빠르고 간편한', '필요한 도구만', '안전하게 저장')
            if any(node.get('package') == 'com.hebi.quickcut' and
                   any(label in node.get('text', '') for label in valid_start_labels)
                   for node in tree.iter('node')):
                guard()
                final = resumed_component(adb(['shell', 'dumpsys', 'activity', 'activities'], 'activity.txt'))
                if final not in APP_COMPONENTS:
                    raise StartupError('QuickCut lost foreground during UI verification')
                if not verify_input_focus or quickcut_has_window_focus(adb(
                    ['shell', 'dumpsys', 'window', 'displays'], 'windows.txt'
                )):
                    message = 'QuickCut start screen verified'
                    print(message + ' with input focus' if verify_input_focus else message)
                    return
                print('QuickCut is resumed but its window does not have input focus')
            # Some hosted Google APIs images boot with Pixel Launcher ANR blocking
            # accessibility, while QuickCut is already resumed behind the dialog.
            # Acknowledge the one specific OS dialog, then require fresh app UI proof.
            target = system_launcher_wait_target(tree)
            if target is not None and not launcher_dialog_acknowledged:
                guard()
                adb(['shell', 'input', 'tap', str(target[0]), str(target[1])],
                    'launcher-dialog-ack.txt')
                launcher_dialog_acknowledged = True
                print('Acknowledged an allowed system ANR; QuickCut UI is still unverified')
        elif component in HOME_COMPONENTS:
            if not relaunched:
                guard()
                launch(2)
                relaunched = True
        else:
            raise StartupError('Unexpected resumed activity; refusing relaunch: ' + component)
        if attempt < 4:
            time.sleep(min(2, max(0, deadline - time.monotonic())))
    raise StartupError('QuickCut foreground and recognized startup UI were not verified within five probes')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--verify-input-focus', action='store_true')
    args = parser.parse_args()
    if args.verify_input_focus:
        directory = Path('quickcut-host-diagnostics/api35-pre-foreground')
        screenshot = directory / 'quickcut-start.png'
    else:
        directory = Path('quickcut-startup-diagnostics')
        screenshot = Path('quickcut-start.png')

    failed = False
    try:
        check_startup(directory, verify_input_focus=args.verify_input_focus)
    except StartupError as error:
        print('::error::' + str(error), file=sys.stderr)
        failed = True
    finally:
        try:
            result = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=3)
            if result.returncode == 0:
                screenshot.write_bytes(result.stdout)
        except (subprocess.TimeoutExpired, OSError):
            pass
    return int(failed)


if __name__ == '__main__':
    sys.exit(main())
