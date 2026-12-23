"""Bantuan UI untuk simulasi: cari tombol lewat uiautomator lalu ketuk.

  python3 sim/ui.py tap "<regex>" [jumlah_scroll]   -> exit 0 kalau diketuk
  python3 sim/ui.py has "<regex>"                   -> exit 0 kalau ada di layar
  python3 sim/ui.py texts                           -> semua teks di layar
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True)


def raw_dump():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        out = adb("exec-out", "cat", "/sdcard/ui.xml").stdout
        try:
            return ET.fromstring(out)
        except Exception:
            time.sleep(1)
    return None


def dump():
    """Baca layar; dialog sistem "... isn't responding" (emulator lambat) ditutup dengan Wait."""
    for _ in range(5):
        root = raw_dump()
        if root is None:
            return None
        anr = any("isn't responding" in (n.get("text") or "") for n in root.iter("node"))
        if not anr:
            return root
        w = find(root, r"(wait|tunggu)")
        if w:
            adb("shell", "input", "tap", str(w[0]), str(w[1]))
        else:
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(2)
    return raw_dump()


def find(root, rx):
    r = re.compile(rx, re.I)
    for n in root.iter("node"):
        for key in ("text", "content-desc"):
            t = (n.get(key) or "").strip()
            if t and r.fullmatch(t) and n.get("enabled", "true") == "true":
                nums = list(map(int, re.findall(r"\d+", n.get("bounds") or "")))
                if len(nums) == 4 and nums[2] > nums[0] and nums[3] > nums[1]:
                    return (nums[0] + nums[2]) // 2, (nums[1] + nums[3]) // 2, t
    return None


def swipe_up():
    adb("shell", "input", "swipe", "540", "1700", "540", "800", "400")
    time.sleep(1.5)


def main():
    cmd = sys.argv[1]
    if cmd == "tap":
        rx = sys.argv[2]
        scrolls = int(sys.argv[3]) if len(sys.argv) > 3 else 0
        for i in range(scrolls + 1):
            root = dump()
            if root is not None:
                f = find(root, rx)
                if f:
                    adb("shell", "input", "tap", str(f[0]), str(f[1]))
                    print("TAP:" + f[2])
                    return 0
            if i < scrolls:
                swipe_up()
        print("TIDAK-KETEMU:" + rx)
        return 1
    if cmd == "has":
        root = dump()
        return 0 if root is not None and find(root, sys.argv[2]) else 1
    if cmd == "texts":
        root = dump()
        if root is None:
            print("(gagal membaca layar)")
            return 0
        texts = [(n.get("text") or "").strip() for n in root.iter("node")]
        print(" | ".join(t for t in texts if t)[:400])
        return 0
    return 2


if __name__ == "__main__":
    sys.exit(main())
