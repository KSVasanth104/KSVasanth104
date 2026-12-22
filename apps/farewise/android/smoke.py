"""Installs Farewise.apk on a running emulator and does one real search. Used by the GitHub build."""
import re, subprocess, sys, time
import xml.etree.ElementTree as ET

def adb(*a):
    return subprocess.run(["adb", *a], capture_output=True, timeout=60).stdout

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    try:
        return [n.attrib for n in ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml")).iter("node")]
    except ET.ParseError:
        return []

def label(n):
    return n.get("text") or n.get("content-desc") or ""

def wait(test, what, secs=90):
    end = time.time() + secs
    while time.time() < end:
        for n in nodes():
            if test(n):
                return n
        time.sleep(1)
    adb("shell", "screencap", "/sdcard/s.png"); open("screen.png", "wb").write(adb("exec-out", "cat", "/sdcard/s.png"))
    print("On screen:", [label(n) for n in nodes() if label(n)][:60])
    print("Crashes:", crashes() or "none")
    print("App start and stop:", *re.findall(r".*(?:am_proc_start|am_proc_died|am_kill|wm_create_activity|wm_finish_activity|wm_destroy_activity).*farewise.*", adb("logcat", "-d", "-b", "events").decode(errors="replace"))[-12:], sep="\n  ")
    print(adb("logcat", "-d", "-t", "150", "chromium:V", "AndroidRuntime:E", "*:S").decode(errors="replace"))
    sys.exit("FAILED waiting for " + what)

def crashes():
    log = adb("logcat", "-d", "-b", "crash").decode(errors="replace")
    return log[-3000:] if "com.farewise.app" in log else ""

def tap(n):
    a, b, c, d = map(int, re.findall(r"\d+", n["bounds"]))
    adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2))

def field(i):
    return lambda n: n.get("resource-id") == i

subprocess.run(["adb", "install", "-r", "Farewise.apk"], check=True, timeout=120)
adb("shell", "pm", "grant", "com.farewise.app", "android.permission.POST_NOTIFICATIONS")
adb("shell", "am", "start", "-n", "com.farewise.app/.MainActivity")
for box, place in (("from", "Leeds"), ("to", "Manchester")):
    tap(wait(field(box), box + " box")); time.sleep(1)
    adb("shell", "input", "text", place)
    hit, end = None, time.time() + 12
    while not hit and time.time() < end:  # choose the first suggestion, as a person would
        hit = next((n for n in nodes() if n.get("resource-id") == box + "o0"), None)
    if hit:
        tap(hit)
    else:  # suggestions are down: the app looks the place up when Compare is pressed
        print("No suggestions for", place); adb("shell", "input", "keyevent", "4")
    time.sleep(1)
tap(wait(field("go"), "Compare button"))
wait(lambda n: "Best balance" in label(n) or "best balance of money" in label(n), "results")
pump = wait(lambda n: "Uses about" in label(n), "fuel line", 40)
time.sleep(5)
print("Fuel:", [label(n) for n in nodes() if re.search(r"Uses about|Cheapest nearby|miles away", label(n))][:4])
open("screen.png", "wb").write(adb("exec-out", "screencap", "-p"))
print("Results:", [label(n) for n in nodes() if label(n)][:40])
print("App opened, searched and showed results")

wait(lambda n: label(n).startswith("Start: Leeds"), "the start pin on the map", 40)
wait(lambda n: label(n).startswith("Destination: Manchester"), "the destination pin on the map", 20)
print("Map shows its pins")

# The same app, but looking at a pretend newer release
subprocess.run(["adb", "install", "-r", "FarewiseUpdateTest.apk"], check=True, timeout=120)
for n in range(5):  # five first launches in a row
    adb("shell", "am", "force-stop", "com.farewise.app"); adb("shell", "pm", "clear", "com.farewise.app")
    time.sleep(3)  # let Android finish closing it, or it can close the new launch too
    adb("shell", "pm", "grant", "com.farewise.app", "android.permission.POST_NOTIFICATIONS")
    adb("shell", "am", "start", "-W", "-n", "com.farewise.app/.MainActivity")
    wait(lambda n: "new version of Farewise is ready" in label(n), f"the update bar, launch {n + 1}", 40)
if crashes():
    sys.exit("FAILED: the app crashed\n" + crashes())
print("Five fresh launches, no crashes")
if b"Farewise update available" not in adb("shell", "dumpsys", "notification", "--noredact"):
    sys.exit("FAILED: no update notification")
if b"com.farewise.app/.UpdateJob" not in adb("shell", "dumpsys", "jobscheduler"):
    sys.exit("FAILED: no background check scheduled")
print("Update bar, notification and background check work")
