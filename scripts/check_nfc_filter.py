"""Follow the TECH_DISCOVERED resource through aapt's optimized release output."""

import re
import subprocess
import sys


def filter_path(manifest, resources):
    # An intent-filter action alone also contains TECH_DISCOVERED. Android
    # separately needs a meta-data resource on that same activity.
    blocks = re.split(r"(?m)^[ \t]*E: (?:activity|activity-alias|service|receiver|provider)\b", manifest)
    activity = next((part for part in blocks
                     if '"com.andebugulin.nfcguard.ui.MainActivity"' in part
                     and 'android.nfc.action.TECH_DISCOVERED' in part), None)
    if not activity:
        raise ValueError("Missing NFC technology metadata")
    if not re.search(r'E: action[^\n]*\n\s*A: android:name[^\n]*="android\.nfc\.action\.TECH_DISCOVERED"', activity):
        raise ValueError("Missing NFC technology action on the launch activity")
    ref = re.search(r'(?m)^\s*E: meta-data[^\n]*\n'
                    r'\s*A: android:name[^\n]*="android\.nfc\.action\.TECH_DISCOVERED"[^\n]*\n'
                    r'\s*A: android:resource[^\n]*=@(0x[0-9a-f]+)', activity)
    if not ref:
        raise ValueError("No resource on the NFC technology metadata")
    # Shrinking can change the ZIP entry name and resource ID on every build.
    path = re.search(r'(?m)^\s*resource ' + ref[1] +
                     r' org\.touchgrass\.nfcguard:xml/nfc_tech_filter:[^\n]*\n'
                     r'\s*\(string8?\) "(res/[^"]+\.xml)"', resources)
    if not path:
        raise ValueError("NFC metadata does not point to the packaged technology filter")
    return path[1]


def check_tech(xml):
    # Multiple tech elements inside a single list are ANDed, separate lists are alternatives.
    groups = re.split(r"\bE: tech-list\b", xml)[1:]
    supported = [re.findall(r'C: "android\.nfc\.tech\.(\w+)"', group) for group in groups]
    for name in ("NfcA", "NfcB", "NfcF", "NfcV", "IsoDep", "MifareClassic", "MifareUltralight"):
        if [name] not in supported:
            raise ValueError(f"No independent NFC filter for {name}")


if __name__ == "__main__":
    aapt, apk = sys.argv[1:]

    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args], text=True, errors="replace")

    try:
        resource = filter_path(sys.stdin.read(), dump("--values", "resources", apk))
        check_tech(dump("xmltree", apk, resource))
    except ValueError as error:
        sys.exit(f"Release check failed. {error}")
