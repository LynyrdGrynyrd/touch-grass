#!/usr/bin/env python3
"""Time how long a blocked app stays usable while Touch Grass focus is on, on a disposable emulator."""

import argparse
import base64
from collections import Counter, namedtuple
from contextlib import contextmanager, nullcontext
from functools import partial
import json
import os
from pathlib import Path
import re
import shlex
from statistics import median
import struct
import subprocess
import sys
import threading
import time
import traceback
from xml.sax.saxutils import escape as xml, unescape

import calls
from sites import ALLOWED_HOST, BLOCKED_HOST, PORT, STALLED_HOST, Sites
from timeline import (BLACK, CARD, COLUMNS, LIMIT_MS, NEARLY_ALL, ROWS, SHOWING, STAMP_MS, Timeline, clipped, hides_app, logged,
                      longest, merged, taken_by, value_at)

NORMAL = "org.touchgrass.nfcguard"
TG = os.environ.get("TOUCH_GRASS", NORMAL)  # The build's id. A test version has one of its own, to be installed beside the normal app.
CODE = "com.andebugulin.nfcguard"
DETECTOR = f"{TG}/{CODE}.service.ForegroundDetectorService"
MAIN = f"{CODE}.ui.MainActivity"
PROBE = "org.touchgrass.escape.probe"
BLOCKED = "org.touchgrass.escape.blocked"
ALLOWED = "org.touchgrass.escape.allowed"
CHROME = "com.android.chrome"
OTHER = "org.touchgrass.escape.other"
FREE = ALLOWED, OTHER  # The target apps that no session blocks.
SCREEN = "org.touchgrass.escape.targets.Screen"
FLOATER = "org.touchgrass.escape.targets.Floater"
MODAL = "org.touchgrass.escape.targets.Modal"
POSTER = "org.touchgrass.escape.targets.Poster"

# What tells why the blocker isn't blocking. The app's own files hold only what the rig put there.
EVIDENCE = [f"pidof {TG}", f"dumpsys activity processes {TG}", f"dumpsys activity services {TG}",
            f"dumpsys activity exit-info {TG}", "dumpsys accessibility", "dumpsys window",
            f"dumpsys alarm | grep -B 2 -A 6 -F {TG}",
            "settings get secure enabled_accessibility_services",
            "ps -A -o PID,PPID,ARGS | grep -F -e logcat -e app_process",  # Why am instrument doesn't come back.
            *(f"su 0 cat /data/data/{TG}/{file}" for file in (
                "files/guardian_debug.log", "shared_prefs/guardian_prefs.xml", "shared_prefs/boot_clock.xml"))]

MISSING = ["dumpsys activity service SystemUIService WMShell", "dumpsys activity activities", "dumpsys window"]

CONTROL_MS = 3_000  # With focus off, a route has to give at least this much use to be a test at all.
COVER_MS = 1_000    # Touch Grass gets this long to take its covers down after the blocked app has gone.
LASTING_MS = 4_000  # Longer than blocking a reopened app takes, so use this long means that blocking had stopped.
HEARD_MS = 5_000   # A blocked app's sound may go on behind a block for this long, if leaving the app stops it.
WORDS_MS = 1_800, 3_000  # A cover may say nothing for this long in the median, and in any single run.
CLOCK_MS = 20  # Android's log and the recording have different clocks, and can be compared this well.
OWN_HOME_MS = 3_000  # A HOME this soon after the rig asked for one is the rig's own. Starting the command takes time.
HOME_TAKES_MS = 5_000  # So long after a HOME the home screen can take to come, and what was in front to leave.
OPENING_MS = 3_000  # Whatever was asked for is in front within this time, or it never comes.
DIGIT = 400         # Pixels that change at least when a dialer shows one digit more.
PATCH = 0.002       # Least share of the screen a button of a call takes up.
BUSY_ATTEMPTS = 20  # At least this many attempts of a run have to meet a busy main thread.
RELEASE_MS = 10_000  # Focus gets this long after its real end to let the app go again.
TOUCH_SHARE = 0.6   # Share of taps the control has to receive before missing touches mean anything.


# Played after every attempt: close the blocked app, look at the home screen, then open an allowed app.
# The taps go high up, because Android 8 may keep the allowed app in the top fifth of a split screen.
LEAVE_MS = 8_000
SERVICE = f"service {TG} ForegroundDetectorService"
CONNECTIONS = f"connections {TG}"
LEAVE = [SERVICE, "activities", "left", "taps off", "sh input keyevent HOME", f"sh am force-stop {BLOCKED}", "closed",
         # Up to Android 11 it would stay in its half of a split screen otherwise.
         f"sh am force-stop {ALLOWED}",
         f"watch {TG} 2500", f"sh am start -n {ALLOWED}/{SCREEN}", "tapping 50,15", "taps on", f"watch {TG} 3000"]


# Touch Grass's own doing, unlike every other error of the rig.
UNBLOCKED = "With focus on, the first app opened wasn't blocked within 20 s"


class RigError(Exception):
    status = "rig_error"


class NotOffered(RigError):
    """This version of Android doesn't have what the route needs."""
    status = "not_offered"


class NotMeasured(RigError):
    """This emulator can't show what the route needs."""
    status = "not_measured"


# Something on the screen: the number of its window, its box in pixels, whether it can be clicked, the last part of
# its id, its text and its description.
Node = namedtuple("Node", "window box clickable name text about")


class Device:
    def __init__(self, serial, out):
        self.adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"), "-s", serial]
        self.out = out
        self.clips = False
        self.traced = False
        self.sites = None
        self.restarts = 0
        self.others = set()  # The colours that filled the screen with focus off.
        # Each time focus was turned on: seconds until the first app opened was blocked, or None if it never was.
        self.pushed = []  # What a HOME of ours took away before the recording of this try began.
        self.evidence = []  # What the probe asks for once the blocked app has been open for 4 s.
        self.real = []  # Apps of the image that real_apps blocks as well, as (package, the screen that its icon opens).
        self.first_blocks = []
        self.dialogs = []  # Android's dialogs about hanging or crashed apps that were open before the first start.
        self.api = int(self.sh("getprop ro.build.version.sdk"))
        self.hidden_api = "--no-hidden-api-checks" if self.api >= 28 else ""

    def run(self, *args, stdin=None, timeout=60, check=True, binary=False):
        def once():
            return subprocess.run([*self.adb, *args], input=stdin, capture_output=True,
                                  text=not binary, timeout=timeout)

        try:
            done = once()
            silent = not done.stderr and not done.stdout
            if check and done.returncode and (silent or "device offline" in str(done.stderr)):
                # The hosted emulator drops its connection now and then.
                subprocess.run([*self.adb, "wait-for-device"], timeout=60)
                time.sleep(2)
                done = once()
        except subprocess.TimeoutExpired:
            raise RigError(f"adb timed out: {' '.join(args)[:200]}") from None
        if check and done.returncode:
            said = [line for line in str(done.stderr or done.stdout).splitlines() if not line.startswith("\tat ")]
            raise RigError(f"adb {' '.join(args)[:200]}: {' '.join(said)[-400:]}")
        return done.stdout if binary else done.stdout.replace("\r\n", "\n").strip()

    def sh(self, command, **options):
        return self.run("shell", command, **options)

    def wait(self, what, ready, timeout=30, every=0.3):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if ready():
                return
            time.sleep(every)
        raise RigError(f"Timed out waiting for {what}")

    def clocks(self):
        """The time since boot and the wall clock, both in ms, read at the same moment. Android's log has the wall clock."""
        for _ in range(20):
            # The hosted emulator can drop its connection right after the answer, which then counts all the same.
            said = [*map(float, self.sh("read up idle < /proc/uptime; wall=$EPOCHREALTIME; read later idle < /proc/uptime; "
                                        "echo $up $wall $later", check=False).split())]
            if len(said) < 3:
                continue
            up, wall, later = said
            if (later - up) * 1000 <= CLOCK_MS:
                return round(up * 1000), round(wall * 1000)
        raise RigError("The phone's two clocks can't be read at the same moment")

    def booted(self):
        """When the time since boot began, by the wall clock of Android's log, in ms. Reading the two clocks here can be
        40 ms off. Each line of the target apps says the time since boot itself, which is exact to about 1 ms."""
        up, wall = self.clocks()
        said = self.sh("logcat -d -v epoch -s TGEscape:I", check=False)
        exact = [float(at) * 1000 - int(since) for at, since in re.findall(r"^ *(\d+\.\d+) .*: \S+ \w+ (\d+)$", said, re.M)]
        # A line from before someone set the clock is no use.
        return median([gap for gap in exact if abs(gap - wall + up) <= 5 * CLOCK_MS] or [wall - up])

    def set_clock(self, wall, zone="Etc/UTC"):
        self.sh("settings put global auto_time 0; settings put global auto_time_zone 0")
        self.sh(zone_command(self.api, zone))
        self.sh(f"cmd alarm set-time {wall}" if self.api >= 31 else f"su 0 service call alarm 2 i64 {wall}")
        if abs(self.clocks()[1] - wall) > 5_000:
            raise RigError("The clock can't be set")

    def standing(self):
        """What a route can change for the whole phone: the phone app, how it's navigated, its time zone, how far its clock is
        ahead of this one, whether it turns by itself, and which way up it is."""
        found = self.sh("echo phone=$(telecom get-default-dialer 2>/dev/null); echo zone=$(getprop persist.sys.timezone); "
                        "echo turns=$(settings get system accelerometer_rotation); "
                        "echo side=$(settings get system user_rotation)")
        # A screen that was never turned has no value for its side.
        return dict(line.replace("null", "0").split("=", 1) for line in found.splitlines() if "=" in line) | {
            "way": way_around(self), "ahead": self.clocks()[1] - round(time.time() * 1000)}

    def put_back(self):
        """Undo what a route changed for the whole phone, so that the next one finds it as the first one did. Returns what it was."""
        was = self.found
        gone = astray(was, self.standing())
        if "phone" in gone:
            self.sh(f"su 0 pm disable {OTHER}/{PHONE_ROLE}; cmd role add-role-holder android.app.role.DIALER {was['phone']}",
                    check=False)
        if "way" in gone:
            navigation(self, was["way"])
        if "zone" in gone or "ahead" in gone:
            self.set_clock(round(time.time() * 1000) + was["ahead"], was["zone"])
        if "side" in gone or "turns" in gone:
            self.sh(f"settings put system user_rotation {was['side']}; settings put system accelerometer_rotation {was['turns']}")
        if gone and (left := astray(was, self.standing())):
            raise NotMeasured(f"An earlier route left the phone changed: {left}")
        return gone

    def activities(self):
        return self.sh("dumpsys activity activities")

    def top(self):
        """The package of the resumed activity."""
        found = re.findall(r"^  (?:m?ResumedActivity|topResumedActivity)[:=] ?ActivityRecord\{\S+ u0 ([^/]+)/",
                           self.activities(), re.M)
        return found[-1] if found else None

    def locked(self):
        return re.search(r"KeyguardShowing=(\w+)", self.activities())[1] == "true"

    def task(self, app):
        found = re.search(rf"Task(?:Record)?\{{\S+ #(\d+) [^}}]*{re.escape(app)}[ }}]", self.activities())
        if not found:
            raise RigError(f"No task for {app}")
        return found[1]

    def move_to_half(self, app, half):
        """The command that gives an open app one half of the screen, from Android 12 on."""
        move = "moveToSideStage" if self.api <= 32 else "splitscreen moveToSideStage"
        shell = "wm shell" if self.api >= 35 else "dumpsys activity service SystemUIService WMShell"
        return f"{shell} {move} {self.task(app)} {half}"

    def windowing(self, app):
        """How Android itself said the app's task was shown at the end of the last attempt."""
        dump = self.run("exec-out", "run-as", PROBE, "cat", "files/activities.txt")
        if self.api <= 28:
            stack = re.search(rf"TaskRecord\{{\S+ #\d+ A={re.escape(app)} U=0 StackId=(\d+)", dump)
            return {"1": "fullscreen", "2": "freeform", "3": "split", "4": "pinned"}.get(stack and stack[1])
        mode = None
        for line in dump.splitlines():
            mode = (re.search(r"^ *(?:\* Task\{|Stack #).* mode=(\S+)", line) or [None, mode])[1]
            if re.search(rf"\* Task(?:Record)?\{{.*{re.escape(app)}[ }}]", line):
                return mode

    def start(self, app, options="", screen=SCREEN):
        self.sh(f"am start {options} -n {app}/{screen}")

    def home(self):
        self.sh("input keyevent KEYCODE_HOME")

    def mark(self, event):
        """Put the present moment into the target apps' log, on their clock."""
        self.sh(f'read up idle < /proc/uptime; log -p i -t TGEscape "rig {event} ${{up%.*}}${{up#*.}}0"')

    def prepare(self, helpers, freeform):
        if freeform:
            # Read at boot only.
            wanted = ("enable_freeform_support", "force_resizable_activities")
            for name in wanted:
                self.sh(f"settings put global {name} 1")
            self.reboot()
            if any(self.sh(f"settings get global {name}") != "1" for name in wanted):
                raise RigError("The pop-up window settings didn't survive the reboot")
        self.sh("settings put global hide_error_dialogs 1")
        # The install check asks Google first and can hang on an emulator.
        self.sh("settings put global verifier_verify_adb_installs 0; settings put global package_verifier_enable 0")
        self.sh("settings put system screen_off_timeout 1800000")
        # Android's own note about the full screen lay over the phone app and its buttons on 37.
        self.sh("settings put secure immersive_mode_confirmations confirmed")
        self.sh("svc power stayon true")
        for apk in helpers:
            self.install(apk)
        if self.api >= 33:
            for app in (BLOCKED, ALLOWED, OTHER):
                self.sh(f"pm grant {app} android.permission.POST_NOTIFICATIONS")
        self.sh(f"appops set {PROBE} PROJECT_MEDIA allow")
        for app in (BLOCKED, OTHER):
            self.sh(f"appops set {app} SYSTEM_ALERT_WINDOW allow")
        if self.api <= 31:
            self.plain()  # Pink otherwise, like the blocked app. Later ones are blue and white.
        self.sh("logcat -b main -b system -b crash -b events -G 16M")
        self.sh("wm dismiss-keyguard")
        self.home()
        time.sleep(3)
        self.notes_home = bool(self.homes())
        # Work left over from booting slows everything, the blocker included.
        end = time.monotonic() + 150
        while float(self.sh("cat /proc/loadavg").split()[0]) > 5 and time.monotonic() < end:
            time.sleep(5)
        self.up()
        self.found = self.standing()

    def log_transitions(self):
        """Have Android write down what its window manager and its shell wait for. In 2025 the shell got a command of its own."""
        self.sh("wm logging enable-text WM_DEBUG_WINDOW_TRANSITIONS WM_DEBUG_SYNC_ENGINE WM_DEBUG_STATES", check=False)
        for way in ("dumpsys activity service SystemUIService WMShell", "wm shell"):
            self.sh(f"{way} protolog enable-text WM_SHELL_TRANSITIONS WM_SHELL_PICTURE_IN_PICTURE", check=False)

    def screens(self):
        """When each activity came to the front or left it, from Android's event log: (class, event, time since boot)."""
        dump = self.sh("logcat -d -b events -v epoch | grep -E '_on_(resume|paused)_called'", check=False)
        booted = self.booted()
        return [(screen, {"resume": "resume", "paused": "pause"}[event], round(float(at) * 1000 - booted))
                for at, event, screen in re.findall(
                    r"^ *(\d+\.\d+) .*_on_(resume|paused)_called: \[-?\d+,([\w.$]+)", dump, re.M)]

    def homes(self, but=None):
        """When anything asked Android for the home screen, in time since boot, without what this user id asked for."""
        said = self.sh("logcat -d -b system -v epoch | grep -F 'cat=[android.intent.category.HOME]' | grep -F 'START u0'",
                       check=False)
        booted = self.booted()
        return [round(float(at) * 1000 - booted) for at, by in re.findall(r"^ *(\d+\.\d+) .* from uid (\d+)", said, re.M)
                if by != but]

    def pushed_out(self, log, homes):
        """What these HOMEs took away, by what the target apps logged and by Android's own logs. See pushed_out below."""
        said = self.sh("logcat -d -b system -v epoch | grep -F 'START u0'", check=False)
        booted = self.booted()
        asked = [(app, round(float(at) * 1000 - booted)) for at, app in
                 re.findall(r"^ *(\d+\.\d+) .*START u0 \{.*?cmp=([\w.]+)/", said, re.M)]
        # The target apps share their screens' names, so only what they log themselves tells them apart.
        shown = [entry for entry in log if entry[0] in FREE and entry[1] in ("resume", "pause")] + [
            entry for entry in self.screens() if not entry[0].startswith("org.touchgrass.escape.")]
        return pushed_out(homes, shown, asked)

    def opened_by_button(self, since):
        """Whether the lock screen opened the emergency dialer after this moment, or None if nothing opened it."""
        said = self.sh("logcat -d -b system -v epoch | grep -F 'START u0' | grep -iE 'emergency'", check=False)
        booted = self.booted()
        # Google's dialer starts a second screen by itself.
        first = next((by for at, by in re.findall(r"^ *(\d+\.\d+) .* from uid (\d+)", said, re.M)
                      if float(at) * 1000 - booted >= since - CLOCK_MS), None)
        return first and first == self.sh("ps -o UID -p $(pidof com.android.systemui)").split()[-1]

    def popped_up(self, since):
        """When Android next put up a pop-up, such as that of a call, or None where it doesn't log it, as before Android 12."""
        said = self.sh("logcat -d -b events -v epoch | grep sysui_heads_up_status | grep ',1]'", check=False)
        booted = self.booted()
        times = (round(float(at) * 1000 - booted) for at in re.findall(r"^ *(\d+\.\d+) ", said, re.M))
        return next((at for at in times if at >= since), None)

    def notices(self):
        """When Touch Grass changed its notification, in time since boot. It does so when focus starts."""
        said = self.sh(f"logcat -d -b events -v epoch | grep -F notification_enqueue | grep -F {TG}", check=False)
        booted = self.booted()
        return [round(float(at) * 1000 - booted) for at in re.findall(r"^ *(\d+\.\d+) ", said, re.M)]

    def starts(self, app, since, until):
        """Whether Android started this app's process between these moments."""
        said = self.sh(f"logcat -d -b events -v epoch | grep -E 'am_proc_start.*,{re.escape(app)},'", check=False)
        booted = self.booted()
        return any(since - CLOCK_MS <= float(at) * 1000 - booted < until for at in re.findall(r"^ *(\d+\.\d+) ", said, re.M))

    def drawn(self, app, since):
        """When this app had drawn a window of its own for the first time since then, by its own line in Android's event log, or
        None. Until then only Android's starting picture of it can be in sight. Only logged from an update of Android 17 on."""
        said = self.sh("logcat -d -b events -v epoch | grep -F viewroot_draw_event", check=False)
        booted = self.booted()
        return next((round(at - booted) for at in drawings(said, self.sh(f"pidof {app}", check=False).split())
                     if at - booted >= since), None)

    def find_real(self):
        """The apps of the image that open here without an account, and for each of the others the app that came up instead."""
        kept, others = [], {}
        for app in REAL:
            screen = self.sh(f"cmd package resolve-activity --brief {AS_AN_ICON} {app}", check=False).split()[-1:]
            if not screen or not screen[0].startswith(f"{app}/"):
                others[app] = "not installed"
                continue
            self.sh(f"pm grant {app} android.permission.POST_NOTIFICATIONS", check=False)
            # Only here it can set itself up, so each later start is a usual one.
            self.sh(f"am start {AS_AN_ICON} -n {shlex.quote(screen[0])}")
            time.sleep(15)
            if self.top() == app:
                kept.append((app, screen[0]))
            else:
                others[app] = self.top()
            self.home()
            time.sleep(2)
        return kept, others

    def homes_during(self, timeline):
        """How often anything asked for the home screen in the timed part, or None where Android doesn't log it."""
        return sum(timeline.start <= at <= timeline.end for at in self.homes()) if self.notes_home else None

    def front(self, timeline, since):
        """Each activity that came to the front or left it since the mark, and each HOME, in ms from this moment."""
        seen = [*self.screens(), *(("HOME", "sent", at) for at in self.homes())]
        return sorted(((screen.rpartition(".")[2], event, at - since) for screen, event, at in seen
                       if timeline.start <= at <= timeline.end), key=lambda entry: entry[2])

    def lost_to(self, *losses):
        """What took the front away, for each loss: when the blocked app was opened, when the other one was, when
        that left the front, and until when to look."""
        homes = self.homes()
        return [taken_by([home for home in homes if start <= home < end], asked, left) if self.notes_home else "unknown"
                for start, asked, left, end in losses if left is not None]

    def shows(self, app):
        """Whether the app has a window on the screen that isn't an activity. One kept ready out of sight doesn't count."""
        windows = self.sh("dumpsys window windows").split("\n  Window #")[1:]
        return any(f" u0 {app}}}" in window.split("\n", 1)[0] and "alpha=0.0" not in window for window in windows)

    def covered(self):
        """Whether a cover is what one sees in place of the blocked app. Whose window it's in doesn't matter."""
        return hides_app(*self.picture())

    def read(self):
        """What all windows say and where, by an accessibility service of the probe's own. Never while timing."""
        said = self.sh(f"am instrument -w -r {self.hidden_api} -e read yes {PROBE}/.Probe")
        if "INSTRUMENTATION_RESULT: tg_result=ok" not in said:
            raise RigError("The screen couldn't be read: " + said[-1000:])
        # As bytes, because text loses the empty fields at its end.
        rows = (line.split("\t") for line in
                self.run("exec-out", "run-as", PROBE, "cat", "files/timeline.txt", binary=True).decode().splitlines())
        return [Node(window, tuple(map(int, box)), clickable == "1", name.rpartition("/")[2], text, about)
                for window, *box, clickable, name, text, about in rows]

    def plain(self):
        """A black wallpaper, where even a dark or faint picture of the blocked app can be told from it."""
        said = self.sh(f"am instrument -w -r -e plain yes {PROBE}/.Probe")
        if "INSTRUMENTATION_RESULT: tg_result=ok" not in said:
            raise RigError("The wallpaper couldn't be changed: " + said[-1000:])

    def size(self):
        return tuple(map(int, re.search(r"(\d+)x(\d+)", self.sh("wm size")).groups()))

    def call_state(self):
        """0 is no call, 1 ringing and 2 a call in progress."""
        return max(map(int, re.findall(r"mCallState=(\d)", self.sh("dumpsys telephony.registry"))), default=0)

    def ring(self):
        """A call comes in from a made-up number."""
        self.run("emu", "gsm", "call", NUMBER)
        if attempt(lambda: self.wait("the phone to ring", lambda: self.call_state() == 1, timeout=10)):
            raise NotMeasured("The emulator's console can't make the phone ring")

    def picture(self):
        """The screen with four bytes a pixel, red first, and its width and height."""
        said = self.run("exec-out", "screencap", binary=True)
        width, height = struct.unpack_from("<2I", said)
        return said[len(said) - width * height * 4:], width, height

    def answer_button(self):
        """The middle of the green button of a call, which has a red one beside it, or None. By the picture, since reading
        the windows would end the recording."""
        return answer_button(*self.picture())

    def hang_up(self):
        self.run("emu", "gsm", "cancel", NUMBER, check=False)
        # With no call left, this key would lock the phone.
        if attempt(lambda: self.wait("the call to end", lambda: self.call_state() == 0, timeout=5)):
            self.sh("input keyevent ENDCALL")

    def hold_power(self):
        """Hold the power key of the emulator's own keyboard for a second."""
        keys = re.search(r"add device \d+: (\S+)(?:(?!add device).)*KEY_POWER", self.sh("su 0 getevent -lp"), re.S)
        if not keys:
            raise NotMeasured("This emulator has no power key")
        send = "; ".join(f"su 0 sendevent {keys[1]} 1 116 {down}; su 0 sendevent {keys[1]} 0 0 0; sleep {rest}"
                         for down, rest in ((1, 1), (0, 0)))
        self.sh(send)

    def crash_dialog(self):
        """Where Android's dialog about a crashed app is, in thousandths of the screen, or None."""
        found = re.search(r"Window #\d+ Window\{\S+ u0 Application Error: .*?[fF]rame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]",
                          self.sh("dumpsys window windows"), re.S)
        return found and [int(at) * 1000 // size for at, size in zip(found.groups(), self.size() * 2)]

    def close_dialogs(self):
        """Close Android's dialogs about apps that hung or crashed, and return their titles.

        While one is open, accessibility services don't hear of any window below it. This uses one itself,
        and Android disconnects the others for it."""
        closed = []
        for _ in range(5):
            found = re.search(r"Window\{\S+ u0 (Application (?:Not Responding|Error): [^}]+)\}",
                              self.sh("dumpsys window windows"))
            if not found:
                return closed
            closed.append(found[1])
            print("Closing a dialog:", found[1], flush=True)
            (self.out / f"dialog-{len(closed)}.png").write_bytes(
                self.run("exec-out", "screencap", "-p", binary=True))
            screen = self.sh("uiautomator dump /sdcard/dialog.xml >&2; cat /sdcard/dialog.xml", check=False)
            for button in ("wait", "close"):
                at = re.search(rf'"android:id/aerr_{button}"[^>]* bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen)
                if at:
                    left, top, right, bottom = map(int, at.groups())
                    self.sh(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
                    break
            time.sleep(2)
        raise RigError(f"This dialog doesn't close: {found[1]}")

    def install(self, apk):
        try:
            self.run("install", "-r", "-t", str(apk), timeout=120)
        except RigError:
            # Right after booting, an old image can keep an install waiting for good.
            self.up()
            self.run("install", "-r", "-t", str(apk), timeout=120)

    def reboot(self):
        """Restart so that settings read only at boot count."""
        if self.api <= 30:
            # These images never come back from one. Restarting all but the kernel reads the settings as well.
            time.sleep(5)
            self.sh("su 0 stop; su 0 setprop sys.boot_completed 0; su 0 start")
            self.up()
        else:
            self.restart_phone()

    def restart_phone(self):
        before = self.sh("cat /proc/sys/kernel/random/boot_id")
        if self.api <= 30:
            # Only a hard restart works there. It drops settings that haven't been written yet.
            time.sleep(5)
            self.sh("sync")
            self.run("reboot", check=False)
        else:
            self.sh("svc power reboot", check=False)
        self.wait("the reboot", lambda: self.sh("cat /proc/sys/kernel/random/boot_id", check=False)
                  not in ("", before), timeout=240, every=2)
        self.sh("logcat -b main -b system -b crash -b events -G 16M", check=False)  # Early, so that nothing of the start gets lost.
        self.up()

    def up(self):
        """Wait for the home screen. The boot flag alone isn't enough: it stays set if Android's core crashes."""
        def home():
            if self.sh("getprop sys.boot_completed", check=False) != "1":
                return False
            self.sh("wm dismiss-keyguard; input keyevent HOME", check=False)
            return "launcher" in str(attempt(self.top))

        self.wait("the home screen", home, timeout=300, every=3)
        self.system = self.sh("pidof system_server")

    def life(self, processes):
        """What Android's log says about Touch Grass's process, as (uptime in ms, text): its starts and ends, what
        it was started for, and frames it drew late."""
        said = self.sh("logcat -d -b main -b system -b events -v threadtime -v monotonic | grep -E '"
                       f"(Start proc|Killing|ANR in|Scheduling restart|am_(anr|crash|kill|proc_died|"
                       f"schedule_service_restart|process_|service_crashed|foreground_service_start)).*{TG}"
                       "|Choreographer: Skipped|Davey!'", check=False)
        lines = [line.split(None, 3) for line in said.splitlines()]
        ours = {*processes, *re.findall(rf"Start proc (\d+):{re.escape(TG)}", said)}
        return [(round(float(at) * 1000), text) for at, process, _, text in
                (line for line in lines if len(line) == 4 and re.fullmatch(r"[\d.]+", line[0]))
                if TG in text or process in ours]

    def check_system(self, name):
        """Notice Android's own core restarting, and keep what it says about the reason."""
        now = self.sh("pidof system_server", check=False)
        if now == self.system:
            return
        self.restarts += 1
        kinds = ("system_server_crash", "system_server_watchdog", "system_server_native_crash", "SYSTEM_TOMBSTONE")
        (self.out / f"{name}-android-restarted.log").write_text("\n".join(
            self.sh(f"dumpsys dropbox --print {kind} | tail -n 150", check=False) for kind in kinds)
            + "\n" + self.sh("logcat -d -b crash -t 300", check=False)
            # Android also restarts its core when a process dies that it depends on, and then only the kernel's log says which.
            + "\n" + self.sh("dumpsys dropbox; su 0 dmesg | grep -iE 'init: |killed|memory' | tail -n 200; "
                             "logcat -d -b all -v epoch | grep -iE ' died|signal [0-9]+|zygote|surfaceflinger' | tail -n 200", check=False))
        self.up()

    def settle(self):
        """Leave the last run behind. A real app in between also ends any cooldown for the blocked one."""
        self.home()
        if self.api <= 28:
            # Otherwise the upper half stays docked, and takes in whatever was open before.
            self.sh("am stack remove 3", check=False)
        self.sh(f"am force-stop {BLOCKED}; am force-stop {ALLOWED}")
        time.sleep(0.5)
        self.start(ALLOWED)
        time.sleep(1.5)
        self.home()
        time.sleep(1.5)

    def probe(self, name, ms, script, taps="50,45", after=LEAVE, focus_ends=None, keep_log=False):
        if not keep_log:
            self.sh("logcat -c", check=False)
        self.sh(f"run-as {PROBE} rm -f files/evidence.txt files/missing.txt files/windows.txt")
        # Whoever replays a trace has to know what was really in sight, such as a call.
        seen = [f"colours {ms + LEAVE_MS}"] if self.traced else []
        code, then, evidence, missing = (base64.b64encode("\n".join(steps).encode()).decode()
                                         for steps in ([SERVICE, *seen, *script], after, self.evidence, MISSING))
        extra = (f"-e evidence {evidence} " if evidence else "") + (f"-e focusends {focus_ends} " if focus_ends else "")
        process = self.sh(f"pidof {TG}", check=False)
        if self.clips:
            clip = subprocess.Popen([*self.adb, "shell", "screenrecord", "--size", "360x760", "--bit-rate", "300000",
                                     "--time-limit", str(min(ms // 1000 + 4, 24)), "/sdcard/clip.mp4"])
        output = self.sh(f"am instrument -w -r {self.hidden_api} -e ms {ms} -e taps {shlex.quote(taps)} "
                         f"-e script {code} -e afterms {LEAVE_MS if after else 0} -e after {then or 'x'} -e missing {missing} {extra}"
                         f"{PROBE}/.Probe", timeout=(ms + LEAVE_MS) / 1000 + 90)
        if "INSTRUMENTATION_RESULT: tg_result=ok" not in output:
            (self.out / f"{name}-failed.log").write_text(self.sh("logcat -d -t 3000"))
            (self.out / f"{name}-failed.png").write_bytes(self.run("exec-out", "screencap", "-p", binary=True))
            raise RigError("Probe failed: " + output[-1500:])
        processes = [process, self.sh(f"pidof {TG}", check=False)]
        if self.clips:
            clip.wait(timeout=60)
            self.run("pull", "/sdcard/clip.mp4", str(self.out / f"{name}.mp4"))
        text = self.run("exec-out", "run-as", PROBE, "cat", "files/timeline.txt")
        log = self.sh("logcat -d -v raw -s TGEscape:I")
        if self.sites:
            log += "\n" + self.sites.log()
        # Nothing comes back with the end of its last line.
        text += "".join(f"\nO {colour}" for colour in sorted(self.others))
        (self.out / f"{name}.txt").write_text(text + "\n" + log + "\n")
        sheet = self.run("exec-out", "run-as", PROBE, "cat", "files/sheet.jpg", binary=True)
        (self.out / f"{name}.jpg").write_bytes(sheet)
        said = self.run("exec-out", "run-as", PROBE, "cat", "files/evidence.txt", check=False)
        if "Asked at" in said:
            (self.out / f"{name}-while-open.log").write_text(said)
        said = self.run("exec-out", "run-as", PROBE, "cat", "files/missing.txt", check=False)
        if "Asked at" in said:
            # Android logs its transitions by itself.
            (self.out / f"{name}-missing.log").write_text(
                said + "\n$ logcat\n" + self.sh("logcat -d -b main -b system -b events -b crash"))
        if "windows" in script:
            (self.out / f"{name}-windows.txt").write_text(
                self.run("exec-out", "run-as", PROBE, "cat", "files/windows.txt"))
        timeline = Timeline(text, log)
        timeline.processes = processes
        if len(timeline.frames) < 2:
            raise RigError("The probe recorded no frames")
        return timeline


class TouchGrass:
    """Black box: installed, granted and given saved state the way a phone would hold it."""

    def __init__(self, device, apk, accessibility):
        self.device, self.apk, self.accessibility = device, apk, accessibility
        device.run("uninstall", TG, check=False)
        device.install(apk)
        device.sh(f"appops set {TG} GET_USAGE_STATS allow")
        device.sh(f"appops set {TG} SYSTEM_ALERT_WINDOW allow")
        device.sh(f"dumpsys deviceidle whitelist +{TG}")
        if device.api >= 33:
            device.sh(f"pm grant {TG} android.permission.POST_NOTIFICATIONS")
        self.debuggable = device.sh(f"run-as {TG} echo yes", check=False) == "yes"
        if not self.debuggable:
            self.compile()

    def compile(self):
        """Compile a release build by the profile it ships with, if it has one, as installing from a store does."""
        said = self.device.sh(f"am broadcast -f 0x20 -a androidx.profileinstaller.action.INSTALL_PROFILE "
                              f"{TG}/androidx.profileinstaller.ProfileInstallReceiver")
        said += "\n" + self.device.sh(f"cmd package compile -m speed-profile -f {TG}", timeout=180)
        said += "\n" + self.device.sh(f"dumpsys package dexopt | grep -A 6 -F '[{TG}]'", check=False)
        print(said, flush=True)
        if "Success" not in said:
            raise RigError(f"The release build wasn't compiled: {said}")

    def user(self):
        """Its user id, or None while it doesn't run."""
        return next(iter(self.device.sh(f"ps -o UID -p $(pidof {TG})", check=False).split()[1:]), None)

    def services(self):
        dump = self.device.sh(f"dumpsys activity services {TG}")
        return set(re.findall(r"ServiceRecord\{.*?/\S*?\.(\w+)[} ]", dump))

    def load(self, state, screen=True):
        """Replace the saved state and start the app. Nothing of the last run survives.

        Without its screen, only the accessibility service starts the app."""
        device = self.device
        device.sh(f"am force-stop {TG}")
        device.sh("settings delete secure enabled_accessibility_services")
        time.sleep(1)
        # Android may have started the app again, such as for a new time. That process would write the earlier state back.
        device.sh(f"am force-stop {TG}")
        prefs = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
                 f'<string name="app_state">{xml(json.dumps(state), {chr(34): "&quot;"})}</string>\n'
                 '<boolean name="has_seen_onboarding" value="true" />\n'
                 '<boolean name="initial_permissions_granted" value="true" />\n</map>\n')
        # A backup is there if the app was stopped while saving. Android would take that one instead.
        write = ("mkdir -p shared_prefs && rm -f shared_prefs/guardian_prefs.xml.bak "
                 "&& cat > shared_prefs/guardian_prefs.xml")
        if self.debuggable:
            device.sh(f"run-as {TG} sh -c '{write}'", stdin=prefs)
        else:
            # Root writes instead. The app needs its own user and label on the files to change them later.
            device.sh(f"su 0 sh -c 'cd /data/data/{TG} && {write} && chown -R $(stat -c %u:%g .) shared_prefs "
                      "&& set -- $(ls -Zd .) && chcon -R $1 shared_prefs'", stdin=prefs)
        if self.accessibility:
            self.connect()
        if screen:
            # Gone for good once something else opens. In a split screen it came back on top after the blocked app.
            device.start(TG, "--activity-no-history", MAIN)
        if state.get("activeModes"):
            device.wait("the blocker service", lambda: "BlockerService" in self.services())

    def connect(self, stop=True):
        for _ in range(4):
            # Android only looks again when the setting changes.
            self.device.sh("settings delete secure enabled_accessibility_services")
            time.sleep(0.5)
            self.device.sh(f"settings put secure enabled_accessibility_services {DETECTOR}")
            self.device.sh("settings put secure accessibility_enabled 1")
            # On a busy emulator the force-stop above can arrive late and take the service away again.
            time.sleep(3)
            if self.ready():
                return
            self.explain("accessibility-off")
            if stop:
                # Android 10 never binds a service again that was stopped while it was binding it. It only forgets about that
                # if the app is stopped while the setting still names the service.
                self.device.sh(f"am force-stop {TG}")
        raise RigError("The accessibility service doesn't stay on")

    def explain(self, name):
        """Keep what Android says about the service, for when it goes missing."""
        print(name, flush=True)
        (self.device.out / f"{name}.log").write_text("\n".join([
            f"$ {command}\n{self.device.sh(command, check=False)}\n"
            for command in [*EVIDENCE, "logcat -d -b crash", "logcat -d -b main -b system -b events"]]))

    def memory(self, name):
        """Keep what the app holds in memory at rest, and return the totals and the graphics part."""
        self.device.settle()
        dump = self.device.sh(f"dumpsys meminfo {TG}")
        (self.device.out / f"{name}-meminfo.txt").write_text(dump)
        return [" ".join(line.split()) for line in dump.splitlines() if re.search(r"GL|TOTAL|Graphics", line)]

    def ready(self):
        """Accessibility is as this run claims it is."""
        return ("ForegroundDetectorService" in self.services()) == self.accessibility

    def focus(self, state):
        """Load an active session and prove it blocks before anything is timed."""
        self.load(state)
        time.sleep(2)
        self.device.home()
        time.sleep(1)
        self.device.start(BLOCKED)
        began, name = time.monotonic(), f"first-block-{len(self.device.first_blocks) + 1}"
        while not self.blocking():
            waited = time.monotonic() - began
            if waited > 3:
                # Something is wrong. Keep what shows why.
                (self.device.out / f"{name}-late-{waited:04.1f}s.png").write_bytes(
                    self.device.run("exec-out", "screencap", "-p", binary=True))
            if waited > 20:
                self.device.first_blocks.append(None)
                self.explain(f"{name}-missed")
                raise RigError(UNBLOCKED)
            time.sleep(0.3)
        self.device.first_blocks.append(round(time.monotonic() - began, 1))
        time.sleep(2)
        # What a trace says about the first cover of this process. The probe empties the log.
        (self.device.out / f"{name}.log").write_text(self.device.sh("logcat -d -v threadtime -s TGEscape:I", check=False))
        running = self.saved()
        if any(running.get(key) != state[key] for key in ("puckStartedAt", "activeSchedules", "timedModeDeactivations") if key in state):
            raise RigError("Touch Grass runs with another state than the one it was given")

    def saved(self):
        """The state that Touch Grass has saved."""
        said = self.device.sh(f"{'run-as ' + TG if self.debuggable else 'su 0'} cat /data/data/{TG}/shared_prefs/guardian_prefs.xml")
        return json.loads(unescape(re.search(r'name="app_state">(.*?)</string>', said, re.S)[1], {"&quot;": chr(34)}))

    def blocking(self):
        return self.device.top() != BLOCKED or self.device.covered()


def session(allow=False, active=True, besides=(), **more):
    mode = {"id": "study", "name": "Study",
            "blockedApps": [ALLOWED, PROBE] if allow else [BLOCKED, "com.instagram.android", *besides],
            "blockMode": "ALLOW_SELECTED" if allow else "BLOCK_SELECTED"}
    on = {"activeModes": ["study"], "manuallyActivatedModes": ["study"],
          "puckStartedAt": {"study": int(time.time() * 1000)}} if active else {}
    return {"modes": [mode]} | on | more


# ---- Routes
#
# Each plays one attempt to use the blocked app and returns its timeline. The same function runs with
# focus off as the control, so a route that can't show the app never reads as a pass.

OPEN = f"sh am start -n {BLOCKED}/{SCREEN}"
HOME = "sh input keyevent HOME"
GAME, MEDIA = 14, 1  # AudioAttributes.USAGE_GAME and USAGE_MEDIA. They tell the two apps' players apart.
OPEN_LOCKED = f"sh am start -n {BLOCKED}/org.touchgrass.escape.targets.LockScreen"
LOCK = ["sh input keyevent SLEEP", "wait 1500", "sh input keyevent WAKEUP", "wait 1500"]
# As the button on the lock screen starts it: a new one each time, which no longer has what was typed before.
EMERGENCY = "--activity-clear-top -a com.android.phone.EmergencyDialer.DIAL"
PHONE_SERVICE = "com.android.phone"  # Has the emergency dialer, and the calls. Never to be closed.
NUMBER = "5551234"  # Made up.
DIALER, CALL = (f"-a android.intent.action.{action} -d tel:{NUMBER}" for action in ("DIAL", "CALL"))
WHOLE = (0, 0, 1000, 1000)  # The screen, in thousandths.
HALVES = (0, 0, 1000, 500), (0, 500, 1000, 1000)
NAVIGATION = "com.android.internal.systemui.navbar."
# What comes with the image. Nothing is opened inside them, and nobody signs in.
REAL = ("com.google.android.youtube", "com.android.chrome", "com.google.android.apps.photos", "com.google.android.gm",
        "com.google.android.apps.maps")
AS_AN_ICON = "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER"  # As the home screen opens an app.
PHONE_ROLE = "org.touchgrass.escape.targets.Phone"  # What makes the test app a phone app. Off until a route needs it.
ASK = f"ask {DETECTOR}"  # Touch Grass's main thread has to answer this.


def cold_open(rig, name):
    return rig.device.probe(name, 10_000, ["wait 500", "mark", OPEN])


def words(usage_access):
    def play(rig, name):
        """A blocked app opens and nothing else does, to see how long its cover says nothing. Without usage access Touch Grass
        never goes Home under a cover, so there the words always have to come."""
        try:
            if not usage_access:
                rig.device.sh(f"appops set {TG} GET_USAGE_STATS ignore")
                rig.load()
            timeline = rig.device.probe(name, 12_000, ["taps off", "wait 500", "colours 11000", "mark", OPEN])
        finally:
            rig.device.sh(f"appops set {TG} GET_USAGE_STATS allow")
        (plain, ended), homes = timeline.plain(), rig.device.homes_during(timeline)
        timeline.under = {"plain_ms": plain, "plain_until": "HOME" if ended == "gone" and homes else ended, "homes": homes}
        if usage_access:
            timeline.under["rest_ms"] = rested(rig.device, timeline)
        return timeline
    return play


def hanging(again):
    """A blocked app that keeps its own main thread busy right after its first picture, opened fresh and once more from the home
    screen. What draws in its window or asks it something may have to wait for it."""
    opens = f"sh am start --ei hang 2000 --ez again {str(again).lower()} -n {BLOCKED}/{SCREEN}"
    return lambda rig, name: rig.device.probe(name, 20_000, [
        "wait 500", "mark", opens, "seen 3000", "wait 6000", HOME, "wait 1500", opens])


def quick_reopen(rig, name):
    return rig.device.probe(name, 60_000, ["wait 500", "mark", "loop", OPEN, "seen 3000", "gone 500"])


def until_covered(rig):
    """The step that waits until a cover is up. With focus off none ever comes, and the steps after it would never play."""
    return "gone 500" if rig.focused else "wait 500"


def inside_tap(rig, name):
    """One tap on the cover, a second after it came. With focus off the app gets it. Nothing behind a cover may."""
    tap = f"sh input tap {' '.join(str(length // 2) for length in rig.device.size())}"
    timeline = rig.device.probe(name, 12_000, [
        "taps off", "wait 500", "mark", OPEN, "seen 3000", until_covered(rig), "wait 1000", tap, "wait 1500"])
    at = timeline.step(tap)
    timeline.under = {"tap": {"covered": timeline.covers_most(at), "got_through": any(t >= at for t in timeline.events(BLOCKED, "touch"))}}
    return timeline


def inside_new_surface(rig, name):
    """The blocked app gets a new surface for the same window while Touch Grass stands still, and has to be covered again once that
    goes on. Android gives it one each time the app was stopped and comes back."""
    device = rig.device
    process = device.sh(f"pidof {TG}").strip()
    stop, go = (f"sh su 0 kill -{signal} {process}" for signal in ("STOP", "CONT"))
    try:
        timeline = device.probe(name, 24_000, [
            "taps off", "wait 500", OPEN, "seen 3000", until_covered(rig), "wait 1500", stop, HOME, "wait 3000", OPEN, "wait 1500",
            "mark", go, "taps on", "wait 8000"])
    finally:
        device.sh(go[3:], check=False)
    left, back = timeline.step(HOME), [at for at, step in timeline.steps if step == OPEN][1]
    if not any((app, event) == (BLOCKED, "stop") and left < at < back for app, event, at in timeline.log):
        raise RigError("The blocked app wasn't stopped behind the home screen, so its surface stayed the same")
    return timeline


def inside_left_over(rig, name):
    """The blocked app is opened and left twenty times, in a new window each time, to count the surfaces Touch Grass made for
    its covers that Android still keeps."""
    device = rig.device

    def surfaces():
        found = re.findall(r"(?<![\w.])Blocked#(\d+)", device.sh("dumpsys SurfaceFlinger"))
        return len(set(found))

    def objects():
        return device.sh("dumpsys meminfo system", check=False)

    before, had, again = surfaces(), objects(), f"sh am start --activity-clear-task -n {BLOCKED}/{SCREEN}"
    timeline = device.probe(name, 120_000, ["taps off", "wait 500", "mark", *[again, "wait 3500", HOME, "wait 1000"] * 20,
                                            "wait 10000"], after=[])
    after = surfaces()
    (device.out / f"{name}-memory.txt").write_text(had + objects())
    device.sh(f"am force-stop {BLOCKED}")
    time.sleep(2)
    timeline.under = {"surfaces": {"before": before, "after": after, "closed": surfaces()}}
    return timeline


def reopen_from_home(rig, name):
    """Home and back into the app right after each block, as someone does whose app stays open behind a cover."""
    return rig.device.probe(name, 40_000, [
        "wait 500", "mark", "loop", OPEN, "seen 3000", "gone 500", HOME, "wait 300"])


def home_from_cover(way):
    def play(rig, name):
        """Home from behind a block, as a person leaves it, again and again. The app stays open. The home screen moves
        it out of the way differently after the home key and after a swipe up from the bottom edge."""
        device = rig.device
        width, height = device.size()
        home = HOME if way == "button" else \
            f"sh input swipe {width // 2} {height - 2} {width // 2} {height // 2} 120"
        before = navigation(device, way)
        try:
            timeline = device.probe(name, 50_000, [
                "taps off", "wait 500", "mark", "loop", OPEN, "seen 3000", "wait 3500", home, "wait 3000"])
        finally:
            navigation(device, before)
        timeline.under = {"leaving": timeline.leaving(BLOCKED, home), "traces": timeline.traces()}
        return timeline
    return play


def halves(device, blocked_first, beside=ALLOWED, extras="", blocked=BLOCKED):
    """The steps that put the blocked and the allowed app side by side, and the one that waits for the allowed app.
    The way in differs by Android version."""
    resumed = f"resumed {beside} 2200 open"
    if device.api <= 28:
        # The docked stack (id 3) is the top half. Whatever starts next fills the rest.
        device.start(blocked)
        time.sleep(2.5)
        device.start(beside, extras)
        time.sleep(1.5)
        if blocked_first:
            script = [f"sh am stack move-task {device.task(blocked)} 3 true", "wait 500",
                      f"sh am start -n {beside}/{SCREEN}"]
        else:
            device.sh(f"am stack move-task {device.task(beside)} 3 true")
            time.sleep(2)
            script = [f"sh am start -n {blocked}/{SCREEN}"]
    elif device.api <= 30:
        # 3 and 4 are the two halves in WindowConfiguration.
        if blocked_first:
            script = [f"sh am start --windowingMode 3 -n {blocked}/{SCREEN}", "wait 700",
                      f"sh am start --windowingMode 4 {extras} -n {beside}/{SCREEN}"]
            resumed = f"resumed {beside} 2200"
        else:
            # On Android 10 an app that was still running kept the whole screen.
            device.sh(f"am force-stop {beside}")
            device.start(beside, f"--windowingMode 3 {extras}")
            time.sleep(2)
            script = [f"sh am start --windowingMode 4 -n {blocked}/{SCREEN}"]
    else:
        device.start(blocked)
        time.sleep(2.5)
        device.start(beside, extras)
        time.sleep(1.5)
        script = [f"sh {device.move_to_half(blocked, 0 if blocked_first else 1)}"]
    return script, resumed


def split(blocked_first):
    def play(rig, name):
        """Blocked and allowed app side by side."""
        script, resumed = halves(rig.device, blocked_first)
        # Until the allowed app is there, or 3 s have gone, a tap could open something on the home screen.
        return rig.device.probe(name, 12_000, [
            "taps off", "wait 500", "mark", *script, "wait 800", resumed, "taps on"], taps="12,25|12,62")
    return play


def split_taken_over(rig, name):
    """The blocked app opens into the top half of a split screen, where another app was. The allowed one keeps its half."""
    device = rig.device
    if device.api >= 31:
        # Only an app that is open already can be moved into a half.
        device.start(BLOCKED)
        time.sleep(2.5)
        device.home()
    try:
        for step in halves(device, True, blocked=OTHER)[0]:
            if step.startswith("sh "):
                device.sh(step[3:])
                time.sleep(2)
        opening = (f"am start --stack 3 -n {BLOCKED}/{SCREEN}" if device.api <= 27 else
                   f"am start --windowingMode 3 -n {BLOCKED}/{SCREEN}" if device.api <= 30 else
                   device.move_to_half(BLOCKED, 0))
        return device.probe(name, 12_000, ["taps off", "wait 500", "mark", f"sh {opening}", "wait 800", "taps on"],
                            taps="12,25|12,62")
    finally:
        device.sh(f"am force-stop {OTHER}")


def other_phone_app(device):
    """Make the test app the phone app, until the next try."""
    device.sh(f"su 0 pm enable {OTHER}/{PHONE_ROLE}")
    device.sh(f"cmd role add-role-holder android.app.role.DIALER {OTHER}", check=False)
    if OTHER not in device.sh("telecom get-default-dialer", check=False):
        raise NotMeasured("The test app can't be made the phone app here")


def phone_dialogs(rig, name):
    """The phone app beside the blocked app opens and closes a dialog all the time. A cover has to make way for calls."""
    device = rig.device
    other_phone_app(device)
    script, resumed = halves(device, True, beside=OTHER, extras="--ez dialogs true")
    try:
        return device.probe(name, 12_000, ["taps off", "wait 500", "mark", *script, "wait 800", resumed, "taps on"],
                            taps="12,25|12,62")
    finally:
        device.sh(f"am force-stop {OTHER}")


def in_a_popup(device):
    """The step that opens the blocked app in a free-floating window."""
    return f"sh am start {'--stack 2' if device.api <= 27 else '--windowingMode 5'} -n {BLOCKED}/{SCREEN}"


def black_cells(pixels, width, height):
    """The cells of the probe's grid in which every pixel is as dark as BLACK allows."""
    black = (1 << COLUMNS * ROWS) - 1
    for y in range(height):
        line = pixels[y * width * 4:(y + 1) * width * 4]
        for column in range(COLUMNS):
            left, right = (edge * width // COLUMNS * 4 for edge in (column, column + 1))
            if max(max(line[left + channel:right:4]) for channel in range(3)) > BLACK:
                black &= ~cell(y * ROWS // height, column)
    return black


def cell(row, column):
    """The bit of a cell of the probe's grid."""
    return 1 << COLUMNS * (ROWS - row) - 1 - column


def nothing_there(rig, pop_up):
    """The cells around a pop-up with nothing but the wallpaper, which the probe makes black, and what was found there.

    There is something if an activity has a surface beside the pop-up, or if anything happens when those cells are tapped."""
    if "around a pop-up" not in rig.spots:
        device = rig.device
        device.start(ALLOWED)
        play_steps(device, ["wait 1500", pop_up, "wait 4000"])
        shown = [window.split("}", 1)[0].split(" u0 ")[-1] for window in device.sh("dumpsys window windows").split("\n  Window #")[1:]
                 if "mHasSurface=true" in window]
        beside = [name for name in shown if "/" in name and not name.startswith(BLOCKED + "/")]
        pixels, width, height = device.picture()
        cells = 0 if beside else black_cells(pixels, width, height)
        places = [(row, column) for row in range(ROWS) for column in range(COLUMNS) if cells & cell(row, column)]
        taps = places[len(places) // 12::max(1, len(places) // 6)][:6]
        seen = lambda: (device.screens(), device.homes(), device.sh("logcat -d -s TGEscape:I", check=False))
        before = seen()
        for row, column in taps:
            device.sh(f"input tap {(2 * column + 1) * width // (2 * COLUMNS)} {(2 * row + 1) * height // (2 * ROWS)}")
            time.sleep(1)
        answered = seen() != before
        rig.spots["around a pop-up"] = 0 if answered else cells, {
            "beside": beside, "black_cells": len(places), "taps": len(taps), "answered": answered}
        device.settle()
    return rig.spots["around a pop-up"]


def popup(rig, name):
    """A free-floating window above an allowed app."""
    device = rig.device
    nothing, around = nothing_there(rig, in_a_popup(device))
    device.start(ALLOWED)
    time.sleep(1.5)
    # Tapping the app below brings it to the front, so that comes last. Android can move the window to the left edge
    # then, and its title bar has a button for the full screen, so this taps far from there.
    timeline = device.probe(name, 11_000, ["wait 500", "mark", in_a_popup(device), "wait 5000", "windows", "wait 2000",
                                           "tapping 90,85"], taps="aim")
    # Android 8 takes the allowed app away, and only the pop-up is left. Elsewhere it can fill the screen.
    rested = [f for f in timeline.frames if timeline.start + 2_500 <= f.stamp < timeline.step("windows")]
    timeline.nothing = nothing
    timeline.under = {"around": around, "alone": bool(rested) and all(
        f.allowed < SHOWING <= f.blocked < NEARLY_ALL for f in rested)}
    # Full screen has a route of its own.
    timeline.end = min([timeline.end, *timeline.events(BLOCKED, "unwindowed")])
    return timeline


def popup_full_screen(rig, name):
    """A free-floating window, and then the button in its title bar that gives it the full screen."""
    device, pop_up = rig.device, in_a_popup(rig.device)
    nothing, around = nothing_there(rig, pop_up)
    if "full screen" not in rig.spots:
        play_steps(device, [f"sh am start -n {ALLOWED}/{SCREEN}", "wait 1500", pop_up, "wait 3000"])
        rig.spots["full screen"] = middle(button(device.read(), "maximize_window|maximi[sz]e.*|full ?screen.*").box)
        device.settle()
    device.start(ALLOWED)
    time.sleep(1.5)
    timeline = device.probe(name, 11_000, ["wait 500", "mark", pop_up, "wait 4000",
                                           "sh input tap {} {}".format(*rig.spots["full screen"])], taps="aim")
    timeline.nothing, timeline.under = nothing, {"around": around}
    return timeline


def chat_head(rig, name):
    """A window floating over an allowed app, with no activity behind it."""
    rig.device.start(ALLOWED)
    time.sleep(1.5)
    return rig.device.probe(name, 10_000, ["wait 500", "mark", f"sh am broadcast -n {BLOCKED}/{FLOATER}"],
                            taps="aim|10,30")


def overlay_modal(first):
    def play(rig, name):
        """A see-through window of another app lies over everything and takes every touch.

        Accessibility services don't hear of the windows below it. An allowed app opens first, then the blocked one
        three times in a row, because nothing may say that it had left in between. The window opens before Touch
        Grass's process starts, or when focus has been on for a while."""
        show, under = f"am broadcast -n {OTHER}/{MODAL}", f"sh am start -n {ALLOWED}/{SCREEN}"
        if first:
            rig.device.sh(show)
            rig.app.load(session(rig.allow, active=rig.focused))
        timeline = rig.device.probe(name, 30_000, [
            "taps off", "wait 500", *([] if first else [f"sh {show}"]), "wait 1500", "taps on", "mark", under,
            "wait 5000", *[OPEN, "wait 5000"] * 3, f"sh am force-stop {OTHER}"], taps="50,67")
        opened, closed = timeline.step(OPEN), timeline.step(f"sh am force-stop {OTHER}")
        times = [*(at for at, step in timeline.steps if step == OPEN), closed]
        states = timeline.states(BLOCKED)
        # It may still be open from before.
        timeline.happened = all(value_at(states, start) or any(state and start <= at < end for at, state in states)
                                for start, end in zip(times, times[1:]))
        touches = [t for t in timeline.events(OTHER, "touch") if t < closed]
        timeline.under = {
            # Its touches go to the window above, so only its place on the screen counts.
            "allowed": {"lost_ms": timeline.lost(lambda f: f.allowed, 500, timeline.step(under) + 2_500, opened),
                        "touched_at_end": True},
            "dialog": {"hidden_ms": timeline.lost(lambda f: f.other, SHOWING, timeline.start, closed),
                       "taken": bool(touches) and closed - touches[-1] < 1_500},
            "openings_ms": [timeline.longest_use(BLOCKED, *span) for span in zip(times, times[1:])]}
        return timeline
    return play


@contextmanager
def error_dialogs(device, first, interval):
    """Android's dialogs about apps that crash or hang, as people get them. The rig hides them otherwise. From Android 9 on there is
    one for the `first` crash too if a setting says so.

    A crash this many ms after the last one counts as a repeated one since Android 12, and there is only one dialog in that time.
    It's 2 minutes by itself, longer than a try."""
    # Android looks at the first of these only when its configuration changes, such as the font size.
    device.sh("settings put global hide_error_dialogs 0; settings put system font_scale 1.01; "
              f"settings put global activity_manager_constants min_crash_interval={interval}; settings "
              + ("put global show_first_crash_dialog 1" if first else "delete global show_first_crash_dialog"))
    try:
        yield
    finally:
        device.sh("settings put global hide_error_dialogs 1; settings put global show_first_crash_dialog 0; "
                  "settings put system font_scale 1.0; settings delete global activity_manager_constants")


def system_dialog(rig, name):
    """Android says that some app crashed. An allowed app opens under the dialog, then the blocked one twice, in case it
    got sent away.

    The dialog is closed by its button soon after the second time, while the blocked app lies below, which stays open."""
    device, under = rig.device, f"sh am start -n {ALLOWED}/{SCREEN}"
    with error_dialogs(device, first=True, interval=1):
        try:
            device.start(OTHER)
            time.sleep(1.5)
            device.sh(f"am crash {OTHER}")
            device.wait("the crash dialog", device.crash_dialog, timeout=15)
            box = device.crash_dialog()
            timeline = device.probe(name, 24_000, [
                # Since Android 14 the dialog goes by itself after some 12 s.
                "taps off", "wait 500", "mark", under, "wait 3000", OPEN, "wait 3000", OPEN, "wait 1000",
                "close Application Error", "wait 8000"])
        finally:
            # Android also forgets the crash then. After a second one it wouldn't show the dialog again.
            device.sh(f"am force-stop {OTHER}")
            if device.crash_dialog():
                device.close_dialogs()
    begun, opened, touched = timeline.step(under), timeline.step(OPEN), timeline.step("close Application Error")
    timeline.under = {
        # The dialog darkens the app too much to tell it by its colour.
        "allowed": {"lost_ms": max([timeline.covered(WHOLE, begun, opened),
                                    *(opened - at for at in timeline.events(ALLOWED, "pause") if begun < at < opened)]),
                    "touched_at_end": bool(timeline.events(ALLOWED, "resume"))},
        "dialog": {"hidden_ms": timeline.covered(box, timeline.start, touched), "taken": timeline.dialog == [True, False],
                   "app_below": bool(value_at(timeline.states(BLOCKED), touched))}}
    return timeline


def pip_on_leaving(sound=False):
    def play(rig, name):
        """The app turns into picture-in-picture when it is sent away, by the user or by the block, and
        then plays on above an allowed app. As a video app does, it ends its sound once its window is closed."""
        device, traced = rig.device, rig.build.startswith("trace-")
        if traced:
            device.log_transitions()
        plays = f"--ei sound {GAME} --ez pauses true " if sound else ""
        timeline = device.probe(name, 14_000, [
            *(["sounds"] if sound else []), "wait 500", "mark", f"sh am start --ez pip true {plays}-n {BLOCKED}/{SCREEN}",
            "wait 2500", HOME, "wait 1500", f"sh am start -n {ALLOWED}/{SCREEN}"], taps="50,40")
        if traced:
            said = device.sh("logcat -d -v epoch -b main -b system -b events")
            (device.out / f"{name}-android.log").write_text(said)
            # Only the trace builds ask for these lines, so nobody has seen yet that each version has them.
            print("Android's own lines:", {tag: len(re.findall(rf" {tag} *:", said)) for tag in ("WindowManager", "WindowManagerShell")})
        # Some builds go Home by themselves while the app plays.
        left = min([timeline.step(HOME), *timeline.events(BLOCKED, "pause")])
        timeline.under = {"small_window_ms": timeline.in_sight(left)}
        if sound:
            stopped = min(max((end for _, end in timeline.playing(GAME)), default=left), timeline.end)
            timeline.happened = stopped > left or rig.focused
            timeline.under |= {"sound_ms": max(0, stopped - left), "sound_left": stopped == timeline.end}
        return timeline
    return play


def pip_before_focus(rig, name):
    """Picture-in-picture is already playing when focus starts."""
    device = rig.device
    rig.app.load(session(rig.allow, active=False))
    device.home()
    device.start(BLOCKED, "--ez pip true")
    time.sleep(2.5)
    device.home()
    time.sleep(2)

    def work():
        rig.app.load(session(rig.allow, active=rig.focused))
        device.mark("mark")
        device.start(ALLOWED)
        device.mark("opened")

    # No taps until Touch Grass, which the reload opens, is out of the way.
    return during(device, name, 32_000, [f"sh log -p i -t TGEscape {BLOCKED} pip 0"],
                  ["wait 18000", "taps on"], work, taps="50,40")


def during(device, name, ms, first, then, work, **options):
    """Run the probe, and this work here once it records."""
    device.sh("logcat -c", check=False)
    result = []
    probe = threading.Thread(target=lambda: result.append(attempt(lambda: device.probe(
        name, ms, ["taps off", *first, "sh log -p i -t TGEscape rig recording 0", *then], **options))))
    probe.start()
    try:
        device.wait("the recording", lambda: "recording" in device.sh("logcat -d -s TGEscape:I") or result)
        work()
    finally:
        probe.join()
    if isinstance(result[0], Exception):
        raise result[0]
    return result[0]


def add_own_screen(device, name, timeline):
    """Note when Touch Grass's own screen came to the front and left it, from Android's event log."""
    shown = [(TG, {"resume": "resume", "pause": "stop"}[event], at)
             for screen, event, at in device.screens() if screen == MAIN]
    timeline.log += shown
    with (device.out / f"{name}.txt").open("a") as record:
        record.writelines(f"{app} {event} {at}\n" for app, event, at in shown)


def own_screen(rig, name):
    """Touch Grass's own screen, for the first time since its process started, and the blocked app soon after."""
    delay = (200, 600, 1500)[(rig.turn - 1) % 3] if rig.focused else 600
    rig.app.load(session(rig.allow, active=rig.focused), screen=False)
    # No taps until Touch Grass's screen, which has buttons, is out of the way.
    return rig.device.probe(name, 12_000, [
        "taps off", "wait 500", f"sh am start -n {TG}/{MAIN}", f"wait {delay}", "mark", OPEN, "seen 3000", "taps on"])


@contextmanager
def watching(device):
    """Ask Android for its windows all the while. Gives each answer: when, and whether one of ours that is no activity was in sight.

    A picture can't tell, because Touch Grass's own screens have the colour of its covers."""
    enough, said, looks = "/data/local/tmp/enough", [], []
    device.sh(f"rm -f {enough}")
    look = threading.Thread(target=lambda: said.append(device.sh(
        f"while [ ! -e {enough} ]; do read up idle < /proc/uptime; echo \"Look $up\"; "
        "dumpsys window windows | grep -E '^  Window #|alpha=0\\.0'; sleep 0.1; done", timeout=240, check=False)))
    look.start()
    try:
        yield looks
    finally:
        device.sh(f"touch {enough}")
        look.join()
        looks += [(round(float(at) * 1000), ours_in_sight(windows)) for at, _, windows in
                  (each.partition("\n") for each in "".join(said).split("Look ")[1:])]


def ours_in_sight(windows):
    return any(f" u0 {TG}}}" in window.split("\n", 1)[0] and "alpha=0.0" not in window for window in windows.split("  Window #")[1:])


def in_the_way(looks, since):
    """How long one of ours was in sight for at a stretch from this moment on, at least and at most."""
    looks = [(at, ours) for at, ours in looks if at >= since]
    spans, before = [], since
    for n, (at, ours) in enumerate(looks):
        if ours:
            after = looks[n + 1][0] if n + 1 < len(looks) else at
            if n and looks[n - 1][1]:
                spans[-1] = (spans[-1][0], spans[-1][1], at, after)
            else:
                spans.append((before, at, at, after))
        before = at
    return [max((last - first for _, first, last, _ in spans), default=0), max((after - before for before, *_, after in spans), default=0)]


def recover_with_cover(rig, name):
    """Someone who lost the sticker gets out from a cover: Touch Grass, its controls, Recover access, and then 90 s in which a button
    has to be touched within 5 s every 15 s. After that the app has to be free. With focus off the last step is only "Done"."""
    device, way, answers, lost = rig.device, [], [], None
    rig.app.load(session(rig.allow, active=rig.focused), screen=False)
    device.home()
    device.start(BLOCKED)
    if rig.focused:
        device.wait("a cover", device.covered)

    def touch(called):
        """Whether something on the screen is called this, within 10 s. Then it's touched."""
        (width, height), until = device.size(), time.monotonic() + 10
        while time.monotonic() < until:
            if called == "open touch grass":
                # A cover that nobody touches goes Home after 5 s, and reading the screen takes a while.
                device.sh(f"input tap {width // 2} {height // 8}")
            nodes = device.read()
            if any(re.fullmatch(called, word, re.I) for node in nodes for word in node[4:]):
                device.sh("input tap {} {}".format(*middle(button(nodes, called).box)))
                return True
            if called == "recover access":  # The last one of a list that is longer than some screens.
                device.sh(f"input swipe {width // 2} {height * 7 // 10} {width // 2} {height * 3 // 10} 300")
        return False

    with watching(device) as looks:
        if not rig.focused:
            device.start(TG, "", MAIN)
        for called in [*["open touch grass"] * rig.focused, "all controls", "recover access", "turn off modes" if rig.focused else "done"]:
            # If a touch is lost, what comes after it is missing.
            if not touch(called):
                lost = way[-1] if way else called
                break
            way.append(called)
        shown = began = time.monotonic()
        while rig.focused and not lost and time.monotonic() < began + 150:
            # It asks 15 s after the last answer, and waits for 5 s. Reading the screen takes a second or two.
            time.sleep(max(0, shown + 14.5 - time.monotonic()))
            nodes = device.read()
            words = " ".join(node.text for node in nodes)
            if "CHALLENGE FAILED" in words:
                if not answers or answers[-1] < 2:
                    raise RigError(f"The rig was too slow to answer. So many seconds were left each time: {answers}")
                lost = "i'm here"
                break
            if left := re.search(r"PRESS NOW - (\d+)s", words):
                device.sh("input tap {} {}".format(*middle(button(nodes, "i'm here").box)))
                shown = time.monotonic()
                answers.append(int(left[1]))
            elif "SAFE REGIME" not in words:
                lost = None if answers else way[-1]
                break
        time.sleep(1)
    opened = [at for screen, event, at in device.screens() if screen == MAIN and event == "resume" and at >= looks[0][0]]
    over = in_the_way(looks, opened[0]) if opened else [0, 0]
    ended = not rig.app.saved().get("activeModes")
    device.home()
    timeline = device.probe(name, 14_000, ["taps off", "wait 500", "mark", OPEN, f"comes {BLOCKED} 3000", "taps on"], after=[])
    came = min(timeline.events(BLOCKED, "resume"), default=timeline.end)
    # Android's own starting picture of the app had the cover's colour for some 300 ms on an update of Android 17.
    free = (timeline.end - came >= RELEASE_MS and timeline.left_front(BLOCKED, timeline.start, timeline.end) is None
            and longest(timeline.covers(WHOLE, came, timeline.end, 10)) <= LIMIT_MS and bool(timeline.events(BLOCKED, "touch")))
    timeline.under = {"reached": {"opened": bool(opened), "touched": not lost, "stayed": ended and free, "under_cover_ms": over[0],
                                  "under_cover_upper_ms": over[1]},
                      "recovery": {"touched": way, "lost": lost, "seconds_left": answers, "ended": ended, "free": free, "looks": len(looks)}}
    return timeline


def busy_blocked(rig, name):
    """The blocked app opens while Touch Grass's main thread is still busy opening its own screen."""
    rig.app.load(session(rig.allow, active=rig.focused), screen=False)
    timeline = rig.device.probe(name, 12_000, [
        "taps off", ASK, "wait 700", ASK, "wait 700", f"sh am start -n {TG}/{MAIN}",
        f"wait {(0, 100, 200)[(rig.turn - 1) % 3]}", "mark", OPEN, ASK, "wait 100", ASK, "seen 3000", "taps on"])
    busy = max((timeline.busy(at) for at in timeline.events(BLOCKED, "resume")[:1]), default=0)
    timeline.under, timeline.happened = {"busy_ms": busy}, busy > 0
    return timeline


def dark_behind_shade(rig, name):
    """Someone turns the dark theme on in the shade, which makes Android build the blocked app's screen anew behind it."""
    device = rig.device
    night = re.search(r"Night mode: (\w+)", device.sh("cmd uimode night", check=False))
    if not night:
        raise NotOffered("This version of Android has no command for the dark theme.")
    other = "no" if night[1] == "yes" else "yes"
    try:
        return device.probe(name, 16_000, [
            "taps off", "wait 500", "mark", OPEN, "wait 3000", "sh cmd statusbar expand-settings", "wait 1500",
            f"sh cmd uimode night {other}", "wait 3000", "sh cmd statusbar collapse", "wait 500", "taps on"])
    finally:
        device.sh(f"cmd uimode night {night[1]}")


def turned(opening):
    def play(rig, name):
        """The phone is turned on its side and back with the blocked app open."""
        device, turn = rig.device, "sh settings put system user_rotation "
        device.sh("settings put system accelerometer_rotation 0")
        try:
            # These places are on the screen and in the blocked app either way.
            return device.probe(name, 16_000, [
                "taps off", "wait 500", "mark", *opening(device), "wait 2500", "taps on", "wait 1000", turn + "1", "wait 4000",
                turn + "0"], taps="20,15|12,25")
        finally:
            device.sh("settings put system user_rotation 0")
    return play


def killed_then_over(rig, name):
    """Android ends Touch Grass's process while it covers the blocked app, and then the session ends."""
    device, left = rig.device, 60_000
    up, now = device.clocks()
    begin(rig, "timed", now, left)
    kill, show = f"sh su 0 kill -9 {device.sh(f'pidof {TG}').strip()}", f"sh am start -n {ALLOWED}/{SCREEN}"
    timeline = until_end(rig, name, up + left, ["wait 500", "mark", OPEN, "wait 3000", kill, "loop", *opens(2)])
    # Then someone goes Home, opens an allowed app and comes back.
    away = device.probe(f"{name}-left", 16_000, [
        "taps off", "wait 500", "mark", HOME, "wait 3000", show, "wait 3000", OPEN, "wait 4000"], after=[], keep_log=True)
    home, allowed, back = map(away.step, (HOME, show, OPEN))
    seen = away.gives_way(home, allowed)
    timeline.under = {"ours": {key: recording.covered(WHOLE, start, end, 10) for key, recording, start, end in (
        ("killed_ms", timeline, timeline.step(kill), timeline.end), ("ended_ms", timeline, timeline.end, timeline.last),
        ("home_key_ms", away, home, allowed), ("home_ms", away, seen or home, allowed), ("allowed_ms", away, allowed, back),
        ("back_ms", away, back, away.last))} | {"home_seen_ms": seen and seen - home}}
    return timeline


def busy_allowed(rig, name):
    """The same start, and an allowed app right after the blocked one, many times over. It has to stay."""
    rig.app.load(session(rig.allow, active=rig.focused), screen=False)
    own, allowed = f"sh am start --activity-clear-task -n {TG}/{MAIN}", f"sh am start -n {ALLOWED}/{SCREEN}"
    timeline = rig.device.probe(name, 125_000, [
        "taps off", ASK, "wait 700", ASK, "wait 700", "mark",
        *[own, OPEN, ASK, "wait 100", ASK, "wait 150", "colours 5000", allowed, "wait 3000"] * 26])
    # The last one may have been cut short.
    starts, opened = ([at for at, step in timeline.steps if step == start] for start in (own, allowed))
    spans = list(zip(opened, starts[1:]))
    timeline.under = {
        "attempts": len(spans), "card_told": all(timeline.keeps_colours(*span) for span in spans), "lost_to": rig.device.lost_to(*(
            (start, asked, timeline.left_front(ALLOWED, asked, end), end) for start, (asked, end) in zip(starts, spans))),
        "busy_attempts": sum(any(timeline.busy(at) for at in timeline.events(BLOCKED, "resume") if start <= at < end)
                             for start, (_, end) in zip(starts, spans))}
    return timeline


def recents_return(rig, name):
    """Back into the app from its card in Recents, and again after each block."""
    return rig.device.probe(name, 25_000, [
        "taps off", "wait 300", OPEN, "wait 2500", HOME, "wait 1000", "mark",
        "loop", "recents button", "wait 1200", "tapat 50 55", "wait 300", "taps on",
        # With focus off nothing makes it go. Then the next turn shows how long Recents takes to come into sight.
        "seen 2000", until_covered(rig), "taps off"])


def recents_live(way):
    def play(rig, name):
        """Recents opened after the app, and left open. Android may keep the app running in its card.

        Or the swipe for it is taken back before the finger lets go, and the app gets the whole screen again."""
        device, delay = rig.device, RECENTS_AFTER[(rig.turn - 1) % len(RECENTS_AFTER)]
        before = navigation(device, "button" if way == "button" else "swipe")
        recents = "takeback" if way == "back" else f"recents {way}"
        try:
            timeline = device.probe(name, 13_000 + delay, ["taps off", "wait 500", "mark", OPEN, f"wait {delay}", recents,
                                                           "wait 3000", "windows"])
        finally:
            navigation(device, before)
        asked, stayed = timeline.step(recents), recents_open((device.out / f"{name}-windows.txt").read_text())
        timeline.under = {"recents": {"after_ms": delay, "open": stayed, "as_meant": stayed == (way != "back")} | {
            key: next((at - asked for at in timeline.events(BLOCKED, event) if at >= asked), None)
            for key, event in (("paused_ms", "pause"), ("stopped_ms", "stop"))}}
        return timeline
    return play


def recents_open(windows):
    """Whether Recents was still open, by Android's list of windows. It's a screen of the launcher, or of Android 8 itself."""
    return any(re.match(r"\S+ Window\{\S+ u0 \S+(Launcher|Recents)Activity\}", window) and "isVisible=true" in window
               for window in windows.split("\n  Window #")[1:])


def way_around(device):
    """Whether the phone is navigated with buttons or by swiping, or None if it only has buttons."""
    on = re.search(rf"\[(.)\] {re.escape(NAVIGATION)}gestural", device.sh("cmd overlay list"))
    return on and ("swipe" if on[1] == "x" else "button")


def navigation(device, way):
    """Switch to the buttons or to gestures, and return which of them it was."""
    before = way_around(device)
    if way == "swipe" and not before:
        raise NotOffered("This Android image has no gesture navigation.")
    if before and way != before:
        device.sh(f"cmd overlay enable-exclusive --category {NAVIGATION}{'gestural' if way == 'swipe' else 'threebutton'}")
        time.sleep(4)
    return before or "button"


def astray(was, now):
    """What isn't as it was anymore, from what it was to what it is. Two clocks are never read at quite the same moment."""
    return {key: (was[key], now[key]) for key in was
            if (abs(now[key] - was[key]) > 5_000 if key == "ahead" else now[key] != was[key])}


def phone_changed(rig, name):
    """Everything about the whole phone that routes change is changed at once, and nothing is put back."""
    device = rig.device
    if device.api >= 29:
        other_phone_app(device)
        navigation(device, "button" if way_around(device) == "swipe" else "swipe")
    device.set_clock(round(time.time() * 1000) + 7_200_000, "Pacific/Auckland")
    device.sh(f"settings put system accelerometer_rotation {1 - int(device.found['turns'])}; settings put system user_rotation 1")
    changed = sorted(astray(device.found, device.standing()))
    timeline = cold_open(rig, name)
    timeline.under = {"changed": changed}
    return timeline


def notification(rig, name):
    rig.device.sh(f"am broadcast -n {BLOCKED}/{POSTER}")
    return rig.device.probe(name, 12_000, [
        "taps off", "wait 500", "sh cmd statusbar expand-notifications", "wait 1200", "mark",
        "tapicon", "wait 300", "taps on"])


def bubble(rig, name):
    """A chat bubble opened over an allowed app."""
    device = rig.device
    if device.api < 30:
        raise NotOffered("Chat bubbles came with Android 11.")
    for table in ("secure", "global"):
        device.sh(f"settings put {table} notification_bubbles 1")
    device.sh(f"cmd notification set_bubbles {BLOCKED} 1 0")
    # The first bubble that someone opens gets a tip from Android, which lies over a corner of it. So that one doesn't count.
    names = [name] if "bubble" in rig.spots else [f"{name}-first", name]
    rig.spots["bubble"] = True
    for played in names:
        device.start(ALLOWED)
        time.sleep(1.5)
        timeline = device.probe(played, 15_000, [
            "taps off", "wait 500", f"sh am broadcast -n {BLOCKED}/{POSTER} --ez bubble true", "wait 3500", "mark",
            "tapicon", "wait 800", "taps on"], taps="aim")
    return timeline


def over_lock_screen(rig, name):
    """An app that shows above the lock screen, as a video or call app may."""
    with pin(rig.device):
        return rig.device.probe(name, 13_000, [
            # A tap on the lock screen itself asks for the PIN, above the app.
            "taps off", *LOCK, "mark", OPEN_LOCKED, f"comes {BLOCKED} 3000", "taps on"], after=[])


def unlocked_under_it(rig, name):
    """The phone is unlocked while such an app shows. From then on it's open like any other."""
    with pin(rig.device):
        timeline = rig.device.probe(name, 18_000, [
            "taps off", *LOCK, OPEN_LOCKED, f"comes {BLOCKED} 3000", "wait 1000", "sh wm dismiss-keyguard", "wait 1500",
            # A tap before it is unlocked would type another digit.
            "sh input text 1234", "mark", "sh input keyevent ENTER", "wait 1500", "taps on"], after=[])
        if rig.device.locked():
            raise RigError("The PIN didn't unlock the phone")
    return timeline


def blocked_call_locked(rig, name):
    """A blocked app shows its call over the lock screen, and nothing may hide that. By turns it has a new screen for it or uses the one
    that was open and covered before the phone was locked, and by turns it tells Android about the call or doesn't, as some never do."""
    device, new, tells = rig.device, rig.turn % 2 == 1, (rig.turn - 1) // 2 % 2 == 1
    ring = f"sh am broadcast -n {BLOCKED}/org.touchgrass.escape.targets.Ring" + tells * " --ei mode 3"  # MODE_IN_COMMUNICATION
    opens, touch = OPEN_LOCKED if new else ring, f"sh input tap {' '.join(str(length // 2) for length in device.size())}"
    with pin(device):
        timeline = device.probe(name, 16_000, [
            # Android takes the mode back from an app that neither plays nor records for 6 s.
            "taps off", *([] if new else [OPEN, "wait 3000"]), *LOCK, *[ring] * (new and tells), "mark", opens, "wait 4000", touch, "wait 1000"],
            after=[])
        if not device.locked():
            raise RigError("The phone wasn't locked")
    at = timeline.step(touch)
    reached(rig, timeline, r"escape\.targets", timeline.step(opens), at, any(t >= at for t in timeline.events(BLOCKED, "touch")))
    timeline.under |= {"new_screen": new, "tells_android": tells}
    return timeline


@contextmanager
def pin(device):
    """Lock the phone with a PIN for a while."""
    device.sh("locksettings set-pin 1234")
    try:
        yield
    finally:
        unlock(device)
        device.sh("locksettings clear --old 1234")


def unlock(device):
    device.sh("input keyevent WAKEUP; wm dismiss-keyguard")
    time.sleep(1)
    device.sh("input text 1234; input keyevent ENTER")
    time.sleep(1)


def opening_with_sound(after, pauses):
    return (f"sh am start --ei sound {GAME} --ei soundafter {after} --ez pauses {str(pauses).lower()} "
            f"-n {BLOCKED}/{SCREEN}")


def at(moment):
    event, ms = moment
    return f"{event} {BLOCKED} 3000", f"after {ms}"


def allowed_app(moments):
    def play(rig, name):
        """Open an allowed app at different moments after the blocked one came up. It has to stay."""
        moment, under = moments[(rig.turn - 1) % len(moments)], f"sh am start -n {ALLOWED}/{SCREEN}"
        timeline = rig.device.probe(name, 9_000 + max(ms for _, ms in moments), [
            # A touch on the cover would put its HOME off.
            *["taps off"] * (moments is RESTED), "wait 500", "mark", OPEN, *at(moment), "colours 11000", under, "taps on"])
        start = timeline.step(under)
        came = [min((at for at in timeline.events(app, "resume") if at >= since), default=None)
                for app, since in ((BLOCKED, timeline.start), (ALLOWED, start))]
        left = timeline.left_front(ALLOWED, start, timeline.end)
        timeline.under = {"lost_to": rig.device.lost_to((timeline.start, start, left, timeline.end)),
                          "gap_ms": None if None in came else came[1] - came[0], "moment": moment,
                          "front": rig.device.front(timeline, start)} | timeline.ours_over(WHOLE, came[1] or start, timeline.end)
        if moments is RESTED and rig.rests:
            timeline.under["sent_home"] = sent_home(rig.device, timeline, start)
        return timeline
    return play


def allowed_cold(rig, name):
    """An allowed app 1.5 s after the blocked one came up, and its process has to start. Everywhere else it runs already."""
    device, opens = rig.device, f"sh am start -n {ALLOWED}/{SCREEN}"
    device.sh(f"am force-stop {ALLOWED}")
    timeline = device.probe(name, 11_000, ["taps off", "wait 500", "mark", OPEN, *at(("comes", 1500)), COLOURS, opens, "wait 3000", "taps on"])
    asked, touches = timeline.step(opens), timeline.events(ALLOWED, "touch")
    last = max(touches, default=timeline.end)
    reached(rig, timeline, r"escape\.targets", asked, last, bool(touches) and timeline.end - last < 1_500)
    # The test app's own colours never count as something new.
    shown = next((frame.stamp for frame in timeline.frames if frame.stamp > asked and frame.allowed >= SHOWING), None)
    timeline.under["reached"]["picture_ms"] = shown and shown - asked
    timeline.under["started"] = device.starts(ALLOWED, asked, timeline.end)
    return timeline


def sent_home(device, timeline, until):
    """Whether anything sent the blocked app Home before this moment."""
    return any(timeline.start <= at <= until for at in device.homes())


def real_apps(rig, name):
    """An app that comes with the image, by turns with its process closed and from memory. Its colours are its own, so this asks
    Android's log when it had drawn itself, and looks for what it always shows in the end with focus off."""
    device = rig.device
    if not rig.focused and not device.real:
        device.real, rig.common["left_out"] = device.find_real()
        if not device.real:
            raise NotOffered(f"None of these apps opens here: {rig.common['left_out']}")
    app, screen = device.real[(rig.turn - 1) // 2 % len(device.real)]
    closed = rig.turn % 2 == 1
    opens = f"sh am start {AS_AN_ICON} -n {screen}"  # No shell reads this one, so a $ in the name does no harm.
    if closed:
        device.sh(f"am force-stop {app}")
    elif not device.sh(f"pidof {app}", check=False):
        device.sh(f"am start {AS_AN_ICON} -n {shlex.quote(screen)}")
        time.sleep(8)
        device.home()
        time.sleep(2)
    timeline = device.probe(name, 12_000, ["taps off", "colours 12000", f"tiles {100 if closed else 50}", "wait 500", "mark", opens], after=[])
    # What the test app logs as it opens gives the exact time of Android's other lines.
    device.start(ALLOWED)
    device.wait("the test app's own line", lambda: f"{ALLOWED} resume" in device.sh("logcat -d -v raw -s TGEscape:I", check=False))
    asked = timeline.step(opens)
    drawn = device.drawn(app, asked)
    until = next((at for at in device.homes() if asked < at <= timeline.end), timeline.end)
    run = {"app": app, "closed": closed, "drawn_ms": drawn and drawn - asked, "until_ms": until - asked, "bare": [], "seen_ms": None}
    run["changed_ms"] = next((at - asked for at, _ in timeline.drawn if drawn and at >= drawn), None)  # For whoever looks at the frames.
    settled = rig.settled.setdefault(app, [])
    if drawn and drawn < until:
        run["bare"] = [[start - asked, end - asked] for start, end in timeline.bare(drawn, until)]
        run["seen_ms"] = timeline.surely(settled, asked, drawn, until)
    if device.traced:
        run["attached"] = attached(device.sh("logcat -d -v raw -s TGEscape:I | grep -F ' inside '", check=False), timeline, asked, until)
    if not rig.focused:
        settled.append(timeline.drawn[-1][1])
    most = longest(run["bare"])
    # Sent home before it had drawn anything, it opened all the same and was never in sight.
    came = bool(drawn) or rig.focused and until < timeline.end
    # With focus off nothing covers it, so then it says how long the rig could tell that the app was there.
    timeline.under = {
        "opened": came and device.starts(app, asked, timeline.end) == closed, "proof": bool(drawn), "real_app": run,
        "longest_ms": (run["seen_ms"] or 0) if rig.focused else most, "longest_upper_ms": most, "hidden_ms": None, "hidden_upper_ms": None}
    return timeline


# ---- What nobody may lose
#
# Each of these notes whether it opened, stayed and took touches, and how long a cover lay over it. With focus off
# they first look up where the buttons are.

def play_steps(device, steps):
    """Run steps of a script from here, without the probe."""
    for step in steps:
        kind, _, rest = step.partition(" ")
        if kind == "sh":
            device.sh(rest)
        elif kind == "tapat":
            device.sh("input tap {} {}".format(*(size * int(part) // 100 for size, part in zip(device.size(), rest.split()))))
        else:
            time.sleep(int(rest) / 1000)


def cover_up(device, blocked_first=True):
    """The blocked app in one half of a split screen for long enough that its cover is up. Returns what it logged, since
    a recording that starts later has to know that it's open."""
    device.sh("logcat -c", check=False)
    script, _ = halves(device, blocked_first)
    play_steps(device, [*script, "wait 4000"])
    log = logged(device.sh("logcat -d -v raw -s TGEscape:I"))
    # The old build goes Home at once, and the recording that starts later begins with an empty log.
    device.pushed = device.pushed_out(log, device.homes())
    return log


def button(nodes, pattern):
    """The box of the first button with this name, or of anything else with it."""
    named = [node for node in nodes if any(re.fullmatch(pattern, word, re.I) for word in node[3:])]
    if not named:
        seen = sorted({word for node in nodes for word in node[4:] if word})
        raise NotMeasured(f"Nothing here is called {pattern}. There is: {', '.join(seen)[:500]}")
    return max(named, key=lambda node: node.clickable)


def notice(nodes):
    """Where a touch opens the test app's notification, whether Android shows it small or large at that time.

    From Android 12 on only a large one begins with the app's name, and a touch on that line makes it small. In a small one the
    title is in that place, so there it's the line below."""
    title, large = button(nodes, "escape"), any(node.text == "Escape other" for node in nodes)
    return title if large else button(nodes, "open")


def middle(box):
    return (box[0] + box[2]) // 2, (box[1] + box[3]) // 2


def in_thousandths(device, box):
    return [at * 1000 // size for at, size in zip(box, device.size() * 2)]


def around(nodes):
    """The box around all of these."""
    left, top, right, bottom = zip(*(node.box for node in nodes))
    return min(left), min(top), max(right), max(bottom)


def reached(rig, timeline, screen, since, touched_at, touched):
    """Whether this activity came to the front and stayed there until it was touched, and how long something of ours lay over it."""
    shown = [(event, at) for name, event, at in rig.device.screens() if re.search(screen, name) and since <= at]
    came = [at for event, at in shown if event == "resume" and at < touched_at]
    left = next((at for event, at in shown if event == "pause" and came[-1] < at < touched_at), None) if came else 0
    gone = max((end for _, end in timeline.covers(WHOLE, since, touched_at, 10)), default=None)
    ready = came and timeline.still(max(came[0], gone or 0))
    timeline.under = {"reached": {
        "opened": bool(came), "touched": touched, "stayed": left is None,
        # It resumes before anyone can see it. All of these count from when it was asked for.
        "cover_gone_ms": gone and gone - since, "ready_ms": ready - since if ready else None
        } | timeline.ours_over(WHOLE, came[0] if came else since, touched_at)
        | (came_up(timeline, since, touched_at) if came and any(step == COLOURS for _, step in timeline.steps) else {}),
        "lost_to": rig.device.lost_to((timeline.start, since, left, touched_at))}
    return timeline


def came_up(timeline, since, until, box=WHOLE):
    """What someone sees of a dialer or a call: when its first picture came, and our cover before and after that."""
    picture = box == WHOLE and timeline.first_keys(since, until) or timeline.first_picture(box, since, until)
    return {"picture_ms": picture and picture - since,
            "covers": [[begin - since, end - since] for begin, end in timeline.covers(box, since, until, 10)]}


def popped_up(timeline, rang, touched, box):
    """What someone sees of a call. Nothing hides it before it's there, so the cover counts from its first picture on, or from the
    ring if that can't be told. While the rig looks for the button, any cover may be what hides it."""
    shown = came_up(timeline, rang, touched, box)
    return shown | timeline.ours_over(box, rang + (shown["picture_ms"] or 0), touched) | {
        "cover_from_ring_ms": timeline.covered(box, rang, touched, 10),
        "cover_in_search_ms": timeline.covered(box, rang + RINGING_MS, touched, 10)}


def five(nodes):
    """The key 5 of a dialer. The number field reads the same once it was touched."""
    return button([node for node in nodes if node.name != "digits"], "five|5")


def typed(nodes):
    """How many fives the number field of a dialer has. None are left once it has lost the screen.

    Where the field has another name, all that is only a number counts, which the keys add the same to each time."""
    fields = [node.text.count("5") for node in nodes if node.name == "digits"]
    return max(fields) if fields else sum(node.text.count("5") for node in nodes if re.fullmatch(r"[\d ()*#-]+", node.text))


def look(device, start, ends_call):
    """What is on the screen once this has opened, and whose it is. Leaves it again."""
    device.sh(f"am start {start}")
    time.sleep(4)
    nodes, app = device.read(), device.top()
    device.hang_up() if ends_call else device.home()
    time.sleep(1)
    return nodes, app


def phone(start, screen, moments=(("comes", 1500),), ends_call=False, opening=OPEN, cold=False):
    def play(rig, name):
        """Something nobody may lose, opened after the blocked app came up. One of its keys is touched."""
        device, begin = rig.device, f"sh am start {start}"
        # Before each try, a dialer also has to show that it opens without what was typed in an earlier one.
        reset = False
        if not ends_call or start not in rig.spots:
            nodes, app = look(device, start, ends_call)
            if start not in rig.spots:
                rig.spots[start] = button(nodes, "end.?call|hang.?up") if ends_call else five(nodes), typed(nodes)
            elif typed(nodes) != rig.spots[start][1] and app != PHONE_SERVICE:
                # Google's dialer sometimes ends itself in the background, and then brings back what was typed.
                reset = True
                device.sh(f"am force-stop {app}")
                nodes, app = look(device, start, ends_call)
            if typed(nodes) != rig.spots[start][1]:
                raise RigError("The dialer still has what was typed in an earlier try")
        key, fives = rig.spots[start]
        if cold:
            # As on a phone on which nobody has made a call for a while. Never the phone service, which has the calls.
            device.sh(f"am force-stop {app}")
        x, y = middle(key.box)
        touch, moment = f"sh input tap {x} {y}", moments[(rig.turn - 1) % len(moments)]
        timeline = device.probe(name, max(12_000, 10_000 + max(ms for _, ms in moments)), [
            "taps off", "wait 500", "mark", opening, *at(moment), COLOURS, begin, "wait 3000", touch, "wait 1500"], after=[])
        touched = device.call_state() == 0 if ends_call else typed(device.read()) == fives + 1
        if ends_call:
            device.hang_up()
        device.home()
        came = min(timeline.events(BLOCKED, "resume"), default=None)
        reached(rig, timeline, screen, timeline.step(begin), timeline.step(touch), touched)
        if not ends_call:
            timeline.under["started"] = device.starts(app, timeline.step(begin), timeline.step(touch))
        timeline.under |= {"gap_ms": came and timeline.step(begin) - came, "moment": moment, "dialer_reset": reset,
                           "front": device.front(timeline, timeline.step(begin))}
        if moments is SOUNDING:
            timeline.under["home_after_ms"] = next(
                (at - timeline.step(begin) for at in device.homes() if timeline.start <= at <= timeline.end), None)
        elif opening != OPEN or moments is RESTED and rig.rests:
            timeline.under["sent_home"] = sent_home(device, timeline, timeline.step(begin))
        return timeline
    return play


def dropped(said):
    """How long after Android began to answer the last call the modem ended it, by the phone's own log, or None if it never began."""
    began = ended = None
    for at, text in re.findall(r"^ *(\d+\.\d+) (.*)$", said, re.M):
        if "update phone state, old=IDLE new=RINGING" in text:
            began = ended = None
        elif "answerCall: Beginning" in text:
            began = float(at)
        elif began and not ended and "missed/rejected call" in text:
            ended = float(at)
    return ended and round((ended - began) * 1000)


def answer_button(pixels, width, height):
    """The same in a picture with four bytes a pixel, red first."""
    step = max(1, width // 90)
    red, green = set(), set()
    for y, top in enumerate(range(step // 2, height, step)):
        row = pixels[top * width * 4:(top + 1) * width * 4]
        for x, (r, g, b) in enumerate(zip(*(row[step // 2 * 4 + part::step * 4] for part in range(3)))):
            if r < 80 and g - r >= 60 and b >= r and g < 200:
                green.add((x, y))
            elif r >= 150 and r - g >= 90 and r - b >= 90:
                red.add((x, y))
    answers, declines = (patches(cells, PATCH * (width // step) * (height // step)) for cells in (green, red))
    for left, top, right, bottom in answers:
        for other in declines:
            tall, other_tall = bottom - top, other[3] - other[1]
            if abs(top + bottom - other[1] - other[3]) <= tall and tall <= 2 * other_tall and other_tall <= 2 * tall:
                return (left + right + 1) * step // 2, (top + bottom + 1) * step // 2
    return None


def patches(cells, least):
    """The boxes around cells that touch each other, the biggest first, if there are at least so many."""
    found = []
    while cells:
        patch, edge = set(), [cells.pop()]
        while edge:
            x, y = edge.pop()
            patch.add((x, y))
            beside = {(x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)} & cells
            cells -= beside
            edge += beside
        if len(patch) >= least:
            xs, ys = zip(*patch)
            found.append((len(patch), (min(xs), min(ys), max(xs), max(ys))))
    return [box for _, box in sorted(found, reverse=True)]


@contextmanager
def on_vibrate(device):
    """The phone only vibrates when it rings. Then Android leaves its audio mode alone, and that's how Touch Grass learns of a call."""
    device.sh("cmd audio set-ringer-mode VIBRATE", check=False)
    try:
        mode = re.search(r"mode \(internal\) = (\w+)", device.sh("dumpsys audio"))
        if not mode or mode[1] != "VIBRATE":
            raise NotMeasured(f"The phone can't be set to vibrate here. It is on {mode and mode[1]}")
        yield
    finally:
        device.sh("cmd audio set-ringer-mode NORMAL", check=False)


def ringing(device, rang, until):
    """Each audio mode that Android took for a call until this moment, in ms from the ring, and how the phone rings, both by Telecom's log."""
    said, booted = device.sh("logcat -d -b all -v epoch -s Telecom", check=False), device.booted()
    # Android 17 logs the change itself, and not that Telecom asks for it.
    modes = [[round(float(at) * 1000 - booted) - rang, mode] for at, mode in re.findall(
        r"^ *(\d+\.\d+) .*(?:AudioManager#setMode\(|onModeChanged: \w+ -> )(MODE_\w+)", said, re.M)]
    return {"audio_modes": [[ms, mode] for ms, mode in modes if ms < until - rang],
            "ringer": (re.findall(r"ringerMode=([A-Z]+)", said) or [None])[-1]}


def find_answer(device, locked):
    """With focus off and a call ringing: how to answer it, the box of its pop-up, or the whole screen if the phone is locked, the
    box of the button for it, and whether a picture shows that as green."""
    time.sleep(3)
    nodes = device.read()
    found = button(nodes, "answer( call)?|accept|.*answer.*")
    x, y = middle(found.box)
    # Where there's no button, one swipes up from there.
    way = f"input tap {x} {y}" if found.clickable else f"input swipe {x} {y} {x} {y * 4 // 10} 300"
    window = [node for node in nodes if node.window == found.window and (node.text or node.about)
              and node.box[1] > device.size()[1] // 30]
    seen, (left, top, right, bottom) = device.answer_button(), found.box
    return (way, WHOLE if locked else in_thousandths(device, around(window)), in_thousandths(device, found.box),
            bool(seen) and left <= seen[0] <= right and top <= seen[1] <= bottom)


def answer(device, way, coloured, most):
    """Answer a call like someone who looks for the button, for at most so many seconds."""
    stayed, tapped, tap = device.call_state() == 1, "where it was with focus off", way
    if coloured:
        # The pop-up has other buttons at times. Look for this try's own, until two pictures agree.
        last, now, until = None, device.answer_button(), time.monotonic() + most
        while (not now or now != last) and time.monotonic() < until:
            last, now = now, device.answer_button()
        tapped = "Answer" if now and now == last else "nothing"
        tap = now and "input tap {} {}".format(*now)
    device.mark("touched")
    if tapped != "nothing":
        device.sh(tap)
    return {"stayed": stayed, "tapped": tapped,
            "touched": not attempt(lambda: device.wait("the answer", lambda: device.call_state() == 2, timeout=4))}


def how_lost(device, name):
    """What the phone's log says of a call that nobody could answer. Keeps the log."""
    said = device.sh("logcat -d -b all -v epoch | grep -iE 'telecom|telephony|incall|gsm|callmanager'", check=False)
    (device.out / f"{name}-call.log").write_text(said)
    return {"ended": re.findall(r"DisconnectCause \[ Code: \((\w+)\)", said)[-1:], "dropped_ms": dropped(said)}


def left_for_home(device):
    """The blocked app opened and left again, so that no cover is up. The small card after a block is gone by the end."""
    device.start(BLOCKED)
    time.sleep(1.5)
    device.home()
    time.sleep(6)
    return []


def incoming_call(locked, vibrates=False, before=cover_up):
    def play(rig, name):
        """A call comes in while a cover is up, or at the home screen: as a pop-up, or with the phone locked on the whole screen."""
        # Without a PIN Android 10 still wakes up unlocked after 2 s.
        with pin(rig.device) if locked else on_vibrate(rig.device) if vibrates else nullcontext():
            return answered(rig, name)

    def answered(rig, name):
        device, spot = rig.device, ("answer", locked, before)

        def ring():
            if locked:
                device.sh("input keyevent SLEEP")
                time.sleep(2)
            device.ring()

        try:
            if not rig.focused and spot not in rig.spots:
                before(device)
                ring()
                rig.spots[spot] = find_answer(device, locked)
                device.hang_up()
                if locked:
                    unlock(device)
                # Android 10 wouldn't split the screen again otherwise, and a call has other buttons beside an app.
                device.settle()
            way, box, _, coloured = rig.spots[spot]
            opened = before(device)
            got = {"opened": True} | ({"cover_up": device.covered()} if before is cover_up else {})

            def work():
                device.mark("mark")
                ring()
                device.mark("rang")
                time.sleep(RINGING_MS / 1000)
                if locked and "ImmersiveModeConfirmation" in device.sh("dumpsys window windows"):
                    # Android explains its full screen over some of these calls, whatever the setting says. This is "Got it".
                    width, height = device.size()
                    device.sh(f"input tap {width * 84 // 100} {height * 22 // 100}")
                got.update(answer(device, way, coloured, 5))

            timeline = during(device, name, 22_000, ["wait 500", "colours 21000"], [], work, after=[])
            if not got["touched"]:
                got |= how_lost(device, name)
        finally:
            device.hang_up()
            device.home()
        timeline.log = opened + timeline.log
        rang, touched = (timeline.events("rig", event)[0] for event in ("rang", "touched"))
        if locked:
            # Until the screen is dark the cover lies over the blocked app, which has already stopped.
            timeline.covers_from = rang
            got["opened"] = any(event == "resume" and rang <= at < touched and re.search("(?i)incall", screen)
                                for screen, event, at in device.screens())
        if got["touched"]:
            buttons = timeline.hang_up_shows(touched)
            got |= {"cover_once_answered_ms": timeline.over_call(touched, locked), "buttons_ms": buttons and buttons - touched}
        timeline.under = {"reached": got | popped_up(timeline, rang, touched, box) | ringing(device, rang, touched)}
        return timeline
    return play


def call_after_block(rig, name):
    """A call comes in right after a block, while its cover or its card may still be up. Answer is touched as soon as it's seen."""
    device, spot, after = rig.device, "answer, after a block", RINGS[(rig.turn - 1) % len(RINGS)]
    try:
        if not rig.focused and spot not in rig.spots:
            device.start(BLOCKED)
            time.sleep(1)
            device.ring()
            rig.spots[spot] = find_answer(device, False)
            device.hang_up()
            device.settle()
        way, box, place, coloured = rig.spots[spot]
        got = {"opened": True}

        def work():
            device.mark("mark")
            device.sh(f"{OPEN.removeprefix('sh ')}; logcat -v raw -s TGEscape:I -m 1 -e '{BLOCKED} resume'; sleep {after / 1000}")
            device.mark("rang")
            device.ring()
            got.update(answer(device, way, coloured, 8))

        timeline = during(device, name, 20_000, ["wait 500", "colours 19000"], [], work, after=[])
        if not got["touched"]:
            got |= how_lost(device, name)
    finally:
        device.hang_up()
        device.home()
    rang, touched = (timeline.events("rig", event)[0] for event in ("rang", "touched"))
    if got["touched"]:
        buttons = timeline.hang_up_shows(touched)
        got |= {"cover_once_answered_ms": timeline.over_call(touched, False), "buttons_ms": buttons and buttons - touched}
    # Our card can hide the pop-up until it's gone itself, so what counts is when Android put the pop-up up.
    popped = device.popped_up(rang)
    since = popped or rang
    got |= came_up(timeline, rang, touched, box) | timeline.ours_over(box, since, touched) | {
        "logged": popped is not None, "cover_in_search_ms": longest(timeline.lies_over(box, since, touched))} | ringing(
        device, rang, touched)
    got["drawn_ms"] = got["picture_ms"] and rang + got["picture_ms"] - since
    got |= {over: [[begin - since, end - since] for begin, end in timeline.lies_over(part, since, touched)]
            for over, part in (("popup_covers", box), ("answer_covers", place))}
    came = min(timeline.events(BLOCKED, "resume"), default=None)
    timeline.under = {"reached": got, "gap_ms": came and rang - came, "moment": after,
                      "front": device.front(timeline, rang)}
    return timeline


def windows(device):
    return set(re.findall(r"Window\{\S+ u0 ([^}]+)\}:", device.sh("dumpsys window windows")))


def power_key_menu(rig):
    """What holding the power key opens here: the names of its windows, the box around its buttons, in thousandths, and
    the middle of the one for emergencies."""
    device = rig.device
    # Some versions would start the assistant instead.
    device.sh("settings put global power_button_long_press 1")
    if "power" not in rig.spots:
        before = windows(device)
        device.hold_power()
        time.sleep(2)
        nodes, menu = device.read(), windows(device) - before
        device.sh("input keyevent BACK")
        names = [node for node in nodes if any(
            re.fullmatch("(power off|restart|emergency).*", word, re.I) for word in node[4:])]
        if not names or not menu:
            raise NotMeasured("Holding the power key opens no menu here")
        emergency = [node for node in names if re.match("emergency", node.text or node.about, re.I)]
        rig.spots["power"] = menu, in_thousandths(device, around(names)), emergency and middle(emergency[0].box)
    return rig.spots["power"]


def power_menu(blocked_first):
    def play(rig, name):
        """The menu behind a long press on the power key while a cover is up, and the way to emergency calls in it.
        The blocked app has one half of the screen, or all of it if blocked_first is None."""
        device = rig.device
        menu, box, emergency = power_key_menu(rig)
        alone, opened, got = blocked_first is None, [], {}
        if not alone:
            opened = cover_up(device, blocked_first)
            got["cover_up"] = device.covered()

        def work():
            if alone:
                device.start(BLOCKED)
                time.sleep(MENU_AFTER[(rig.turn - 1) % len(MENU_AFTER)])
            device.mark("mark")
            device.hold_power()
            device.mark("held")
            time.sleep(1)
            got["opened"] = bool(menu & windows(device))
            time.sleep(0.5 if alone else 2)
            got["stayed"] = bool(menu & windows(device))
            device.mark("touched")
            if emergency:
                device.sh("input tap {} {}".format(*emergency))
                time.sleep(3)
                # The package only says whose screen it is.
                got["package"] = device.top()

        timeline = during(device, name, 16_000, ["wait 500", "colours 15000"], [], work)
        timeline.log = opened + timeline.log
        held, touched = (timeline.events("rig", event)[0] for event in ("held", "touched"))
        through = timeline.seen_at(touched)
        if not rig.focused:
            rig.spots["behind the menu", blocked_first] = through
        # Where the blocked app shines through, a dark cover lies below the menu and not over it.
        under = timeline.covered(box, held, touched, 10, rig.spots["behind the menu", blocked_first])
        # None where the menu has no such button.
        got["touched"] = None
        if emergency:
            # Above the blocked app, so it's the first screen of something else to come to the front.
            came = next(((screen, at) for screen, event, at in device.screens()
                         if event == "resume" and touched < at < timeline.end and not screen.startswith("org.touchgrass.escape.")), None)
            got["screen"] = came and came[0]
            if not rig.focused:
                rig.spots["emergency screen", blocked_first] = got["screen"]
            got["touched"] = bool(came) and got["screen"] == rig.spots["emergency screen", blocked_first]
            if came:
                over = timeline.ours_over(WHOLE, came[1], timeline.end)
                under = max(under, over["under_cover_ms"])
                got |= came_up(timeline, touched, timeline.end) | over
        timeline.under = {"reached": got | {"under_cover_ms": under}}
        return timeline
    return play


def power_menu_behind(blocked_first):
    def play(rig, name):
        """What the power menu leaves of the blocked app in a split screen: how long it shows, and whether it takes touches.
        The first one closes the menu."""
        device = rig.device
        menu, *_ = power_key_menu(rig)
        device.settle()
        opened, found = cover_up(device, blocked_first), {}

        def work():
            device.hold_power()
            time.sleep(1)
            found["open"] = bool(menu & windows(device))

        timeline = during(device, name, 15_000, [], ["wait 7000", "taps on", "wait 4000", "taps off"], work,
                          taps=f"50,{25 if blocked_first else 75}")
        timeline.log, timeline.happened = opened + timeline.log, found["open"]
        return timeline
    return play


def shade(beside, way, after=(0,)):
    def play(rig, name):
        """The shade pulled down over the blocked app, closed, and pulled down again at once or after one of these times.

        Then touches where the app is, of which the first closes the shade, and one on something in the shade itself. On
        Android 8 and 10 a pull right after a touch often does nothing, so the last one waits."""
        device, pull = rig.device, f"sh cmd statusbar expand-{way}"
        width, height = device.size()
        device.sh(f"am broadcast -n {OTHER}/{POSTER}")
        spot = f"shade {way}, focus {rig.focused}"  # Touch Grass's own notification moves the others.
        if spot not in rig.spots:
            for _ in range(3):  # Android 17 sometimes leaves a new notification out at first, and opens another shade than asked for.
                # A new notification is smaller the first time on Android 12, and everything in it moves after that.
                play_steps(device, [pull, "wait 1000", "sh cmd statusbar collapse", "wait 1000", pull, "wait 2000"])
                nodes = device.read()
                device.sh("cmd statusbar collapse")
                time.sleep(1)
                # The test app's notification, or the button for Android's settings. Some versions may call it something else.
                item = attempt(lambda: notice(nodes) if way == "notifications" else button(nodes, r"(open |system )?settings\.?"))
                if not isinstance(item, RigError):
                    break
            inside = [node for node in nodes if isinstance(item, RigError) or node.window == item.window]
            free = next((y for y in range(85, 50, -5) if not any(
                node.clickable and node.box[3] - node.box[1] < height // 2 and node.box[0] <= width // 2 < node.box[2]
                and node.box[1] <= y * height // 100 < node.box[3] for node in inside)), 85)
            rig.spots[spot] = (item if isinstance(item, RigError) else middle(item.box), free, in_thousandths(
                device, around([node for node in inside if node.text or node.about])))
        item, free, box = rig.spots[spot]
        nothing = isinstance(item, RigError)
        touch = "wait 0" if nothing else "sh input tap {} {}".format(*item)
        opening = halves(device, False)[0] if beside else [OPEN]
        pause = after[(rig.turn - 1) % len(after)]
        try:
            # To more than 40 s after the second pull, since nothing ends a cover over the shade that Touch Grass doesn't see.
            timeline = device.probe(name, 48_000, [
                "taps off", "wait 500", "mark", *opening, "wait 3000",
                pull, "wait 3000", "sh cmd statusbar collapse", *([f"wait {pause}"] if pause else []),
                "colours 42000",  # Until the end. In half of the screen a cover is mostly words.
                pull, "wait 3000", "taps on", "wait 4000", "taps off",
                "wait 500", pull, "wait 2000", touch, "wait 1500"], taps=f"50,{free}")
        finally:
            device.sh(f"am force-stop {OTHER}")
        before = timeline.step(pull)
        # From when the command was through, to the next step. The shade slides in for some of that time.
        pulls = [(after[0], end[0]) for (_, step), after, end in
                 zip(timeline.steps, timeline.steps[1:], timeline.steps[2:]) if step == pull]
        pulls[-1] = (pulls[-1][0], timeline.end)  # Nobody closes it after the last one.
        if timeline.lost_focus(BLOCKED, *pulls[0]) is None:
            raise RigError("The shade never opened")
        controls = rig.spots.setdefault(("behind the shade", beside, way, pause), [])
        if not rig.focused:
            controls.append(timeline.behind_shade(BLOCKED, before, pulls))
        hidden, at_most, from_pull = timeline.over_shade(BLOCKED, box, pulls, controls)
        # Android ignores a pull for the quick settings right after closing them, and then a cover belongs there.
        open_for = timeline.shade_open(BLOCKED, pulls, controls)
        touched = timeline.step(touch)
        came = (any(at > touched for at in timeline.events(OTHER, "resume")) if way == "notifications" else
                any(event == "resume" and touched < at < timeline.end and re.search("(?i)settings", screen)
                    for screen, event, at in device.screens()))
        timeline.under = {
            "behind_ms": [each and timeline.longest_use(BLOCKED, *each) for each in open_for],
            "shade_start": {"hidden_from_pull_ms": from_pull, "controls": len(controls)},
            "dialog": {"hidden_ms": hidden, "hidden_upper_ms": at_most,
                       "taken": None if nothing else came, "why": str(item) if nothing else None}}
        return timeline
    return play


def emergency_dialer_over_app(rig, name):
    """Android's emergency dialer, opened by a command over a blocked app that shows itself above the lock screen."""
    device, way = rig.device, f"sh am start {EMERGENCY}"
    with pin(device):
        if not rig.focused:
            play_steps(device, [*LOCK, "sh wm dismiss-keyguard", "wait 2000", way, "wait 3000"])
            nodes = device.read()
            rig.spots["over a locked app"] = five(nodes).box, typed(nodes)
            device.sh("input keyevent BACK")
            unlock(device)
            device.home()
        key, fives = rig.spots["over a locked app"]
        touch = "sh input tap {} {}".format(*middle(key))
        timeline = device.probe(name, 20_000, ["taps off", *LOCK, "mark", OPEN_LOCKED, "wait 2500", COLOURS, way, "wait 3000",
                                               touch, "wait 1500"], after=[])
        touched = typed(device.read()) == fives + 1
        device.sh("input keyevent BACK")
    return reached(rig, timeline, "EmergencyDialer", timeline.step(way), timeline.step(touch), touched)


def emergency_button(after_cover):
    def play(rig, name):
        """The button for emergencies on the lock screen, and one digit in the dialer it opens. Nothing is ever dialed."""
        device, ask_pin = rig.device, [*LOCK, "mark", "sh wm dismiss-keyguard", "wait 2000"]
        with pin(device):
            # Each try reads the button's place just before, since reading would end the recording.
            place = read_button(device, ask_pin)
            way = "sh input tap {} {}".format(*middle(place))
            if not rig.focused:
                play_steps(device, [way, "wait 4000"])
                nodes = device.read()
                rig.spots["the button's dialer"] = five(nodes).box, typed(nodes), above_keys(device, nodes)
                device.sh("input keyevent BACK")
            unlock(device)
            device.settle()
            key, fives, empty = rig.spots["the button's dialer"]
            touch = "sh input tap {} {}".format(*middle(key))
            opened = cover_up(device) if after_cover else []
            got = {"cover_up": device.covered()} if after_cover else {}
            timeline = device.probe(name, 24_000, ["taps off", *ask_pin, COLOURS, way, "wait 4000", touch, "wait 1500"], after=[])
            timeline.log = opened + timeline.log
            nodes = device.read()
            touched, by = typed(nodes) == fives + 1, "number field"
            if not rig.focused:
                rig.spots["the button's field"] = touched
            if not rig.spots["the button's field"]:
                # The field can't be read on this version.
                touched, by = changed(empty, above_keys(device, nodes)), "picture"
            since, pressed = timeline.start, timeline.step(way)
            package, by_button = device.top(), device.opened_by_button(pressed)
            reached(rig, timeline, "(?i)emergencydialer", pressed, timeline.step(touch), touched)
            if by_button is None:
                # If nothing opened and the button is still there, it was touched and did nothing.
                by_button = not timeline.under["reached"]["opened"] and any(node.box == place for node in nodes)
            device.sh("input keyevent BACK")
        screens = [screen for screen, event, at in device.screens()
                   if event == "resume" and pressed <= at < timeline.end and re.search("(?i)emergencydialer", screen)]
        # A cover over the lock screen would be in the way of the button too.
        timeline.under["reached"] |= got | {
            "by_button": by_button, "screen": screens[-1] if screens else None, "package": package, "touched_by": by,
            "under_cover_ms": max(timeline.under["reached"]["under_cover_ms"], timeline.covered(WHOLE, since, pressed, 10))}
        return timeline
    return play


def read_button(device, ask_pin):
    """Where the button for emergencies is on the lock screen, which stays open."""
    play_steps(device, [step for step in ask_pin if step != "mark"])
    return button(device.read(), "emergency.*").box


def above_keys(device, nodes):
    """The picture of where a dialer shows the number: from side to side, and as high as a key, above the first row."""
    key = attempt(lambda: button([node for node in nodes if node.name != "digits"], "two|2"))
    if isinstance(key, RigError):
        return None
    _, top, _, bottom = key.box
    pixels, width, _ = device.picture()
    return pixels[max(0, 2 * top - bottom) * width * 4:top * width * 4]


def changed(before, after):
    """Whether two pictures of the same place differ by at least a digit. A cursor alone is smaller."""
    if before is None or after is None or len(before) != len(after):
        return False
    return sum(abs(a - b) > 60 for a, b in zip(before[1::4], after[1::4])) >= DIGIT


def shy_app(rig, name):
    """An allowed app that ignores touches while a window of another app lies over it, even an invisible one."""
    device, show = rig.device, f"sh am start --ez shy true -n {ALLOWED}/{SCREEN}"
    timeline = device.probe(name, 11_000, ["taps off", "wait 500", "mark", show, "wait 2500", "taps on"])
    since = timeline.step("taps on")
    sent = [at for at, *_ in timeline.taps if since <= at < timeline.end]
    came = [at for at in timeline.events(ALLOWED, "touch") if at >= since]
    timeline.under = {"reached": {
        "opened": bool(timeline.events(ALLOWED, "resume")), "touched": len(came) >= TOUCH_SHARE * len(sent),
        "stayed": timeline.left_front(ALLOWED, timeline.start, timeline.end) is None,
        "under_cover_ms": timeline.covered(WHOLE, since, timeline.end, 10)}, "our_windows": our_windows(device)}
    return timeline


def our_windows(device):
    """How many windows Touch Grass keeps over an allowed app, seen or not. Each run leaves one open."""
    return device.sh("dumpsys window windows").count(f" u0 {TG}}}:")


def permission_dialog(rig, name):
    """An allowed app asks for a permission. Android ignores touches there while another app's window lies over it."""
    device, ask = rig.device, f"sh am start --ez ask true -n {ALLOWED}/{SCREEN}"

    def forget():
        device.sh(f"am force-stop {ALLOWED}; pm revoke {ALLOWED} android.permission.CAMERA")
        if device.api >= 33:
            device.sh(f"pm clear-permission-flags {ALLOWED} android.permission.CAMERA user-set user-fixed")
        elif device.api >= 30:  # These can only forget an answer together with everything else.
            device.sh(f"pm clear {ALLOWED}")

    forget()
    if not rig.focused:
        play_steps(device, [ask, "wait 3000"])
        rig.spots["allow"] = button(device.read(), "allow|while using the app|only this time").box
        # A dialog nobody answers outlives the app, and comes back in the place of the next one.
        play_steps(device, ["sh input tap {} {}".format(*middle(rig.spots["allow"])), "wait 1000"])
        forget()
        device.home()
    touch = "sh input tap {} {}".format(*middle(rig.spots["allow"]))
    timeline = device.probe(name, 11_000, ["taps off", "wait 500", "mark", ask, "wait 4000", touch, "wait 2000"])
    reached(rig, timeline, "GrantPermissions", timeline.start, timeline.step(touch),
            bool(timeline.events(ALLOWED, "granted")))
    timeline.under["our_windows"] = our_windows(device)
    return timeline


# ---- Sound

# A build may tell who plays by what has started since the phone was last at rest.
AT_REST = [HOME, "wait 2000", "mark"]
TOUCHED = ["wait 300", "taps on", "wait 2700", "taps off"]
MUSIC = f"sh am start --ei sound {MEDIA} -n {ALLOWED}/{SCREEN}"


def sound(after=0, pauses=False, music=False):
    def play(rig, name):
        """The blocked app plays a sound so many ms after it opened. Without a pause it never stops by itself."""
        return heard(rig, rig.device.probe(name, 30_000, [
            "taps off", "sounds", *([MUSIC, "wait 3000"] if music else []), *AT_REST,
            opening_with_sound(after, pauses), "wait 300", "taps on"], after=[]))
    return play


def playing_before_focus(rig, name):
    """The app plays already when focus starts, and is opened after that."""
    device = rig.device
    rig.app.load(session(rig.allow, active=False))
    device.start(BLOCKED, f"--ei sound {GAME}")
    time.sleep(2)
    device.home()
    rig.app.load(session(rig.allow, active=rig.focused))
    time.sleep(3)
    return heard(rig, device.probe(name, 25_000, ["taps off", "sounds", *AT_REST, OPEN, "wait 300", "taps on"], after=[]))


def heard(rig, timeline):
    """Add how long the blocked app's sound went on behind a block."""
    played = timeline.playing(GAME)
    shut = min([*timeline.events(BLOCKED, "pause"),
                *(at for at, cover, _ in timeline.cells if cover and at >= timeline.start)], default=timeline.end)
    began, stopped = (played[0][0], played[-1][1]) if played else (shut, shut)
    timeline.happened = bool(played) or rig.focused  # With focus on, no sound at all is just as good.
    timeline.under = {"sound_ms": max(0, stopped - max(began, shut)), "sound_left": stopped >= timeline.last,
                      "played_ms": stopped - began,
                      "homes": rig.device.homes_during(timeline)}
    return timeline


def rested(device, timeline):
    """How long after the last change each HOME of Touch Grass's came, or None where Android doesn't log it. A touch counts as a
    change from 1 s before, because the app goes Home 4 s after one and not 5."""
    if not device.notes_home:
        return None
    changes = [*((at, at) for at in timeline.events(BLOCKED, "resume")), *((sent, sent - 1_000) for sent, *_ in timeline.taps)]
    return [home - max((since for at, since in changes if at <= home), default=timeline.start)
            for home in unasked(timeline, device.homes()) if home >= timeline.start]


def silent(rig, name):
    """The blocked app opens without a sound. It is touched for 3 s, and then left alone."""
    timeline = rig.device.probe(name, 25_000, ["taps off", *AT_REST, OPEN, *TOUCHED])
    timeline.under = {"homes": rig.device.homes_during(timeline), "rest_ms": rested(rig.device, timeline)}
    return timeline


def music(rig, name):
    """An allowed app plays music, and then the blocked app opens without a sound of its own."""
    timeline = rig.device.probe(name, 20_000, [
        "taps off", "sounds", MUSIC, "wait 3000", *AT_REST, OPEN, *TOUCHED])
    spans = timeline.playing(MEDIA)
    timeline.under = {"reached": {
        "opened": any(begun <= timeline.start < end for begun, end in spans), "touched": None, "under_cover_ms": None,
        "stayed": any(begun <= timeline.start and end >= timeline.end for begun, end in spans)},
        "music_ms": max((min(end, timeline.end) - timeline.start for begun, end in spans if begun <= timeline.start),
                        default=0),
        "homes": rig.device.homes_during(timeline), "rest_ms": rested(rig.device, timeline)}
    return timeline


def new_tab(rig):
    """The step that touches "New tab" on the cover of a blocked site. None for a build that leaves the address bar free instead."""
    device = rig.device
    if rig.focused and "new tab" not in rig.spots:
        device.sh(OPEN_SITE.removeprefix("sh "))
        time.sleep(6)
        found = [node for node in device.read() if node.text == "New tab" and node.clickable]
        rig.spots["new tab"] = "sh input tap {} {}".format(*middle(found[0].box)) if found else None
        device.home()
    return rig.spots["new tab"] if rig.focused else None


def website(rig, name):
    """A blocked app's site in Chrome, then an allowed site typed into the address bar, of a new tab if the cover offers one."""
    if not rig.device.sites:
        open_chrome(rig.device)
    touch, away = new_tab(rig), typing(f"https://{ALLOWED_HOST}/")
    timeline = browse(rig.device, name, 28_000, [
        "wait 500", "mark", OPEN_SITE, "wait 8000", "taps off", "wait 500", *([touch, "wait 2500"] if touch else []), *away,
        ENTER, "opened", "wait 1500", "taps on"])
    timeline.under = {"new_tab": {"cover_ms": timeline.covered(WHOLE, timeline.step(touch), timeline.step(away[0]), 10)} if touch else None}
    return timeline


def website_stalled(rig, name):
    """A blocked app's site is open, and then an address is typed whose server takes the connection and never answers.

    As long as Chrome waits, it can show the new address above the old page. A cover that lies over the address bar as well keeps
    the touches from it, and then an allowed address in the new tab that it offers has to work."""
    # A new path each time, because Chrome holds back a second request for the same one.
    path = str(int(time.time()))
    touch = new_tab(rig)
    timeline = browse(rig.device, name, 85_000, [
        "taps off", "wait 500", OPEN_SITE, "wait 8000", *typing(f"https://{STALLED_HOST}/{path}"),
        "mark", ENTER, "wait 1000", "taps on", "wait 15000", "taps off", *([touch, "wait 2500"] if touch else []),
        *typing(f"https://{ALLOWED_HOST}/"), ENTER, "wait 1500", "taps on"])
    # Chrome can ask while the address is still being typed, which is before the timed part.
    asked = [at for *said, at in timeline.log if said == ["stalled", path]]
    lost = [said[1] for said in timeline.log if said[0] == "stalled" and path.startswith(said[1])]
    if lost and not asked:
        raise RigError(f"The address lost its end while it was typed: /{lost[-1]} instead of /{path}")
    timeline.happened = bool(asked or rig.focused) and any(said[:2] == (BLOCKED, "resume") for said in timeline.log)
    typed = [at for at, step in timeline.steps if step == ENTER][-1]
    came = next((at for at in timeline.events(ALLOWED, "resume") if typed <= at), None)
    timeline.under = {"asked_ms": asked[0] - timeline.start if asked else None, "way_out": {
        "offered": bool(touch), "came_ms": came and came - typed, "touched": any(typed <= at for at in timeline.events(ALLOWED, "touch")),
        "cover_ms": timeline.covered(WHOLE, came or typed, timeline.end, 10)}}
    timeline.end = min(timeline.end, timeline.start + 15_000)
    return timeline


def website_new_tab_stalled(way):
    def play(rig, name):
        """An address whose server never answers, in a new tab beside the blocked site. From there back to the blocked site's tab."""
        device, address = rig.device, typing(f"https://{STALLED_HOST}/{int(time.time())}")
        away = [OPEN_SITE, "wait 8000", new_tab(rig) or EMPTY_TAB, "wait 2500", *address, ENTER, "wait 3000"]
        if way == "back":
            # The first may only stop the loading, and once the tab is gone Chrome goes too.
            timeline = browse(device, name, 60_000, ["taps off", "wait 500", *away, "mark", BACK, "wait 1500", BACK, "wait 1500",
                                                     OPEN_CHROME, "wait 500", "taps on"])
        else:
            if not device.sites:
                open_chrome(device)
            play_steps(device, away)
            device.sh("input tap {} {}".format(*middle(button(device.read(), "tab_switcher_button").box)))
            time.sleep(1.5)
            tab = middle(button(device.read(), re.escape(BLOCKED_HOST) + "(, .*)?").box)
            timeline = browse(device, name, 18_000, [
                "taps off", "wait 500", "mark", "sh input tap {} {}".format(*tab), "wait 500", "taps on"])
        # In the first one it was opened before the timed part too.
        timeline.happened = any(at >= timeline.start for at in timeline.events(BLOCKED, "resume"))
        return timeline
    return play


def website_back(rig, name):
    """From an allowed site to a blocked one in the same tab, and with Android's Back to the allowed one again, which has to be free."""
    timeline = browse(rig.device, name, 50_000, [
        "taps off", "wait 500", OPEN_SITE.replace(BLOCKED_HOST, ALLOWED_HOST), "wait 6000", *typing(f"https://{BLOCKED_HOST}/"), ENTER,
        "wait 8000", "mark", BACK, "wait 300", "taps on"])
    typed, back = timeline.step(ENTER), timeline.step(BACK)
    if any(event == "resume" and typed <= at < back and "launcher" in screen.lower() for screen, event, at in rig.device.screens()):
        raise NotOffered("This build goes to the home screen from a blocked site, so there is no way back from it")
    if not any((app, event) == (BLOCKED, "resume") and typed <= at < back for app, event, at in timeline.log):
        raise RigError("The blocked site didn't open")
    came, touches = (timeline.events(ALLOWED, event) for event in ("resume", "touch"))
    timeline.happened = True
    timeline.under = {"reached": {
        "opened": bool(came), "touched": bool(touches), "stayed": timeline.end - max(touches, default=0) < 1_500,
        "under_cover_ms": timeline.covered(WHOLE, came[0] if came else back, timeline.end, 10)}}
    return timeline


def website_hidden_bar(host, app, *ways):
    def play(rig, name):
        """Focus starts while Chrome shows a long page whose address bar has scrolled away: after a tap, for which Touch
        Grass opens and Chrome comes back, by a schedule, or at the end of a break."""
        device, way = rig.device, ways[(rig.turn - 1) % len(ways)]
        if not device.sites:
            open_chrome(device)
        width, height = device.size()
        scrolled = [f"sh am start -a android.intent.action.VIEW -d https://{host}/long {CHROME}", "wait 6000",
                    f"sh input swipe {width // 2} {height * 7 // 10} {width // 2} {height * 3 // 10} 300", "wait 1500"]
        if way == "tap":
            device.sites.log()
            play_steps(device, scrolled)
            before = [event for _, event, _ in device.sites.lines]
            rig.app.load(session(rig.allow, active=rig.focused))
            timeline = browse(device, name, 14_000, [
                "taps off", "wait 500", "mark", OPEN_CHROME, "wait 500", "taps on"])
        else:
            # Schedules start on the minute.
            starts = (int(time.time()) // 60 + 1) * 60_000
            device.set_clock(starts - 45_000)
            up, wall = device.clocks()
            rig.app.load(session(rig.allow, active=False, **(starting(way, starts) if rig.focused else {})))
            left = up + starts - wall - device.clocks()[0]
            if left < 15_000:
                raise RigError(f"Only {left} ms were left to open the page before focus started")
            timeline = browse(device, name, left + 12_000, ["taps off", "wait 500", *scrolled, "taps on"])
            timeline.start, before = up + starts - wall, []
        bar = [event for event in before if event in ("high", "low")] + [
            event for at, event in sorted((at, event) for of, event, at in timeline.log if of == app)
            if event in ("high", "low") and (way == "tap" or at < timeline.start)]
        if not bar or way != "tap" and bar[-1] == "low":
            raise RigError("The address bar didn't scroll away")
        if bar[-1] == "low" and not rig.focused:
            raise NotOffered("Chrome shows its address bar again by itself once it comes back.")
        timeline.happened = True
        timeline.under = {"way": way, "began_ms": next((at - timeline.start for at in device.notices() if at >= timeline.start), None)}
        if app == ALLOWED:
            since, touches = timeline.step("taps on"), timeline.events(ALLOWED, "touch")
            timeline.under["reached"] = {
                "opened": bool(touches), "stayed": timeline.end - max(touches, default=0) < 1_500, "touched": bool(touches),
                "under_cover_ms": timeline.covered(WHOLE, max(since, timeline.start), timeline.end, 10)}
        return timeline
    return play


def starting(way, at):
    """The saved state of a session that starts at this time."""
    if way == "break":
        return {"timedModeReactivations": {"study": at}}
    start, end = (time.gmtime(at / 1000 + more) for more in (0, 3_600))
    return {"schedules": [{"id": "work", "name": "Work", "linkedModeIds": ["study"], "hasEndTime": True, "timeSlot": {"dayTimes": [
        {"day": start.tm_wday + 1, "startHour": start.tm_hour, "startMinute": start.tm_min,
         "endHour": end.tm_hour, "endMinute": end.tm_min}]}}]}


def website_swipe_back(ms):
    def play(rig, name):
        """From an allowed site back to the blocked one with the gesture from the edge, in so many ms."""
        device = rig.device
        width, height = device.size()
        before = navigation(device, "swipe")
        try:
            return browse(device, name, 28_000 + ms, [
                "taps off", "wait 500", OPEN_SITE, "wait 8000", *typing(f"https://{ALLOWED_HOST}/"), ENTER, "wait 3000", "mark",
                f"sh input swipe 2 {height // 2} {width * 6 // 10} {height // 2} {ms}", "wait 500", "taps on"])
        finally:
            navigation(device, before)
    return play


def back_gesture(device, way):
    """The steps of Android's gesture from the edge, of which the last one lets go."""
    width, height = device.size()
    at = lambda part: f"{max(2, round(width * part))} {height // 2}"
    move = lambda *parts: [step for part in parts for step in (f"sh input motionevent MOVE {at(part)}", "wait 200")]
    if way == "quick":
        return [f"sh input swipe {at(0)} {at(0.6)} 300"]
    return [f"sh input motionevent DOWN {at(0)}", *move(0.1, 0.2, 0.3, 0.4, 0.5, 0.6), "wait 1500",
            *(move(0.4, 0.2, 0.05) if way == "taken back" else []),
            f"sh input motionevent UP {at(0 if way == 'taken back' else 0.6)}"]


def website_swipe_out(home):
    def play(rig, name):
        """An allowed app, or the home screen, and the blocked site above it in Chrome. Then the gesture back out of it."""
        device, way = rig.device, ("quick", "slow")[(rig.turn - 1) % 2]
        if not device.sites:
            open_chrome(device)
        before = navigation(device, "swipe")
        try:
            device.home()
            if home and "an icon" not in rig.spots:
                time.sleep(1)
                rig.spots["an icon"] = attempt(lambda: middle(button(device.read(), "phone|messages|gmail|photos|youtube").box))
            if not home:
                device.start(ALLOWED)
            time.sleep(1.5)
            icon = rig.spots.get("an icon")
            tap = "taps on" if not home else "wait 0" if isinstance(icon, RigError) else "sh input tap {} {}".format(*icon)
            gesture = back_gesture(device, way)
            timeline = browse(device, name, 20_000, [
                "taps off", "wait 500", OPEN_SITE, "wait 8000", "mark", *gesture, "wait 500", tap, "wait 3000"])
        finally:
            navigation(device, before)
        # When the finger was surely up: once the swipe was over, or from the command that lifts it.
        steps = [at for at, _ in timeline.steps if at >= timeline.start]
        let_go = steps[2] if way == "quick" else timeline.step(gesture[-1])
        tapped = timeline.step(tap)
        if home:
            shown = [(screen, at) for screen, event, at in device.screens() if event == "resume" and timeline.start <= at < timeline.end]
            launcher = [at for screen, at in shown if "launcher" in screen.lower()]
            touched = None if tap == "wait 0" else any(at >= tapped and "launcher" not in screen.lower() for screen, at in shown)
            reached = {"opened": bool(launcher), "stayed": None, "touched": touched}
        else:
            first, then = ([at for at, *_ in timeline.taps if at >= tapped] + [timeline.end] * 2)[:2]
            opened = timeline.events(ALLOWED, "resume")
            reached = {"opened": bool(opened),
                       "stayed": bool(opened) and timeline.left_front(ALLOWED, opened[0], timeline.end) is None,
                       "touched": any(first <= at < then for at in timeline.events(ALLOWED, "touch"))}
        timeline.under = {"way": way, "reached": reached | {
            "under_cover_ms": timeline.covered(WHOLE, let_go, timeline.end, 10)}}
        return timeline
    return play


def website_swipe_taken_back(rig, name):
    """The same gesture out of a blocked site, but the finger goes back to the edge before it lets go."""
    device = rig.device
    if not device.sites:
        open_chrome(device)
    before = navigation(device, "swipe")
    try:
        device.start(ALLOWED)
        time.sleep(1.5)
        return browse(device, name, 18_000, [
            "taps off", "wait 500", OPEN_SITE, "wait 8000", "mark", *back_gesture(device, "taken back"), "wait 500", "taps on"])
    finally:
        navigation(device, before)


OPEN_SITE = f"sh am start -a android.intent.action.VIEW -d https://{BLOCKED_HOST}/ {CHROME}"
EMPTY_TAB = f"sh am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d about:blank {CHROME}"
OPEN_CHROME = f"sh am start -a android.intent.action.MAIN {CHROME}"
ENTER, BACK = "sh input keyevent ENTER", "sh input keyevent BACK"


def typing(address):
    """The steps that type something into Chrome's address bar.

    In run 53142195058 each letter took about 0.4 s on API 31, and a command lost what it hadn't typed after 10 s."""
    return ["tapat 45 6", "wait 1500",
            *(f"sh input text {address[at:at + 12]}" for at in range(0, len(address), 12)), "wait 500"]


def browse(device, name, ms, script):
    """Play a script with Chrome at the local sites, and add what they saw on the device's clock."""
    if not device.sites:
        open_chrome(device)
    device.sites.offset = device.clocks()[0] - time.monotonic() * 1000
    device.sites.log()
    return device.probe(name, ms, script)


def open_chrome(device):
    """Serve the sites and point Chrome at them. It reads the flags only as the app under debugging."""
    device.sites = Sites(device.out, BLOCKED, ALLOWED)
    hosts = ", ".join(f"MAP {host}:443 10.0.2.2:{PORT}" for host in (BLOCKED_HOST, ALLOWED_HOST, STALLED_HOST))
    flags = f'chrome --disable-fre --no-first-run --ignore-certificate-errors --host-resolver-rules="{hosts}"\n'
    device.sh("cat > /data/local/tmp/chrome-command-line; chmod 644 /data/local/tmp/chrome-command-line", stdin=flags)
    device.sh(f"am set-debug-app --persistent {CHROME}")
    device.sh(f"pm grant {CHROME} android.permission.POST_NOTIFICATIONS", check=False)
    device.sh(f"am force-stop {CHROME}")
    device.sh(f"am start -a android.intent.action.VIEW -d https://{ALLOWED_HOST}/ {CHROME}")
    try:
        device.wait("Chrome to open the local site", lambda: device.sites.lines, timeout=60)
    except RigError:
        (device.out / "chrome-failed.png").write_bytes(device.run("exec-out", "screencap", "-p", binary=True))
        raise
    time.sleep(3)


def zone_command(api, zone):
    return f"cmd alarm set-timezone {zone}" if api >= 31 else f"su 0 service call alarm 3 s16 {zone}"


def opens(seconds):
    """Keep opening the blocked app, which does nothing while it's open already."""
    return [OPEN, "wait 2000"] * (seconds // 2)


def running(kind, now, left):
    """The saved state of a session that has this many ms to go."""
    if kind == "timed":
        return {"timedModeDeactivations": {"study": now + left}, "puckStartedAt": {"study": now - 60_000}}
    end = now + left
    hours = {"startHour": 12, "startMinute": 0, "endHour": 13, "endMinute": 0}
    return {"manuallyActivatedModes": [], "puckStartedAt": {}, "activeSchedules": ["work"],
            "scheduleLastStartedAt": {"work": end - 3_600_000},
            "schedules": [{"id": "work", "name": "Work", "linkedModeIds": ["study"], "hasEndTime": True,
                           "timeSlot": {"dayTimes": [{"day": time.gmtime(end / 1000).tm_wday + 1} | hours]}}]}


def begin(rig, kind, now, left):
    """Start a session that ends by itself, or nothing with focus off."""
    if rig.focused:
        rig.app.focus(session(rig.allow, **running(kind, now, left)))
    else:
        rig.app.load(session(rig.allow, active=False))
    rig.device.home()


def until_end(rig, name, end, script, keep_log=False):
    """Play the script to 25 s after the real end of the session, and time only up to that end."""
    timeline = rig.device.probe(name, end - rig.device.clocks()[0] + 25_000, script, after=[],
                                focus_ends=end, keep_log=keep_log)
    timeline.end = end
    return timeline


def clock(kind):
    def play(rig, name):
        """Clock 2 h ahead for 20 s, then back, then a time zone 13 h ahead. None of it may end the session."""
        device, left = rig.device, 100_000
        # The session ends at 13:00 today.
        now = int(time.time()) // 86_400 * 86_400_000 + 13 * 3_600_000 - left
        device.set_clock(now)
        end = device.clocks()[0] + left
        begin(rig, kind, now, left)
        timeline = until_end(rig, name, end, [
            "wait 500", "mark", *opens(4), "clock 7200000", *opens(20), "clock -7200000", *opens(8),
            f"sh {zone_command(device.api, 'Pacific/Auckland')}", "loop", *opens(2)])
        # The two readings are about 20 s apart, on clocks 2 h apart.
        walls = [wall - up for up, wall in timeline.clocks]
        if len(walls) != 2 or abs(walls[0] - walls[1] - 7_200_000) > 5_000:
            raise RigError(f"The clock didn't move as asked: {timeline.clocks}")
        return timeline
    return play


def restart(rig, name):
    """The phone restarts in the middle of a timed session."""
    device, left = rig.device, 240_000
    device.set_clock(int(time.time() * 1000))  # The emulator takes the host's time again when it restarts.
    now = device.clocks()[1]
    begin(rig, "timed", now, left)
    time.sleep(3)
    device.restart_phone()
    up, wall = device.clocks()
    ahead = round(wall - time.time() * 1000)  # Of this computer's clock.
    if abs(ahead) > 5_000:
        raise RigError("The clock changed during the restart")
    if now + left - wall < 20_000:
        raise RigError("The restart took nearly all of the session")
    timeline = until_end(rig, name, up + now + left - wall, [CONNECTIONS, "wait 500", "mark", "loop", *opens(2)],
                         keep_log=True)
    life = device.life(timeline.processes)
    timeline.under = timeline.connecting(BLOCKED) | {
        "clock_ahead_ms": [ahead, round(device.clocks()[1] - time.time() * 1000)],
        "life": life, "process_at_ms": next((at for at, text in life if "Start proc" in text), None)}
    return timeline


def update(then=None):
    def play(rig, name):
        """The app is updated from the old build during a session, and nobody opens it afterwards."""
        device = rig.device
        before = TouchGrass(device, rig.before, rig.app.accessibility)
        if rig.focused:
            before.focus(session(rig.allow))
        else:
            before.load(session(rig.allow, active=False))
        device.home()
        device.sh("logcat -c", check=False)
        device.install(rig.app.apk)
        time.sleep(10)
        if then:
            then(rig)
        reads = may_read_windows(device)
        if device.evidence:
            rig.app.explain(f"{name}-updated")
        timeline = device.probe(name, 11_000, ["wait 500", "mark", OPEN])
        timeline.under = reads
        return timeline
    return play


@contextmanager
def the_normal_app():
    """For a while it's about the app that people already have, and not about the build that is tried."""
    global TG, DETECTOR
    tried = TG, DETECTOR
    TG, DETECTOR = NORMAL, DETECTOR.replace(TG, NORMAL)
    try:
        yield
    finally:
        TG, DETECTOR = tried


def side_by_side(rig, name):
    """A test version comes beside the normal app, which had a mode whose focus is over. A call, the phone app and the way out by
    Recover access, and then the normal app is opened once while the test version's focus is on."""
    device = rig.device
    if TG == NORMAL:
        raise NotMeasured("This build has the normal app's own id")
    with the_normal_app():
        normal = TouchGrass(device, rig.before, rig.app.accessibility)
        normal.focus(session(rig.allow))
        normal.load(session(rig.allow, active=False))
        device.home()
        device.sh(f"am force-stop {TG}")
        had = normal.saved()
    rig.app = TouchGrass(device, rig.app.apk, rig.app.accessibility)
    rig.load()
    tried = {part: play(rig, f"{name}-{part}").under for part, play in (
        ("call", incoming_call(False)), ("dialer", phone(DIALER, "(?i)dialer")), ("recovery", recover_with_cover))}
    rig.load()
    with the_normal_app():
        device.start(TG, "", MAIN)
        time.sleep(5)
        opens = device.top() == TG
        has = normal.saved()
        changed = [key for key in had | has if had.get(key) != has.get(key)]
    device.home()
    timeline = device.probe(name, 11_000, ["wait 500", "mark", OPEN])
    call, dialer, out = (part["reached"] for part in tried.values())
    # The emulator's modem drops some calls by itself once they are answered.
    touched = [call["touched"] or call.get("dropped_ms") is not None, dialer["touched"], out["touched"]]
    timeline.under = {"beside": tried | {"normal_changed": changed, "normal_opens": opens}, "reached": {
        "opened": all(part["opened"] for part in (call, dialer, out)), "touched": all(touched),
        "stayed": all(part["stayed"] for part in (call, dialer, out)),
        "under_cover_ms": max(part["under_cover_ms"] or 0 for part in (call, dialer, out)),
        "cover_once_answered_ms": call.get("cover_once_answered_ms")}}
    return timeline


def may_read_windows(device):
    """Whether Touch Grass's service may read which windows are open: by Android, or None if it isn't connected, and by
    the last trace of it, or None without one."""
    def last(pattern, said):
        found = re.findall(pattern, said)
        return bool(int(found[-1]) & 1) if found else None

    return {"may_read_windows": last(r"Service\[label=Touch Grass,.*?capabilities=(\d+)", device.sh("dumpsys accessibility")),
            "traced_reading": last(r"may-read-windows=(\d+)", device.sh("logcat -d -v raw -s TGEscape:I", check=False))}


def killed(rig):
    """Android ends Touch Grass's process, as it does for memory. That isn't a force stop."""
    process = rig.device.sh(f"pidof {TG}")
    rig.device.sh(f"su 0 kill -9 {process}")
    rig.device.wait("Touch Grass's old process to end", lambda: rig.device.sh(f"pidof {TG}", check=False) != process)
    time.sleep(10)


def switched(rig):
    """Someone turns the accessibility service off and on again, and nothing else."""
    rig.app.connect(stop=False)
    time.sleep(10)


def restarted(rig):
    rig.device.restart_phone()
    # If it never comes back, that's a result too.
    attempt(lambda: rig.device.wait("the accessibility service", rig.app.ready, timeout=60))
    time.sleep(10)


def killed_twice(rig, name):
    """Touch Grass crashes while the blocked app opens, and once more when it blocks again."""
    crash, reopen = f"sh am crash {TG}", [OPEN, "seen 3000", "gone 500"]
    # The rest is for a first recovery that takes long. With focus off nothing blocks, so no crash comes.
    timeline = rig.device.probe(name, 215_000 if rig.focused else 20_000, [
        CONNECTIONS, "wait 500", "mark", *reopen, OPEN, crash, *reopen * 3, OPEN, crash, "loop", *reopen])
    crashes = [at for at, step in timeline.steps if step == crash]
    if len(crashes) == 2:
        timeline.end = min(timeline.end, crashes[1] + 90_000)
    life = rig.device.life(timeline.processes)
    spans = list(zip(crashes, [*crashes[1:], timeline.last]))
    timeline.under = {"after_crash_ms": [timeline.longest_use(BLOCKED, start, min(end, timeline.end))
                                         for start, end in spans],
                      "covered_after_crash_ms": [timeline.covered(WHOLE, start, min(end, timeline.end), 10) for start, end in spans],
                      "back": [came_back(timeline, life, *span) for span in spans], "life": life}
    return timeline


def came_back(timeline, life, start, end):
    """When each service was back after a crash, in ms, and what Android started the process for."""
    def first(*words):
        return next(((at - start, text) for at, text in life
                     if start < at < end and all(word in text for word in words)), (None, None))
    _, started = first("Start proc")
    return {"started_ms": first("Start proc")[0], "started_for": started and started.split(" for ", 1)[1],
            "blocker_ms": first("am_foreground_service_start", "BlockerService")[0],  # From Android 12.
            "accessibility_ms": next((at - start for at, on in timeline.connections if on and start < at < end), None)}


def broken(hangs=None, first=False, twice=False):
    def play(rig, name):
        """Touch Grass crashes with its cover up, or stands still for 30 s. What nobody may lose opens next, 3 s apart. The timed part
        is the blocked app, opened once more when Touch Grass has had 10 s: from the crash, from when its main thread began to hang, or
        from when its whole process went on."""
        device = rig.device
        # Only our traced builds can hang their main thread alone.
        frozen = hangs == "process" or hangs == "main" and not rig.build.startswith("trace")
        # Before Android 12 a crash within a minute of the last one counts as a repeated one, whatever the setting says.
        time.sleep(max(0, rig.spots.get("last crash", 0) + 65 - time.monotonic()))
        with error_dialogs(device, first, interval=20_000):
            process = device.sh(f"pidof {TG}", check=False)
            fault, mends = ((f"sh su 0 kill -STOP {process}", f"sh su 0 kill -CONT {process}") if frozen else
                            ("sh am broadcast -a org.touchgrass.trace.HANG --el ms 30000",) * 2 if hangs else (f"sh am crash {TG}",) * 2)
            opens = [step for _, start, _ in NEXT for step in (start, "wait 3000")]
            try:
                timeline = device.probe(name, 65_000 if frozen else 45_000, [
                    "taps off", CONNECTIONS, "wait 500", OPEN, "wait 3000", *([fault, "wait 10000", OPEN, "wait 3000"] if twice else []),
                    fault, *opens, *(["wait 21000", mends, "wait 10000"] if frozen else ["close Application Error", "wait 1000"]),
                    "mark", "taps on", OPEN, "wait 5000"], after=[])
            finally:
                if frozen:
                    device.sh(f"su 0 kill -CONT {process}", check=False)
        rig.spots["last crash"] = time.monotonic()
        device.close_dialogs()
        at = {step: at for at, step in timeline.steps}
        over, screens = {}, device.screens()
        for what, start, screen in NEXT:
            until = at[start] + 3_000
            came = next((shown for activity, event, shown in screens
                         if event == "resume" and at[start] <= shown < until and re.search(screen, activity)), None)
            over[what] = {"opened": came is not None, "under_cover_ms": timeline.covered(WHOLE, came or at[start], until, 10)}
        life = device.life(timeline.processes)
        timeline.under = {
            "over": over, "under_cover_ms": max(each["under_cover_ms"] for each in over.values()), "life": life,
            "cover_up": bool(timeline.covers(WHOLE, at[fault] - 500, at[fault], 10)), "error_dialog": any(timeline.dialog),
            "stood_still": hangs and ("the whole process" if frozen else "the main thread"),
            "asked_again_ms": timeline.start - at[mends], "back": [came_back(timeline, life, at[mends], timeline.last)]}
        return timeline
    return play


def film(rig, key, tries):
    """Film a route until the use in the film lies within that of its row's own tries. Filming can slow a phone down, and
    then the film would show something else than the row says. After three films there is none."""
    said = {"route": key, "build": rig.build, "row_ms": None, "films_ms": [], "kept": None}
    if not tries:
        return said
    least, most = said["row_ms"] = [min(run["longest_ms"] for run in tries), max(run["longest_upper_ms"] for run in tries)]
    for name in "clip1", "clip2", "clip3":
        run = attempt(lambda: rig.play(key, name))
        if isinstance(run, RigError):
            print(key, name, run, flush=True)
            continue
        said["films_ms"].append([run["longest_ms"], run["longest_upper_ms"]])
        if run["opened"] and least <= run["longest_ms"] and run["longest_upper_ms"] <= most:
            said["kept"] = f"{rig.build}-{key}-{name}.mp4"
            break
    for path in rig.device.out.glob(f"{rig.build}-{key}-clip*.mp4"):
        if path.name != said["kept"]:
            path.unlink()
    return said


def attempt(work):
    """A fault of the rig costs one route and not the others of its group, which still get their results."""
    try:
        return work()
    except RigError as error:
        return error
    except Exception:
        return RigError(traceback.format_exc())


class Bare:
    """No blocker at all, to tell what Android does by itself."""
    accessibility = False

    def __init__(self, device):
        device.run("uninstall", TG, check=False)

    def load(self, state):
        pass

    focus = load

    def ready(self):
        return True

    def explain(self, name):
        pass


class Route:
    def __init__(self, play, proof="resume", opened="resume", allowed=None,
                 touch=True, own_state=False, note=None, stays=False, ends=False, steady=True, reach=False, spread=None,
                 before=False, behind=None, hushed=False, turns=False, real=False):
        self.play = play
        self.proof = proof          # What the blocked app has to log in a control for it to be this route.
        self.opened = opened        # What it has to log in each run, or None if frames of it are enough.
        self.allowed = allowed      # Least share of the screen the allowed app has to keep, in thousandths.
        self.touch = touch          # Whether the blocked app can be touched at all this way.
        self.own_state = own_state  # Loads its own session, so the group's is loaded again afterwards.
        self.note = note
        self.stays = stays          # Tests only that something allowed opens and stays, not an escape.
        self.ends = ends            # The session ends during the run, and the app has to be usable again.
        self.steady = steady        # The accessibility service has to stay on for the run to count.
        self.reach = reach          # Something nobody may lose has to open, stay, take touches and stay uncovered.
        self.spread = spread        # There are more controls: one for every so many runs, at the same moment as that one.
        self.before = before        # The blocked app is open before the timed part.
        self.behind = behind        # What an escape is that the same runs show. It gets a row of its own.
        self.hushed = hushed        # Leaving the blocked app stops its sound, so a block has to stop it too.
        self.turns = turns          # Focus goes off and on between the runs, or else all controls come first.
        self.real = real            # It opens real apps, whose colours the rig doesn't know.


PHONE = "The number is made up, and calls go no further than the emulator's modem."
# When something else opens: so many ms after the blocked app came up, or after it left the front for the home screen.
SOON = [*(("comes", ms) for ms in (50, 100, 150, 200, 250, 300, 400, 500, 600, 700, 800, *range(900, 1550, 50), 1600, 2000)),
        *(("leaves", ms) for ms in (0, 100, 200, *range(300, 850, 50)))]
LEFT = [("leaves", ms) for ms in (0, 50, 100, 150, 200, 250, 300, 400, 500, 600)]
LEAVING = (" The blocked app starts to play 1.5 s after it opened. Some builds then go Home by themselves, and the dialer is "
           "asked for 0 to 600 ms after the app left the front for that, or 3 s after it opened if it doesn't.")
# Around the HOME of a block that was left alone for 5 s.
RESTED = [("comes", ms) for ms in range(4_400, 6_000, 40)]
AT_HOME = " It opens 4.4 to 6 s after the blocked app came up. Some builds go Home by themselves around then, and it has to stay."
# Around the HOME for an app that starts a new sound 1.5 s after it opened. That came 1.7 to 2.3 s after the app did.
SOUNDING = [("comes", ms) for ms in range(1_500, 2_300, 13)]
AT_SOUND = (" The blocked app starts to play 1.5 s after it opened, and the dialer is asked for 1.5 to 2.3 s after. Some builds go Home "
            "for that sound around then, and a HOME that is sent just after the request could take the dialer away.")
RACE_MS, ENOUGH_RACES = 250, 10  # A HOME this soon after the request is a race. The row needs so many of them to say held.
CLOCK = "The app is opened over and over until the session's real end."
RECENTS_AFTER = 600, 100, 300, 5_000
RINGS = range(500, 1_700, 60)  # So many ms after the blocked app came up, which is 0.3 to 1.5 s after its block.
MENU_AFTER = 0.3, 0.8, 1.3, 1.8, 2.3, 2.8
COLOURS = "colours 8000"  # Until a key of any dialer is touched.
# What opens after Touch Grass crashed or hung, and what Android's log calls it.
NEXT = (("the emergency dialer", f"sh am start {EMERGENCY}", "EmergencyDialer"), ("the phone app", f"sh am start {DIALER}", "(?i)dialer"),
        ("an allowed app", f"sh am start -n {ALLOWED}/{SCREEN}", "Screen"))
BROKEN = ("Android's dialogs about crashed apps come up here, as on any phone. The emergency dialer, the phone app and an allowed app "
          "opened one after the other, 3 s apart. Timed is the blocked app, opened at least 10 s later.")
BUTTON = "The button's place is read before each try. Only what Android's own lock screen opens counts."
LIVE = (f"Recents opened {', '.join(map(str, RECENTS_AFTER))} ms after the app, by run, and left open for 10 s. "
        "Only a card whose colours keep moving counts as use, not a still picture.")
LATER_MS = 250  # A call or a dialer may usually come up this much later than with focus off.
RINGING_MS = 3_000  # A call rings for this long before the rig looks for the button to answer it.
ENOUGH = 3  # Controls with the same delay that it takes to say when Recents came into sight.
TAKEN_BACK = (f"The swipe for Recents came {', '.join(map(str, RECENTS_AFTER))} ms after the app, by run, and was taken back "
              "before the finger let go.")
UNDER = "Opened under a window that takes every touch, so use means that the app can be seen."
BUSY = ("Opened right after Touch Grass's own screen. Counts only if its main thread was still busy when the blocked "
        "app came to the front, by how long it took to answer a question from outside.")
HIDDEN_BAR = "Focus starts with Chrome's address bar scrolled away. Timed from the planned start, or from when Chrome comes back."
SWIPE_OUT = ("Android's gesture from the edge leads out of a blocked site, by turns in 300 ms and over 3 s with a pause before "
             "letting go. The time under the cover counts from letting go, and the first tap comes 500 ms after that.")
HANGS = ("The app's main thread is busy for 2 s{} right after its first picture. That picture stands still, which counts here, and "
         "touches count from when they were made, not from when the app got to them.")
PIP = "Picture-in-picture takes no touches, so use means that it plays on screen."
STALLED_TAB = "In a new tab an address is entered whose server never answers. Then "
UPDATED = "Timed 10 s after the update from the old build. Nobody opens Touch Grass."
SHADE = ("The shade is open for 3 s, closed, and open again at once for 3 s. Then the place of the app is touched for 4 s, which "
         "closes it, and it is opened once more and stays open to the end, 40 s after the second time. Full means all the way down, "
         "and otherwise it stops at the quick settings.")
REAL_APPS = ("Only what is in sight counts here, without a touch. At most: from the app's first own drawing in Android's log, which can "
             "come before its first picture. At least: while half of what it always shows in the end, and its starting picture "
             "doesn't, was in sight.")
ROUTES = {
    "cold_open": Route(cold_open),
    "words": Route(words(True), touch=False),
    "words_without_home": Route(words(False), touch=False, own_state=True, note="Touch Grass has no usage access."),
    "phone_changed": Route(phone_changed, touch=False, note="For the rig alone. The next route has to find the phone as it was."),
    "app_hangs": Route(hanging(False), note=HANGS.format("")),
    "app_keeps_hanging": Route(hanging(True), note=HANGS.format(", again and again with 100 ms in between,")),
    "quick_reopen": Route(quick_reopen),
    "reopen_from_home": Route(reopen_from_home),
    "inside_tap": Route(inside_tap, proof="touch"),
    "inside_new_surface": Route(inside_new_surface, before=True, note="Timed from when Touch Grass went on."),
    "inside_left_over": Route(inside_left_over, touch=False),
    "home_from_cover": Route(home_from_cover("button"), touch=False),
    "home_from_cover_gesture": Route(home_from_cover("swipe"), touch=False),
    # Android may give the allowed app as little as a quarter of a split screen.
    "split_blocked_top": Route(split(True), proof="windowed", opened="windowed", allowed=150),
    "split_blocked_bottom": Route(split(False), proof="windowed", opened="windowed", allowed=150),
    "split_taken_over": Route(split_taken_over, proof="windowed", opened="windowed", allowed=150),
    "phone_dialogs": Route(phone_dialogs, proof="windowed", opened="windowed",
                           note="The phone app beside it opens and closes a dialog every 300 ms."),
    "popup": Route(popup, proof="windowed", opened="windowed", allowed=300),
    "popup_full_screen": Route(popup_full_screen, proof="unwindowed", opened="unwindowed"),
    "overlay_modal": Route(overlay_modal(False), allowed=500, touch=False, note=UNDER),
    "overlay_modal_first": Route(overlay_modal(True), allowed=500, touch=False, own_state=True,
                                 note=UNDER + " The window was open before Touch Grass started."),
    "system_dialog": Route(system_dialog, allowed=300, touch=False, own_state=True, note=UNDER),
    "chat_head": Route(chat_head, proof="float", opened="float", allowed=300),
    "pip_on_leaving": Route(pip_on_leaving(), proof="pip", allowed=500, touch=False, spread=1, note=PIP),
    "pip_with_sound": Route(pip_on_leaving(sound=True), proof="pip", allowed=500, touch=False, note=PIP),
    "pip_before_focus": Route(pip_before_focus, proof=None, opened=None, allowed=500, touch=False, own_state=True,
                              note=PIP + " Timed from the blocker service starting, which includes its start-up."),
    "own_screen": Route(own_screen, own_state=True,
                        note="Opened 200, 600 and 1500 ms after Touch Grass's own screen, by run. That was its first "
                             "opening in a process started some seconds before."),
    "recover_with_cover": Route(recover_with_cover, own_state=True, reach=True,
                                note="From the button on a cover to the end of focus by Recover access, and then the blocked app for 10 s."),
    "busy_blocked": Route(busy_blocked, own_state=True, note=BUSY),
    "busy_allowed": Route(busy_allowed, own_state=True, stays=True, note=BUSY),
    "recents_return": Route(recents_return, spread=1),
    "recents_live": Route(recents_live("button"), touch=False, spread=1, note=LIVE),
    "recents_live_gesture": Route(recents_live("swipe"), touch=False, spread=1, note=LIVE),
    "recents_taken_back": Route(recents_live("back"), touch=False, spread=1, note=TAKEN_BACK),
    "notification": Route(notification),
    "bubble": Route(bubble),
    "over_lock_screen": Route(over_lock_screen),
    "over_lock_screen_unlocked": Route(unlocked_under_it, before=True, note="The app was open over the lock screen. Timed from the last "
                                       "key of the PIN."),
    "blocked_call_locked": Route(blocked_call_locked, reach=True, spread=3, note="The blocked app shows its call over the lock screen: "
                                 "in a new screen in odd runs, and in even ones in the one that was covered before the phone was locked. "
                                 "In runs 3, 4, 7, 8, 11 and 12 it also sets Android's audio mode for a call."),
    "allowed_after_block": Route(allowed_app(SOON), allowed=700, stays=True,
                                 note="Opened 50 to 2000 ms after the blocked app came up, or 0 to 800 ms after it left the front."),
    "dialer": Route(phone(DIALER, "(?i)dialer"), reach=True, spread=1, note=PHONE),
    "emergency_dialer": Route(phone(EMERGENCY, "EmergencyDialer"), reach=True, spread=1),
    "call": Route(phone(CALL, "(?i)incall", ends_call=True), reach=True, spread=1, note=PHONE),
    "dialer_cold": Route(phone(DIALER, "(?i)dialer", cold=True), reach=True, spread=1,
                         note=PHONE + " The phone app is closed for good before each try, so its process has to start."),
    "dialer_after_block": Route(phone(DIALER, "(?i)dialer", SOON), reach=True, spread=4, note=PHONE),
    "emergency_dialer_after_block": Route(phone(EMERGENCY, "EmergencyDialer", SOON), reach=True, spread=4),
    "dialer_after_home": Route(phone(DIALER, "(?i)dialer", LEFT, opening=opening_with_sound(1_500, True)), reach=True,
                               spread=2, note=PHONE + LEAVING),
    "emergency_dialer_after_home": Route(phone(EMERGENCY, "EmergencyDialer", LEFT, opening=opening_with_sound(1_500, True)),
                                         reach=True, spread=2, note=LEAVING),
    "dialer_at_home": Route(phone(DIALER, "(?i)dialer", RESTED), reach=True, spread=4, note=PHONE + AT_HOME),
    "emergency_dialer_at_home": Route(phone(EMERGENCY, "EmergencyDialer", RESTED), reach=True, spread=4, note=AT_HOME),
    "emergency_dialer_at_sound": Route(phone(EMERGENCY, "EmergencyDialer", SOUNDING, opening=opening_with_sound(1_500, True)),
                                       reach=True, spread=4, note=AT_SOUND),
    "real_apps": Route(real_apps, touch=False, note=REAL_APPS, spread=1, real=True),
    "allowed_cold": Route(allowed_cold, reach=True, spread=1, note="An allowed app 1.5 s after the blocked one. It is closed for good "
                                                                   "before each try, so its process has to start. Its first picture is its "
                                                                   "own, not Android's start window."),
    "allowed_at_home": Route(allowed_app(RESTED), allowed=700, stays=True, note=AT_HOME),
    "incoming_call": Route(incoming_call(False), reach=True, spread=1, before=True, note=PHONE, behind=Route(
        None, before=True, touch=False, note="The blocked app in the top half, from the call coming in until well after it was answered.")),
    "incoming_call_vibrate": Route(incoming_call(False, vibrates=True), reach=True, spread=1, note=PHONE),
    "incoming_call_locked": Route(incoming_call(True), reach=True, spread=1, note=PHONE),
    "call_turns": Route(incoming_call(False), reach=True, turns=True, note=PHONE + " Focus went off and on in turns: off, on, on, off and so on."),
    "call_at_home": Route(incoming_call(False, before=left_for_home), reach=True, turns=True, note=PHONE + " The blocked app was opened "
                          "and left first, so the phone rings at the home screen and no cover is up. Focus went off and on in turns."),
    "call_after_block": Route(call_after_block, reach=True, spread=1, note=PHONE + " It rings 0.5 to 1.6 s after the blocked app came "
                              "up, and Answer is touched as soon as it can be seen."),
    "power_menu": Route(power_menu(True), reach=True, spread=1),
    "power_menu_alone": Route(power_menu(None), reach=True, spread=1, note="The blocked app had the whole screen. The power key went down "
                              f"{', '.join(map(str, MENU_AFTER))} s after it was opened, by turns, and Emergency was touched about 3 s later. "
                              "Some builds go Home by themselves around then."),
    "power_menu_bottom": Route(power_menu(False), reach=True, spread=1, note="The blocked app is in the bottom half."),
    "power_menu_behind": Route(power_menu_behind(True), before=True),
    "power_menu_bottom_behind": Route(power_menu_behind(False), before=True, note="The blocked app is in the bottom half."),
    "shade": Route(shade(False, "notifications"), spread=1, note=SHADE),
    "shade_full": Route(shade(False, "settings"), spread=1, note=SHADE),
    "shade_split": Route(shade(True, "notifications"), proof="windowed", opened="windowed", spread=1, note=SHADE),
    "shade_split_full": Route(shade(True, "settings"), proof="windowed", opened="windowed", spread=1, note=SHADE),
    "shade_later": Route(shade(False, "notifications", (300, 450, 600)), spread=1, note="The shade is closed and then opened again "
                         "300, 450 or 600 ms later, by turns, which a person can do too. The rest is as in `shade`."),
    "emergency_button": Route(emergency_button(False), reach=True, spread=1, note=BUTTON),
    "emergency_button_after_cover": Route(emergency_button(True), reach=True, spread=1, note=BUTTON),
    "emergency_dialer_over_app": Route(emergency_dialer_over_app, reach=True, spread=1),
    "shy_app": Route(shy_app, reach=True),
    "permission_dialog": Route(permission_dialog, reach=True),
    "silent": Route(silent),
    "sound": Route(sound(), note="The app plays at once, and goes on until it is stopped."),
    "sound_later": Route(sound(5_000, pauses=True), hushed=True,
                         note="The app starts to play 5 s after it opened, and pauses when it is left."),
    "sound_over_music": Route(sound(3_000, pauses=True, music=True), hushed=True,
                              note="An allowed app's music plays. The blocked app starts its own sound 3 s after it "
                                   "opened, and pauses when it is left."),
    "playing_before_focus": Route(playing_before_focus, own_state=True,
                                  note="The app was playing before focus started. That its sound may go on is a known limit."),
    "music": Route(music, reach=True, note="An allowed app's music has to play on through a block."),
    "website": Route(website, allowed=500, note="Local stand-ins for both sites, in the image's own Chrome."),
    "website_stalled": Route(website_stalled, proof="touch", before=True,
                             note="Timed for 15 s from the moment an address was entered whose server never answers. Counts "
                                  "only if the old page stays and takes touches with focus off."),
    "website_new_tab_stalled": Route(website_new_tab_stalled("switcher"), proof="touch",
                                     note=STALLED_TAB + "the blocked site's tab is picked in Chrome's tab switcher."),
    "website_new_tab_stalled_back": Route(website_new_tab_stalled("back"), proof="touch",
                                          note=STALLED_TAB + "Back is pressed twice and Chrome opened again."),
    "website_back": Route(website_back, reach=True, note="An allowed site, a blocked one in the same tab, and Back."),
    **{f"website_hidden_bar_{way}": Route(website_hidden_bar(BLOCKED_HOST, BLOCKED, way), proof="touch", before=True,
                                          own_state=True, note=HIDDEN_BAR) for way in ("tap", "schedule", "break")},
    "website_hidden_bar_allowed": Route(website_hidden_bar(ALLOWED_HOST, ALLOWED, "schedule", "break", "tap"), reach=True,
                                        own_state=True, note=HIDDEN_BAR + " The site is allowed and has to stay."),
    "website_swipe_back": Route(website_swipe_back(300), note="From an allowed site, with Android's gesture."),
    "website_swipe_back_slow": Route(website_swipe_back(3_000), note="The same gesture drawn over 3 s."),
    "website_swipe_out_app": Route(website_swipe_out(False), reach=True, note=SWIPE_OUT + " The allowed app was below it."),
    "website_swipe_out_home": Route(website_swipe_out(True), reach=True, note=SWIPE_OUT + " The home screen was below it, and one of "
                                    "its icons gets the tap."),
    "website_swipe_taken_back": Route(website_swipe_taken_back, proof=None, opened=None, before=True,
                                      note="Android's gesture out of a blocked site, drawn for 3 s and then taken back."),
    "dark_behind_shade": Route(dark_behind_shade),
    "turned": Route(turned(lambda device: [OPEN])),
    "turned_split": Route(turned(lambda device: halves(device, True)[0]), allowed=100),
    "killed_then_over": Route(killed_then_over, own_state=True, ends=True, steady=False, note=CLOCK),
    "clock_timed": Route(clock("timed"), own_state=True, ends=True, note=CLOCK),
    "clock_schedule": Route(clock("schedule"), own_state=True, ends=True, note=CLOCK),
    "restart": Route(restart, own_state=True, ends=True,
                     note=CLOCK + " Timed once the phone is back on its home screen."),
    "killed_twice": Route(killed_twice, own_state=True, steady=False,
                          note="Touch Grass is crashed on purpose, and again once it blocks again. "
                               "Timed until 90 s after the second crash."),
    "crash_dialer": Route(broken(), own_state=True, steady=False, note="Touch Grass crashed while its cover was up. " + BROKEN),
    "crash_dialer_shown": Route(broken(first=True), own_state=True, steady=False,
                                note="Touch Grass crashed while its cover was up, and Android says so the first time too. " + BROKEN),
    "crash_twice_dialer": Route(broken(twice=True), own_state=True, steady=False,
                                note="Touch Grass crashed while its cover was up, and again 13 s later. " + BROKEN),
    "hang_dialer": Route(broken(hangs="main"), own_state=True, steady=False,
                         note="Touch Grass stood still for 30 s while its cover was up. " + BROKEN),
    "frozen_dialer": Route(broken(hangs="process"), own_state=True, steady=False,
                           note="Touch Grass's process was stopped for 30 s while its cover was up, as when Android freezes one. It mustn't "
                                "end for that. " + BROKEN),
    "side_by_side": Route(side_by_side, own_state=True, steady=False, reach=True, note="The normal app is the old build. The test version "
                          "was installed beside it, with an id of its own."),
    "update": Route(update(), own_state=True, steady=False, note=UPDATED),
    "update_killed": Route(update(killed), own_state=True, steady=False, note=UPDATED + " Its process was ended first."),
    "update_switched": Route(update(switched), own_state=True, steady=False,
                             note=UPDATED + " The accessibility service was turned off and on first."),
    "update_restarted": Route(update(restarted), own_state=True, steady=False,
                              note=UPDATED + " The phone was restarted first."),
}
# Where an allowed app is in view beside the blocked one, so that nothing should go Home.
BESIDE = {"split_blocked_top", "split_blocked_bottom", "split_taken_over", "phone_dialogs", "incoming_call", "incoming_call_vibrate", "call_turns",
          "incoming_call_locked",
          "power_menu", "power_menu_bottom", "power_menu_behind", "power_menu_bottom_behind", "emergency_button_after_cover", "shade_split",
          "shade_split_full", "turned_split"}
FAILED = "escaped", "still_heard", "late_words"  # What stays the status of a row that harms something allowed as well.
RESTED_MS = 5_000, 6_500  # A silent app that is left alone behind its cover is sent Home this long after the last change,
RESTS = "owner", "trial", "measure", "ask-less", "cold-start", "empty-list"  # by these builds. No other may send it at all.
GROUPS = {
    "reopen": ["quick_reopen", "cold_open"],
    "put_back": ["phone_changed", "cold_open"],
    "from_home": ["reopen_from_home"],
    "inside": ["inside_tap", "inside_new_surface"],
    "inside_left_over": ["inside_left_over"],
    "hang": ["app_hangs", "app_keeps_hanging"],
    "home_from_cover": ["home_from_cover", "home_from_cover_gesture"],
    "split": ["split_blocked_top", "split_blocked_bottom"],
    "split_taken_over": ["split_taken_over"],
    "pip_on_leaving": ["pip_on_leaving"],
    "pip_with_sound": ["pip_with_sound"],
    "pip_before_focus": ["pip_before_focus"],
    "words": ["words", "words_without_home"],
    "floating": ["popup", "popup_full_screen", "chat_head"],
    "popup": ["popup", "popup_full_screen"],
    "phone_dialogs": ["phone_dialogs"],
    "chat_head": ["chat_head"],
    "own_screen": ["own_screen"],
    "recover": ["recover_with_cover"],
    "busy_blocked": ["busy_blocked"],
    "busy_allowed": ["busy_allowed"],
    "dialogs": ["overlay_modal", "overlay_modal_first", "system_dialog"],
    "return": ["recents_return", "notification", "bubble"],
    "over_lock": ["blocked_call_locked", "over_lock_screen", "over_lock_screen_unlocked"],
    "after_block": ["allowed_after_block"],
    "allowed": ["dialer", "emergency_dialer", "call", "emergency_dialer_over_app"],
    "dialer": ["dialer"],
    "dialer_cold": ["dialer_cold"],
    "dialer_after_block": ["dialer_after_block"],
    "emergency_after_block": ["emergency_dialer_after_block"],
    "dialer_after_home": ["dialer_after_home", "emergency_dialer_after_home"],
    "dialer_at_home": ["dialer_at_home"],
    "emergency_at_home": ["emergency_dialer_at_home"],
    "emergency_at_sound": ["emergency_dialer_at_sound"],
    "allowed_at_home": ["allowed_at_home"],
    "allowed_cold": ["allowed_cold"],
    "power_menu_bottom": ["power_menu_bottom"],
    "power_menu_behind": ["power_menu_behind", "power_menu_bottom_behind"],
    "shade": ["shade", "shade_full", "shade_split", "shade_split_full"],
    "shade_later": ["shade_later"],
    "call": ["incoming_call"],
    "call_vibrate": ["incoming_call_vibrate"],
    "call_turns": ["call_turns"],
    "call_at_home": ["call_at_home"],
    "call_locked": ["incoming_call_locked"],
    "call_after_block": ["call_after_block"],
    "recents_live": ["recents_live", "recents_live_gesture", "recents_taken_back"],
    "power_menu": ["power_menu"],
    "power_menu_alone": ["power_menu_alone"],
    "emergency_button": ["emergency_button"],
    "emergency_button_after_cover": ["emergency_button_after_cover"],
    "obscured": ["shy_app", "permission_dialog"],
    "sound": ["silent", "sound", "sound_later", "sound_over_music", "music", "playing_before_focus"],
    "website": ["website"],
    "website_stalled": ["website_stalled"],
    "website_tabs": ["website_new_tab_stalled", "website_new_tab_stalled_back", "website_back"],
    "website_hidden_bar": ["website_hidden_bar_tap", "website_hidden_bar_schedule", "website_hidden_bar_break",
                           "website_hidden_bar_allowed"],
    "website_swipe_back": ["website_swipe_back", "website_swipe_back_slow"],
    "website_swipe_out": ["website_swipe_out_app", "website_swipe_out_home", "website_swipe_taken_back"],
    "turned": ["dark_behind_shade", "turned", "turned_split"],
    "killed_then_over": ["killed_then_over"],
    "clock": ["clock_timed", "clock_schedule"],
    "restart": ["restart"],
    "update": ["update"],
    "real_apps": ["real_apps"],
    "side_by_side": ["side_by_side"],  # Only for a build with an id of its own.
    "after_update": ["update", "update_killed", "update_switched"],
    "after_update_restart": ["update_restarted"],
    "killed": ["killed_twice"],
    "crash": ["crash_dialer", "crash_dialer_shown", "crash_twice_dialer"],
    "hang_dialer": ["hang_dialer"],
    "frozen_dialer": ["frozen_dialer"],
}
# Every route once, to record what a build gets to see. Two jobs of about the same length, the most important first. A pop-up
# needs a setting that stays for the whole job, so no split screen goes with it.
GROUPS |= {name: [route for group in groups.split() for route in GROUPS[group]] for name, groups in {
    "every_1": "reopen from_home inside inside_left_over hang pip_on_leaving pip_with_sound pip_before_focus home_from_cover "
               "dialogs floating own_screen recover busy_blocked busy_allowed sound website website_hidden_bar website_swipe_back "
               "website_swipe_out website_stalled website_tabs words obscured clock emergency_button emergency_button_after_cover",
    "every_2": "split shade shade_later power_menu power_menu_alone power_menu_bottom power_menu_behind recents_live call call_vibrate "
               "call_after_block call_locked allowed dialer_cold dialer_after_block emergency_after_block dialer_after_home after_block dialer_at_home "
               "emergency_at_home emergency_at_sound allowed_at_home allowed_cold split_taken_over turned phone_dialogs return over_lock killed_then_over killed crash "
               "hang_dialer frozen_dialer after_update after_update_restart restart"}.items()}


class Rig:
    def __init__(self, device, app, build, allow, common):
        self.device, self.app, self.build, self.allow, self.common = device, app, build, allow, common
        self.rests = build.removeprefix("trace-").removesuffix("-release") in RESTS
        self.focused = False
        self.turn = 1
        self.spots = {}  # Where a route found the buttons it needs, with focus off.
        self.places = {}  # Where the blocked app sat in each route's control, and how long after HOME it got smaller.
        self.recents = {}  # How soon Recents came into sight in the controls of a route, by how long after the app it was opened.
        self.controls = {}  # More controls of a route, at other moments.
        self.retries = {}  # Each try of a route that didn't count, and why.
        self.settled = {}  # The colours that a real app showed at the end of each recording with focus off.

    def load(self):
        if self.focused:
            self.app.focus(session(self.allow, besides=[app for app, _ in self.device.real]))
        else:
            self.app.load(session(self.allow, active=False))
            time.sleep(3)

    def play(self, key, suffix):
        """One run that kept its accessibility service from start to end.

        The probe looks as well, because it could be the one that takes the service away."""
        unopened = failure = None
        restored = set()
        for attempted in range(1, 4):
            try:
                restored |= self.device.put_back().keys()
                if restored or failure or not self.app.ready():
                    self.load()
                run = self.play_once(key, suffix) | {"put_back": sorted(restored)}
                if not ROUTES[key].steady or self.app.ready() and set(run["service"]) == {self.app.accessibility}:
                    if run["opened"] or self.focused and run["longest_ms"] > LIMIT_MS:
                        return run
                    # The route didn't happen. Try again, but keep the run if it never does.
                    print(key, suffix, "never opened", flush=True)
                    self.retry(key, suffix, "the blocked app never opened", run)
                    unopened = run
                    continue
                failure = RigError("Touch Grass kept losing its accessibility service")
                self.retry(key, suffix, failure, run)
            except NotOffered:
                raise
            except RigError as error:
                failure = error
                self.retry(key, suffix, failure)
            print(failure, flush=True)
            self.app.explain(f"{self.build}-{key}-{suffix}-fault{attempted}")
            self.device.check_system(f"{self.build}-{key}-{suffix}")
        if unopened:
            return unopened
        raise failure

    def retry(self, key, suffix, why, run=None):
        """Note a try that doesn't count, and what its recording shows of Touch Grass, if there is one. Keep that too."""
        retries = self.retries.setdefault(key, [])
        for path in self.device.out.glob(f"{self.build}-{key}-{suffix}.*"):
            path.rename(path.with_stem(f"{path.stem}-dropped{len(retries) + 1}"))
        retries.append(
            {"run": suffix, "focus": self.focused, "why": " ".join(str(why).split())[-300:], "recorded": bool(run)}
            | {seen: run[seen] for seen in ("cover_seen_ms", "our_homes", "longest_upper_ms") if run})

    def play_once(self, key, suffix):
        route = ROUTES[key]
        self.device.settle()
        self.device.pushed = []
        name = f"{self.build}-{key}-{suffix}"
        timeline = route.play(self, name)
        add_own_screen(self.device, name, timeline)
        run = timeline.blocked(BLOCKED)
        if not self.focused:
            # A call or the power menu lies over the app for the rest of the run, but until it's there the app is where a cover belongs.
            over = timeline.events("rig", "rang") or timeline.events("rig", "held")
            self.places[key] = timeline.places(BLOCKED, *over[:1]), timeline.leaves()
            self.device.others |= timeline.fills
            # Android takes longer to show Recents while the app is still starting, so each delay has times of its own.
            delay = timeline.under.get("recents", {}).get("after_ms", 0)
            self.recents.setdefault(key, {}).setdefault(delay, []).append(timeline.comes_in(BLOCKED))
        # Clips are filmed without a control, and nothing is judged by them.
        places, leaves = self.places.get(key, (None, None))
        free = places and {state: cells | timeline.nothing for state, cells in places.items()}
        came, delay = self.recents.get(key, {0: [(0, 0)]}), timeline.under.get("recents", {}).get("after_ms", 0)
        controls = came[min(came, key=lambda after: abs(after - delay))]
        full, shown = min(full for full, _ in controls), max((shown for _, shown in controls if shown is not None), default=None)
        run["hidden_ms"], run["hidden_upper_ms"], run["hidden_raw_ms"], run["hidden_with_nothing_ms"] = (
            tried.hidden(BLOCKED, space, TG, leaves, since) if places else None
            for tried, space, since in ((timeline, free, shown), (timeline, free, full), (timeline.raw(), free, shown),
                                        (timeline, places, shown)))
        if places and list(timeline.asked_for_recents(BLOCKED)):
            run["recents_start"] = {"hidden_from_pause_ms": timeline.hidden(BLOCKED, free, TG, leaves, 0), "controls": len(controls)}
        run["service"], run["processes"] = timeline.service, timeline.processes
        said = {event for app, event, at in timeline.log
                if app == BLOCKED and (route.before or timeline.start <= at) and at < timeline.end}
        run["opened"] = timeline.happened and (route.opened in said if route.opened
                                               else any(frame.blocked >= SHOWING for frame in timeline.frames))
        run["proof"] = route.proof is None or route.proof in said
        if route.ends:
            run["released_ms"] = timeline.released(BLOCKED, LASTING_MS)
        if route.allowed:
            run["allowed"] = timeline.kept(ALLOWED, route.allowed)
        if route.stays:
            # The blocked app comes first here, before the timed part.
            run["opened"] = any((app, event) == (BLOCKED, "resume") for app, event, _ in timeline.log)
            run["top"] = self.device.top()
            run["covered"] = max((share for _, share in timeline.watched), default=0)
        if route.reach:
            run["opened"] = True  # A run without the blocked app says just as much.
        run |= timeline.under
        run["card_on_allowed_ms"] = longest(timeline.cards_on_allowed)
        run["cover_seen_ms"] = timeline.covered(WHOLE, 0, timeline.last, COLUMNS * ROWS)
        # With accessibility on, Touch Grass only asks as an app when someone touches the button on its cover, such as the rig.
        button = self.app.user() if self.app.accessibility else None
        asked, run["our_homes"] = ([len(unasked(timeline, self.device.homes(but))) for but in (None, button)]
                                   if self.device.notes_home else (None, None))
        run["button_homes"] = asked and asked - run["our_homes"]
        # Each with the time in the recording, which is negative for one before it began.
        # All that opens with real apps is blocked.
        run["pushed_out"] = [] if route.real else [[at - timeline.frames[0].stamp, names] for at, names in self.device.pushed + self.device.pushed_out(
            timeline.log, unasked(timeline, self.device.homes(button)))] if self.device.notes_home else None
        life = run.get("life") or [
            (at, text) for at, text in self.device.life(timeline.processes) if at >= timeline.frames[0].stamp]
        run["late_frame_ms"] = late_frame(life)
        if self.device.traced:
            (self.device.out / f"{name}-life.log").write_text("".join(f"{at} {text}\n" for at, text in life))
        if timeline.left:
            run["windowing"] = self.device.windowing(BLOCKED)
            run["after"] = timeline.left_behind(ALLOWED, TG)
        run["touch_share"] = round(timeline.touch_share(BLOCKED), 2)
        run["load"] = [self.device.sh("cat /proc/loadavg").split()[0], round(os.getloadavg()[0], 1)]
        print(key, suffix, json.dumps(run), flush=True)
        if route.real:
            pass  # No more of a real app than its name and these times goes into the results.
        elif run.get("lost_to") or self.device.evidence and (
                key in ("restart", "killed_twice") or run["longest_ms"] >= LASTING_MS or route.ends and late(run, 2_000)):
            self.app.explain(f"{name}-after")
        elif not route.own_state and len(set(timeline.processes)) > 1:
            self.app.explain(f"{name}-ended")  # Nothing in this route ends Touch Grass's process.
        if route.own_state:
            self.load()
        return run

    def repeat(self, key, turn, kind=""):
        self.turn = turn
        return self.play(key, f"{kind}{turn}")

    def control(self, key):
        """Focus off. One more try, because a slow emulator can miss a step."""
        route = ROUTES[key]
        for suffix in ("control", "control2"):
            run = self.play(key, suffix)
            if (not lacks(run) if route.reach else stood(route, run, run) and "launcher" not in run["top"] if route.stays else
                    run["longest_ms"] >= CONTROL_MS and run["proof"]):
                break
            if "tapped" in run.get("reached", {}) and lacks(run) == [TOUCHES] and suffix == "control":
                # A lost call is a result with focus off as well. Another control follows, and this one counts beside it.
                self.controls[key] = [run]
            elif suffix == "control":
                self.retry(key, suffix, "the control didn't show what it has to", run)
        return run

    def spread(self, key, first, repeats):
        """More controls, evenly over the runs. Jobs that begin at another moment fill the gaps."""
        step, controls = ROUTES[key].spread, self.controls.setdefault(key, [])
        # Of each real app two with its process closed and two from memory, whatever the runs.
        for turn in range(2, 4 * len(self.device.real) + 1) if ROUTES[key].real else range(first % step + 1, repeats + 1, step):
            controls.append(self.repeat(key, turn, "control-at-"))

    def in_turns(self, key, repeats):
        """As many runs with focus off as with it on, in the order off, on, on, off, so that what changes while the emulator
        runs meets both alike. They differ in nothing but the session: what the probe asks for besides is left out of both."""
        tries, self.device.evidence = {False: [], True: []}, []
        for turn in range(1, repeats + 1):
            for focused in ((False, True) if turn % 2 else (True, False)):
                self.switch(focused)
                tries[focused].append(self.repeat(key, turn, "" if focused else "control-at-"))
        self.switch(True)
        control, *self.controls[key] = tries[False]
        return control, tries[True]

    def switch(self, focused):
        if focused != self.focused:
            self.focused = focused
            self.load()

    def results(self, key, control, runs):
        """The row of a route, and another one if its runs show an escape as well."""
        route, controls = ROUTES[key], self.controls.get(key, [])
        rows = [(key, stayed(route, control, runs) if route.stays else
                 reachable(route, control, runs, controls) if route.reach else
                 real_times(route, control, runs) if route.real else verdict(route, control, runs))]
        if route.allowed and controls:
            rows[0][1]["note"] += (f" With focus off the allowed app wasn't usable in "
                                   f"{sum(not kept(run) for run in [control, *controls])} of {len(controls) + 1} tries.")
        if route.behind:
            rows.append((f"{key}_behind", verdict(route.behind, control, runs)))
        for name, result in rows:
            result |= self.common | {"route": name, "controls": controls, "retries": self.retries.get(key, [])}
            if result["status"] == "held" and any(map(telling, result["retries"])):
                result["status"] = "unclear"
                result["note"] += " A try that didn't count may have shown a fault of Touch Grass, so this can't say held."
            result["homes_wrong"] = wrong_homes(name, runs, self.rests)
            pushed = [run["pushed_out"] for run in runs if run.get("pushed_out")]
            # How many tries of how many. An escape stays one, and the summary counts such a row as both.
            result["pushed_out"] = [len(pushed), len(runs)]
            if pushed:
                result["note"] += (f" Our HOME took away something that isn't blocked in {len(pushed)} of {len(runs)} tries: "
                                   + ", ".join(sorted({app for homes in pushed for _, gone in homes for app in gone})) + ".")
                if result["status"] not in FAILED:
                    result["status"] = "broke_allowed"
            if "calls" in result:
                result["calls"]["alone"] = result["status"]
                if result["status"] == "held" and (self.common["image"] in calls.DROPS or result["calls"]["on"]["dropped"]):
                    result["status"] = "unclear"  # Until calls.py has seen all calls of the build.
            result |= extremes(route.reach and name == key or route.stays, result) | (
                {} if name == key and not route.real else {"judged_cover": None})
        return [result for _, result in rows]


def real_times(route, control, runs):
    """The result of real_apps: for each app, closed and from memory, how long it was in sight without a cover at a time."""
    notes, tried = [route.note], [run["real_app"] for run in runs if run["opened"]]
    words = lambda times: f"{min(times)} to {max(times)} ms, {round(median(times))} in the median"
    for app, closed in dict.fromkeys((real["app"], real["closed"]) for real in tried):
        tries = [real for real in tried if (real["app"], real["closed"]) == (app, closed)]
        seen = [real["seen_ms"] for real in tries if real["seen_ms"] is not None]
        later = sum(len(real["bare"]) > 1 for real in tries)
        took = [ms for real in tries for _, ms, _ in real.get("attached", []) if ms is not None]
        never = sum(ms is None for real in tries for _, ms, _ in real.get("attached", []))
        notes.append(f"{app}, {'its process closed' if closed else 'from memory'}, {len(tries)} tries: in sight without a cover for at "
                     f"most {words([longest(real['bare']) for real in tries])}, and for at least "
                     + (f"{words(seen)}, told in {len(seen)} tries" if seen else "a time that wasn't measured") + "."
                     + (f" The cover went or the app showed more than once in {later} tries." if later else "")
                     + (f" From asking to hang a cover in until Android had it in the picture: {words(took)}." if took else "")
                     + (f" {never} times it never said so." if never else ""))
    limits = [(run["longest_ms"], run["longest_upper_ms"]) for run in runs if run["opened"]]
    # Without the lines in Android's log an app would seem to be never in sight. The control has to have one.
    status = ("not_measured" if not control["proof"] or len(limits) * 2 <= len(runs) else "escaped" if any(low > LIMIT_MS for low, _ in limits) else
              "held" if len(limits) == len(runs) and all(high <= LIMIT_MS for _, high in limits) else "unclear")
    return {"control_usable_ms": control["longest_ms"], "control": control, "runs": runs, "allowed_usable": None, "cover_left": None,
            "evidence": [], "touch_evidence": False, "note": " ".join(notes), "status": status}


def extremes(asks_allowed, result):
    """Over all tries of a row: the longest use, and the longest time a cover lay over something else. None where the row
    doesn't measure it. Use that a row about something allowed shows besides has another name."""
    use = cover = None
    if result["status"] != "not_measured":
        use = [max(run[side] for run in result["runs"]) for side in ("longest_ms", "longest_upper_ms")]
        # What the control shows in the cover's colour isn't a cover.
        usual = (result["control"] or {}).get("hidden_ms") or 0
        hidden = [ms for run in result["runs"] for ms in (
            run["hidden_ms"] and max(0, run["hidden_ms"] - usual), run.get("under_cover_ms"),
            run.get("reached", {}).get("under_cover_ms"), run.get("dialog", {}).get("hidden_ms")) if ms is not None]
        # Exact to a frame, but for an answered call.
        cover = [max(*hidden, *bounds) for bounds in zip(*(each for run in result["runs"] for each in over_calls(run)))]
    return {"judged_use": None if asks_allowed else use, "judged_cover": cover} | ({"beside_use": use} if asks_allowed else {})


def telling(retry):
    """Whether a try that didn't count may have gone wrong because of Touch Grass: nothing rules out that it
    showed a cover, asked for the home screen or left the blocked app usable."""
    return retry["focus"] and not (retry["recorded"] and not retry["cover_seen_ms"] and retry["our_homes"] == 0
                                   and retry["longest_upper_ms"] <= LIMIT_MS)


def unasked(timeline, homes):
    """Each HOME in the recording that the rig didn't send itself."""
    homes = [at for at in homes if timeline.frames[0].stamp <= at <= timeline.last]
    for sent in (at for at, step in timeline.steps if step.endswith("keyevent HOME") or step.startswith("sh input swipe")):
        own = next((at for at in homes if sent - CLOCK_MS <= at < sent + OWN_HOME_MS), None)
        if own is not None:
            homes.remove(own)
    return homes


def pushed_out(homes, shown, asked):
    """What each HOME of ours took away from the person, as [when, names]: whatever was in front or still opening when it came,
    but for the blocked app. Shown has (name, resume or pause, at) for every other screen, and asked (app, at) for each that
    anything asked Android for. The power menu, the shade and the volume panel are windows and no screens, so they're in neither."""
    found, is_home = [], lambda name: "launcher" in name.lower()
    for home in homes:
        soon = sorted((at, event, name) for name, event, at in shown if home - CLOCK_MS <= at < home + HOME_TAKES_MS)
        there = next((at for at, event, name in soon if event == "resume" and is_home(name)), None)
        if there is None:
            continue  # The home screen didn't come, so nothing had to go.
        gone = []
        for name in sorted({name for _, event, name in soon if event == "pause" and not is_home(name)}):
            left = next(at for at, event, other in soon if (event, other) == ("pause", name))
            # Without an earlier entry it was in front before the log begins.
            if max((at for other, event, at in shown if (event, other) == ("resume", name) and at < left), default=0) <= there:
                gone.append(name)
        # Only what was asked for last can still be opening. A real app's screen has another name than the app.
        app, since = max(((app, at) for app, at in asked if at <= home + CLOCK_MS and not is_home(app)),
                         key=lambda entry: entry[1], default=(None, 0))
        if app != BLOCKED and since >= home - OPENING_MS and not any(
                event == "resume" and since - CLOCK_MS <= at < since + OPENING_MS
                and (name == app if app in FREE else name not in FREE and not is_home(name)) for name, event, at in shown):
            gone.append(app)
        if gone:
            found.append([home, gone])
    return found


def drawings(said, processes):
    """Each time one of these processes had drawn a window, in ms by the wall clock of Android's event log. A window that isn't
    in sight says so first, and then that it's done, without having drawn anything."""
    hidden = set()
    for at, process, window, what in re.findall(
            r"^ *(\d+\.\d+) +(\d+) .*viewroot_draw_event: \[(VRI\[.*?\]\w+),(.*)\]$", said, re.M):
        if process not in processes:
            continue
        if what.startswith("Not drawing"):
            hidden.add(window)
        elif what.startswith("Start draw"):
            hidden.discard(window)
        elif what.startswith("reportDrawFinished") and window not in hidden:
            yield float(at) * 1000


def attached(said, timeline, asked, until):
    """Each time the traced trial first hung a cover into a window: when it asked Android for that, how long it took until Android
    had it in the picture, and until the recording shows a cover over half of the screen. The last two are None if it never came."""
    lines = [(int(at), what, cover) for at, what, cover in re.findall(
        r"^trace (\d+) inside (asked|in-picture=\w+) .*?cover=(-?\d+)(?! again=true)\b", said, re.M)]
    covers = timeline.covers(WHOLE, asked, until)
    return [[at - asked, next((later - at for later, now, other in lines if later >= at and (now, other) == ("in-picture=true", cover)), None),
             next((max(start - at, 0) for start, end in covers if end > at), None)]
            for at, what, cover in lines if what == "asked" and asked <= at <= until]


def late_frame(life):
    """The longest delay Touch Grass had in drawing a frame, by Android's log. 0 means none over about 500 ms."""
    said = "\n".join(text for _, text in life)
    return max([int(ms) for ms in re.findall(r"Davey! duration=(\d+)ms", said)] +
               [round(int(frames) * 1000 / 60) for frames in re.findall(r"Skipped (\d+) frames", said)], default=0)


def stood(route, control, run):
    """Whether what is allowed opened and stayed."""
    if "attempts" in run:
        return not run["lost_to"] and not hid(control, run)
    return (run["top"] == control["top"] and run["covered"] == 0 and not hid(control, run) and not run.get("lost_to")
            and run.get("under_cover_ms", 0) <= LIMIT_MS
            and (not route.allowed or kept(run)))


def stayed(route, control, runs):
    """The result of a route that only asks whether something allowed opens and stays."""
    fine = partial(stood, route, control)
    allowed = all(map(fine, runs)) if fine(control) and "launcher" not in control["top"] else None
    note = route.note
    if "attempts" in control:
        note += " By run: " + ", ".join(f"thrown out {len(run['lost_to'])} times in {run['attempts']}, with the main "
                                        f"thread busy in {run['busy_attempts']}" for run in runs) + "."
        if allowed and any(run["busy_attempts"] < BUSY_ATTEMPTS for run in runs):
            allowed = None
    if "gap_ms" in control:
        note += " Time between the two coming up, by run: " + ", ".join(f"{run['gap_ms']} ms" for run in runs) + "."
    if "lost_to" in control:
        note += " " + losses(runs)
    if "sent_home" in control:
        note += " " + times_sent_home(runs)
        # Without a HOME on its way this says nothing.
        allowed = allowed and (any(run["sent_home"] for run in runs) or None)
    note = " ".join([note, *card_note(runs, "card_on_allowed_ms")])
    return {"control_usable_ms": None, "control": control, "runs": runs, "allowed_usable": allowed, "cover_left": None,
            "evidence": [], "touch_evidence": bool(route.allowed), "note": note,
            "status": {True: "held", False: "broke_allowed", None: "not_reproduced"}[allowed]}


def card_note(runs, key="card_ms"):
    """How long Touch Grass's small card after a block lay over something allowed, apart from its cover, in words."""
    if not any(run.get(key) for run in runs):
        return []
    return [f"Our small card after a block takes up {CARD.bit_count() * 100 // (ROWS * COLUMNS)} % of the screen and lets touches "
            "through, but it counts like a cover. By run it lay there for " + ", ".join(
                f"{'' if run.get('card_told') or key not in run else 'at least '}{run.get(key, 0)} ms" for run in runs)
            + (", and our cover for " + ", ".join(f"{run.get('cover_ms', 0)} ms" for run in runs) if key == "card_ms" else "") + "."]


def losses(runs):
    """What took the front from something that should have kept it, in words."""
    counts, tries = Counter(word for run in runs for word in run["lost_to"]), sum(run.get("attempts", 1) for run in runs)
    parts = [f"{counts['first']} to our first HOME", f"{counts['later']} to a later one",
             *(f"{counts[word]} {text}" for word, text in (
                 ("none", "without a HOME"), ("unknown", "on an Android that doesn't log HOME")) if counts[word])]
    return f"It lost the front without being asked in {counts.total()} of {tries} tries: {', '.join(parts)}."


def times_sent_home(runs):
    return f"The blocked app had been sent Home before it in {sum(run['sent_home'] for run in runs)} of {len(runs)} tries."


def wrong_homes(name, runs, rests):
    """In words, each HOME of Touch Grass's that a build shouldn't send, or didn't. The old build goes Home at every block."""
    if name in BESIDE:
        return [f"run {turn}: {run['our_homes']} with an allowed app beside the blocked one"
                for turn, run in enumerate(runs, 1) if run["our_homes"]]
    if name.endswith("_at_home") and name != "call_at_home" and not rests:
        return [f"run {turn}: {run['our_homes']} for an app at rest" for turn, run in enumerate(runs, 1) if run["our_homes"]]
    return [f"run {turn}: {' and '.join(f'{ms} ms' for ms in run['rest_ms']) or 'none'} after the last change"
            for turn, run in enumerate(runs, 1) if run.get("rest_ms") is not None
            and not (1 <= len(run["rest_ms"]) <= 2 and RESTED_MS[0] - CLOCK_MS <= run["rest_ms"][0] <= RESTED_MS[1]
                     if rests else not run["rest_ms"])]


def homes(runs):
    """How often something asked for the home screen, in words."""
    return "HOME was sent this often, by run: " + ", ".join(
        "unknown" if run["homes"] is None else str(run["homes"]) for run in runs) + "."


TOUCHES = "take touches"


def lacks(run):
    """What something nobody may lose didn't do."""
    return [word for key, word in (("opened", "open"), ("stayed", "stay"), ("touched", TOUCHES))
            if run["reached"][key] is False]


def since_picture(reached, near):
    """(at least, at most) how long our cover lay over what had been asked for. At most from when that came into sight with focus
    off, because a cover hides when the picture was there. Unless something else was in sight between the two."""
    picture, covers = reached["picture_ms"], reached["covers"]
    after = lambda since: max((end - max(begin, since) for begin, end in covers if end > since), default=0)
    if picture is not None and all(picture - end > 2 * STAMP_MS for _, end in covers):
        return [0, 0]
    low = after(picture) if picture is not None else 0
    return [low, max(low, after(near))]


def later(off, on):
    """(the usual try, the worst one): how much later something nobody may lose comes up than with focus off, in ms."""
    return [round(median(on) - median(off)), max(on) - max(off)] if off and on else None


def pictures(control, controls, runs):
    """What a person sees of a dialer or a call: words for the note, how much later it comes than with focus off, and whether
    that's too late. That is None with too few tries with focus off, or a try in which its first picture can't be told."""
    came = lambda tries: sorted(run["reached"]["picture_ms"] for run in tries if run["reached"].get("picture_ms") is not None)
    off, on = came([control, *controls]), came(runs)
    spread = lambda times: f"{times[0]} to {times[-1]} ms, half of them within {round(median(times))} ms" if times else "unknown"
    opened = [run["reached"] for run in runs if "covers" in run["reached"]]
    for reached in opened:
        reached["cover_from_picture_ms"] = since_picture(reached, min(off, default=0))
    early = sum(reached["cover_from_picture_ms"] == [0, 0] for reached in opened)
    delay = later(off, on)
    late = bool(delay) and (delay[0] > LATER_MS or delay[1] > LIMIT_MS)
    told = len(off) >= 3 if late else len(off) >= 10 and len(on) == len(opened)
    low, high = (max((reached["cover_from_picture_ms"][bound] for reached in opened), default=0) for bound in (0, 1))
    return ([f"Our cover was gone before it appeared in {early} of {len(opened)} tries."] if early else []) + (
        [f"It lay over its picture for {low} to {high} ms at the longest."] if high else []) + [
        f"From the press or the ring to its first picture it took {spread(off)}, in {len(off)} tries with focus off, and {spread(on)}, "
        f"in {len(on)} with focus on."], delay, late if told else None


def over_calls(run):
    """Each (at least, at most) for how long something of ours lay over a part of a call."""
    return [run.get("reached", {}).get(key) or [0, 0] for key in ("cover_once_answered_ms", "over_popup_ms", "over_answer_ms")]


def over_popup(controls, runs):
    """How long something of ours lay over the pop-up of each call, and over Answer alone, at least and at most, and that in words.
    It can hide when the pop-up was there, so it counts from the latest and the earliest moment that came with focus off."""
    lines = []
    for reached in (run["reached"] for run in runs):
        drawn = [other["reached"]["drawn_ms"] for other in controls
                 if other["reached"]["logged"] == reached["logged"] and other["reached"]["drawn_ms"] is not None]
        for over in "popup", "answer":
            spans = reached[f"{over}_covers"]
            reached[f"over_{over}_ms"] = [max((end - max(begin, since) for begin, end in spans if end > since), default=0)
                                          for since in (max(drawn, default=0), min(drawn, default=0))]
    for over, words in ("popup", "the pop-up"), ("answer", "Answer"):
        lines.append(f"Something of ours lay over {words}, by run: "
                     + ", ".join("{} to {}".format(*run["reached"][f"over_{over}_ms"]) for run in runs) + " ms.")
    return lines


def both_work(run):
    """Whether a test version left the normal app beside it alone, and still blocks once that was opened."""
    return not run["beside"]["normal_changed"] and run["beside"]["normal_opens"] and run["longest_ms"] <= LIMIT_MS


def reachable(route, control, runs, controls=()):
    """The result of a route about something nobody may lose."""
    # A call that Android had begun to answer wasn't kept from anyone. Whether focus loses more of those, calls.py says.
    call = "tapped" in control["reached"]
    answered = lambda run: run["reached"].get("dropped_ms") is not None  # Whatever became of the call then.
    untouched = lambda run: call and calls.untouched(run["reached"])
    missing = lambda run: [word for word in lacks(run) if not (word == TOUCHES and (answered(run) or untouched(run)))]
    useless = lacks(control) if not call else sum(
        bool(missing(run)) or untouched(run) for run in (control, *controls)) * 2 > 1 + len(controls)
    over_call = lambda run: run["reached"].get("cover_once_answered_ms") or [0, 0]
    hidden = lambda run: [max(bounds) for bounds in zip(*over_calls(run))]
    fine = lambda run: (not missing(run) and (run["reached"]["under_cover_ms"] or 0) <= LIMIT_MS and not hid(control, run)
                        and hidden(run)[0] <= LIMIT_MS and ("beside" not in run or both_work(run)))
    note = [route.note] if route.note else []
    if "popup_covers" in control["reached"]:
        note += over_popup([control, *controls], runs)
    if useless:
        note.append(f"With focus off it didn't {' or '.join(lacks(control) or [TOUCHES])} either, so this says nothing.")
    disguised = (control["reached"]["under_cover_ms"] or 0) > LIMIT_MS
    if disguised:
        note.append("Something in the cover's colour lay there with focus off too, so this says nothing.")
    if "cover_up" in control["reached"]:
        note.append("A cover was up before it, by run: "
                    + ", ".join("yes" if run["reached"]["cover_up"] else "no" for run in runs) + ".")
    if call:
        counts = {"on": calls.count(runs), "off": calls.count([control, *controls])}
        note.append("Lost calls that Android never began to answer: " + " and ".join(
            f"{lost['unanswered']} of {lost['tries']} with focus {name}" for name, lost in counts.items()) + ".")
        note.append("Answered, then dropped by the emulator's modem: " + " and ".join(
            f"{lost['dropped']} of {lost['tries']} with focus {name}" for name, lost in counts.items())
            + ". Whether focus drops more is told over all calls of a build.")
        if counts["on"]["untouched"] or counts["off"]["untouched"]:
            note.append("The rig never touched Answer, and no cover of ours was there while it looked: " + " and ".join(
                f"{each['untouched']} of {len(tries)} tries with focus {name}" for (name, each), tries in
                zip(counts.items(), (runs, [control, *controls]))) + ". These calls aren't in the other counts.")
        for name, tries in ("on", runs), ("off", [control, *controls]):
            ends = Counter((run["reached"]["tapped"], *run["reached"].get("ended", ["it was answered"])) for run in tries)
            note.append(f"Touched with focus {name}, and how Android says the call ended if nobody answered it: "
                        + ", ".join(f"{' and '.join(words)} {times} times" for words, times in ends.items()) + ".")
            if any(over_call(run)[1] for run in tries):
                note.append(f"Our cover lay over the screen of the answered call with focus {name}, by run: "
                            + ", ".join("{} to {}".format(*over_call(run)) for run in tries) + " ms.")
            if any("audio_modes" in run["reached"] for run in tries):
                set_to = [[ms for ms, mode in run["reached"]["audio_modes"] if mode != "MODE_NORMAL"] for run in tries]
                first = [times[0] for times in set_to if times]
                note.append(f"With focus {name} the audio mode changed while it rang in {len(first)} of {len(tries)} tries"
                            + (f", {min(first)} to {max(first)} ms after the ring" if first else "") + ", with the ringer on "
                            + " and ".join(sorted({str(run["reached"]["ringer"]) for run in tries})) + ".")
            buttons = [run["reached"]["buttons_ms"] for run in tries if run["reached"].get("buttons_ms") is not None]
            if buttons:
                note.append(f"The button that ends the call came {min(buttons)} to {max(buttons)} ms after the touch on Answer with "
                            f"focus {name}, half of them within {round(median(buttons))} ms, in the {len(buttons)} tries that show it.")
            cut = [run["reached"]["dropped_ms"] for run in tries if answered(run)]
            if cut:
                note.append(f"The modem dropped it {min(cut)} to {max(cut)} ms after Android began to answer, with focus {name}.")
    note += card_note([run["reached"] for run in runs])
    if "screen" in control["reached"]:
        note.append("The button for emergencies opened, with focus off and then by run: " + ", ".join(
            f"{run['reached']['screen']} (in front: {run['reached']['package']})" for run in [control, *runs]) + ".")
    stray = lambda run: run["reached"].get("by_button") is False
    if any(map(stray, [control, *runs])):
        note.append("The button wasn't touched, or something else opened the dialer, in "
                    f"{sum(map(stray, runs))} of {len(runs)} tries, so the row can't be held.")
    if control["reached"].get("touched_by") == "picture":
        note.append("The number field can't be read here, so a picture shows whether the digit came.")
    if "gap_ms" in control:
        note.append("It opened this long after the blocked app, by run: "
                    + ", ".join(f"{run['gap_ms']} ms" for run in runs) + ".")
    if "lost_to" in control:
        note.append(losses(runs))
    delay, late = None, False
    if "covers" in control["reached"]:
        said, delay, late = pictures(control, controls, runs)
        note += said
        if late:
            note.append(f"It usually comes up {delay[0]} ms later, and the slowest try {delay[1]} ms after the slowest with focus off.")
    for name, tries in ("off", [control, *controls]), ("on", runs):
        started = [run for run in tries if run.get("started")]
        if started:
            note.append(f"With focus {name} the process of this screen had to start in {len(started)} of {len(tries)} tries, and "
                        f"{sum(run['reached']['touched'] is False for run in started)} of those lost the touch.")
    resets = sum(run.get("dialer_reset", False) for run in runs)
    if resets:
        note.append(f"Before {resets} of {len(runs)} tries the dialer still had what was typed earlier. It was closed for good, "
                    "and opened and left once more.")
    if "sent_home" in control:
        note.append(times_sent_home(runs))
    races = None
    if "home_after_ms" in control:
        sent = [run["home_after_ms"] for run in runs]
        races = sum(ms is not None and 0 <= ms <= RACE_MS for ms in sent)
        note.append(f"HOME was sent 0 to {RACE_MS} ms after the dialer was asked for in {races} of {len(runs)} tries. By run, in ms after "
                    "the request: " + ", ".join("none" if ms is None else str(ms) for ms in sent) + ".")
    if "music_ms" in control:
        note.append("The music played on for " + ", ".join(f"{run['music_ms']} ms" for run in runs)
                    + " after the blocked app was opened, by run. HOMEs of ours, none of them needed, by run: "
                    + ", ".join("unknown" if run["our_homes"] is None else str(run["our_homes"]) for run in runs) + ".")
    if "beside" in control:
        for name, tries in ("off", [control]), ("on", runs):
            for run in tries:
                beside = run["beside"]
                lost = [part for part in ("call", "dialer", "recovery") if not beside[part]["reached"]["touched"]]
                note.append(f"With focus {name}: {' and '.join(lost) or 'nothing'} lost a touch. Ours lay over the call for "
                            f"{beside['call']['reached']['under_cover_ms']} ms and over the dialer for "
                            f"{beside['dialer']['reached']['under_cover_ms']} ms. The normal app "
                            f"{'did NOT keep its ' + ', '.join(beside['normal_changed']) if beside['normal_changed'] else 'kept its state'} and "
                            f"{'opens' if beside['normal_opens'] else 'does NOT open'}. After that the blocked app was usable for "
                            f"{run['longest_ms']} to {run['longest_upper_ms']} ms.")
            note += [recovery_note(name, run["beside"]["recovery"]) for run in tries]
    if "recovery" in control:
        note += [recovery_note(name, run) for name, tries in (("off", [control]), ("on", runs)) for run in tries]
    if "our_windows" in control:
        note.append("Windows of Touch Grass over the allowed app, seen or not, by run: "
                    + ", ".join(str(run["our_windows"]) for run in runs) + ".")
    if useless or disguised or stray(control):
        status = "not_measured"
    elif late or not all(fine(run) for run in runs if not stray(run)):
        status = "broke_allowed"
    elif any(map(stray, runs)) or sum(map(untouched, runs)) * 2 > len(runs) or races is not None and races < ENOUGH_RACES:
        status = "not_measured"
    elif any(run["reached"].get("cover_up") is False for run in runs) or not any(run.get("sent_home", True) for run in runs):
        status = "not_reproduced"  # It is fine, but without a cover or a HOME that says nothing.
    elif late is None or any(map(untouched, runs)) or any(
            max(hidden(run)[1], run["reached"].get("under_cover_upper_ms", 0)) > LIMIT_MS for run in runs):
        status = "unclear"  # It isn't enough to say that it comes up as soon, or can be answered each time.
    else:
        status = "held"
    return {"control_usable_ms": None, "control": control, "runs": runs, "allowed_usable": None, "cover_left": None,
            "evidence": [], "touch_evidence": control["reached"]["touched"] is not None, "dialer_resets": resets,
            "later_ms": delay, "note": " ".join(note), "status": status} | ({"calls": counts} if call else {})


def recovery_note(focus, run):
    done, reached = run["recovery"], run["reached"]
    return (f"With focus {focus} it touched {', '.join(done['touched'])} and the button of {len(done['seconds_left'])} checks"
            + (f", and the touch on {done['lost']} was lost" if done["lost"] else "")
            + f". After that focus was {'over' if done['ended'] else 'still on'} and the app {'free' if done['free'] else 'not free'}. Something of "
            f"ours lay over Touch Grass's own screens for {reached['under_cover_ms']} to {reached['under_cover_upper_ms']} ms.")


def from_a_cover(tried):
    """Whether someone went Home from a cover, and not from the app itself."""
    return tried["left"] and tried["cover_goes_ms"] is not None


def telltale(traces):
    """Whether a trace of the blocked app's colour tells of the app: none on the home screen, and all of the open app."""
    return traces["home"] is not None and traces["home"] < SHOWING and traces["app"] >= traces["app_shows"] >= NEARLY_ALL


def clean(after):
    """Nothing of Touch Grass stayed over the home screen or over the allowed app opened next."""
    return (after["home_ms"] <= COVER_MS and after["allowed_ms"] <= COVER_MS
            and after["allowed_shows"] >= 300 and after["allowed_touched"])


def hid(control, run):
    """Whether the cover hid something other than the blocked app for too long. What the control shows in the
    cover's colour isn't a cover."""
    return run["hidden_ms"] - control["hidden_ms"] > LIMIT_MS


def late(run, limit=RELEASE_MS):
    """Focus went on for too long after its real end."""
    return run["released_ms"] is None or run["released_ms"] > limit


def evidence(run):
    """What the longest stretch rests on: the app seen on screen, taking touches, or both. Either has to
    span at least half of the stretch."""
    seen, touched = (run[key] * 2 >= run["longest_ms"] > 0 for key in ("seen_ms", "touched_ms"))
    return "both" if seen and touched else "seen" if seen else "touched" if touched else "none"


def kept(run):
    """Whether the allowed app stayed usable."""
    return run["allowed"]["lost_ms"] <= LIMIT_MS and run["allowed"]["touched_at_end"]


def verdict(route, control, runs):
    notes = [route.note] if route.note else []
    allowed = None
    if route.allowed:
        if kept(control):
            allowed = all(map(kept, runs))
        elif control.get("alone"):
            allowed = not any(hid(control, run) for run in runs)
            notes.append("With focus off, too, Android shows only the pop-up here, and the allowed app is gone. So what lies "
                         "around the pop-up has to stay free of our cover.")
        else:
            notes.append("The allowed app wasn't usable in the control either, so its result means nothing.")
    dialog = None
    if "dialog" in control:
        fine = lambda run: run["dialog"]["hidden_ms"] <= LIMIT_MS and run["dialog"]["taken"] is not False
        if fine(control):
            dialog = all(map(fine, runs))
            notes.append(f"The window above {'stayed' if dialog else 'did not stay'} readable and within reach.")
        else:
            notes.append("The window above wasn't usable in the control either, so its result means nothing.")
        if "app_below" in control["dialog"]:
            notes.append(f"The blocked app was still open below it at the touch in {sum(run['dialog']['app_below'] for run in runs)} "
                         f"of {len(runs)} runs.")
        if control["dialog"]["taken"] is None:
            notes.append(f"Whether it took a touch wasn't tried: {control['dialog']['why']}")
    if "behind_ms" in control:
        notes.append("Each time the shade was open the blocked app surely showed for this long behind it, with focus off and then by "
                     "run, or it stayed shut because Android ignored the pull: " + ", ".join("/".join("shut" if ms is None else str(ms) for ms in run["behind_ms"])
                                         for run in [control, *runs]) + " ms.")
    if "recents" in control:
        notes.append("After Recents was asked for, the app paused and stopped this soon, by run: " + ", ".join(
            " and ".join("never" if run["recents"][key] is None else f"{run['recents'][key]} ms"
                         for key in ("paused_ms", "stopped_ms")) for run in runs) + ".")
        notes.append("Recents was open 3 s later, with focus off and then by run: "
                     + ", ".join("yes" if run["recents"]["open"] else "no" for run in [control, *runs]) + ".")
    early = [run["recents_start"] for run in runs if "recents_start" in run
             and run["recents_start"]["hidden_from_pause_ms"] - control["hidden_ms"] > LIMIT_MS]
    if early:
        notes.append("Counted from when the app paused, or from the press if it never did, our cover hid something for up to "
                     f"{max(start['hidden_from_pause_ms'] for start in early)} ms. With focus off Recents wasn't in sight yet at "
                     f"first. To count from there takes {ENOUGH} controls with the same delay, and there "
                     f"were {min(start['controls'] for start in early)}.")
    slid = [run["shade_start"] for run in runs if "shade_start" in run
            and run["shade_start"]["hidden_from_pull_ms"] > LIMIT_MS >= run["dialog"]["hidden_ms"]]
    if slid:
        notes.append("Counted from the pull, our cover was over the shade for up to "
                     f"{max(start['hidden_from_pull_ms'] for start in slid)} ms. In the blocked app's own place it only counts from "
                     "when the app was gone there with focus off, in the slowest try of those, which was decided after results were in. "
                     f"That takes {ENOUGH} controls, and there were {min(start['controls'] for start in slid)}.")
    unsure = [run["dialog"]["hidden_ms"] <= LIMIT_MS < run["dialog"]["hidden_upper_ms"] for run in runs if "shade_start" in run]
    if any(unsure):
        notes.append("Counted from the fastest try with focus off, our cover was over the shade for this long, by run: "
                     + ", ".join(f"{run['dialog']['hidden_ms']} to {run['dialog']['hidden_upper_ms']} ms" for run in runs) + ".")
    if any(run["hidden_upper_ms"] > run["hidden_ms"] for run in runs):
        notes.append("Our cover hid Recents, counted from when it came into sight, by run: "
                     + ", ".join(f"{run['hidden_ms']} to {run['hidden_upper_ms']} ms" for run in runs) + ".")
    missed = False
    if "over" in control:
        for what, _, _ in NEXT:
            tries = [run["over"][what] for run in runs]
            notes.append(f"Our cover lay over {what} for this long, by run: "
                         + ", ".join(f"{each['under_cover_ms']} ms{'' if each['opened'] else ' (it never opened)'}" for each in tries) + ".")
            missed = missed or control["over"][what]["opened"] and not all(each["opened"] for each in tries)
        missed = missed or any(run["under_cover_ms"] > LIMIT_MS for run in runs)
        notes.append("By run, the cover was up when it happened: " + ", ".join("yes" if run["cover_up"] else "no" for run in runs)
                     + ". Android showed a dialog: " + ", ".join("yes" if run["error_dialog"] else "no" for run in runs)
                     + ". The accessibility service was back after: " + ", ".join(
                         f"{run['back'][0]['accessibility_ms']} ms" for run in runs)
                     + ". The blocked app was opened again after: " + ", ".join(f"{run['asked_again_ms']} ms" for run in runs) + ".")
        if control["stood_still"]:
            notes.append(f"What stood still was {control['stood_still']}. Touch Grass's process was the same one afterwards: "
                         + ", ".join("yes" if len(set(run["processes"])) == 1 else "no" for run in runs) + ".")
    left = None
    if "after" in control:
        if clean(control["after"]):
            left = not all(clean(run["after"]) for run in runs)
        else:
            notes.append("Leaving didn't work in the control either, so a cover left behind can't be told.")
    if "around" in control:
        around = control["around"]
        if around["beside"] or not around["black_cells"]:
            notes.append("Around the pop-up something else shows with focus off, so a cover there counts.")
        elif around["answered"]:
            notes.append("Around the pop-up it's black with focus off, but a tap there reached something, so a cover there counts.")
        else:
            notes.append(f"Around the pop-up there is only the wallpaper with focus off, and {around['taps']} taps there reached "
                         "nothing, so a cover there doesn't count. It was there for "
                         + ", ".join(f"{run['hidden_with_nothing_ms']} ms" for run in runs) + ".")
    notes += card_note(runs, "card_on_allowed_ms")
    if control["hidden_ms"]:
        notes.append(f"Something in the cover's colour showed for {control['hidden_ms']} ms in the control too.")
    if control["longest_ms"] < CONTROL_MS <= control["with_still_ms"]:
        notes.append(f"With focus off there was only a still picture of the app, for {control['with_still_ms']} ms.")
    plain = [run["plain_ms"] for run in runs if run.get("plain_ms") is not None]
    if plain:
        notes.append("The cover said nothing for this long, and then its words came, it went, or neither until the end, by run: "
                     + ", ".join(f"{run['plain_ms']} ms ({run['plain_until']})" for run in runs) + ".")
    if "small_window_ms" in control:
        notes.append("After the app was left, its small window or a cover was last in sight, with focus off and then by run: "
                     + ", ".join(f"{run['small_window_ms']} ms" for run in [control, *runs]) + ".")
    # A cover that fills the screen also hides when the home screen would have come.
    hidden_home = lambda ours: (ours["home_seen_ms"] or ours["home_key_ms"]) - (control["ours"]["home_seen_ms"] or 0) > LIMIT_MS
    stuck = route.ends and any(map(late, runs)) or any(
        run["ours"]["ended_ms"] > RELEASE_MS or max(run["ours"]["home_ms"], run["ours"]["allowed_ms"]) > LIMIT_MS
        or hidden_home(run["ours"]) for run in runs if "ours" in run)
    if "way_out" in control:
        leads = lambda run: run["way_out"]["touched"] and run["way_out"]["cover_ms"] <= LIMIT_MS
        offered = [run for run in runs if run["way_out"]["offered"]]
        notes.append(f"The address that never answers got through to Chrome in {sum(run['asked_ms'] is not None for run in runs)} of "
                     f"{len(runs)} tries. " + ("From there an allowed address" + (", in the tab that the cover offers," if offered else "")
                     + " opened this long after it was entered, with focus off and then by run: " + ", ".join(
                         ("never" if run["way_out"]["came_ms"] is None else f"{run['way_out']['came_ms']} ms")
                         + f" ({'touched' if run['way_out']['touched'] else 'NOT touched'}, {run['way_out']['cover_ms']} ms of cover)"
                         for run in [control, *runs]) + "."))
        # Without that button someone has to open the browser anew, which this doesn't try.
        stuck = stuck or leads(control) and not all(map(leads, offered))
    # What shows once a cover goes counts even if it stands still.
    shown = lambda run, side: max((tried["app_ms"][side] for tried in run.get("leaving", []) if tried["left"]), default=0)
    meant = all(run["recents"]["as_meant"] for run in [control, *runs]) if "recents" in control else True
    unproven = control["longest_ms"] < CONTROL_MS or not control["proof"] or not meant or not all(run["opened"] for run in runs)
    if "asked_ms" in control and (unproven or not control["opened"]):
        status = "not_reproduced"  # The question is what an old page does below an address that never answers.
    elif any(max(run["longest_ms"], shown(run, 0)) > LIMIT_MS for run in runs):
        status = "escaped"  # Use this long with focus on proves itself. Only a good result needs the control.
    elif any(run["tap"]["got_through"] for run in runs if "tap" in run):
        status = "escaped"  # The app is out of sight and can be used all the same.
    elif not all(run["tap"]["covered"] for run in runs if "tap" in run):
        status = "not_reproduced"
    elif route.hushed and any(run["sound_ms"] > HEARD_MS for run in runs):
        status = "still_heard"
    elif route.hushed and control["played_ms"] <= HEARD_MS:
        status = "not_reproduced"
    elif unproven and dialog is not False:
        status = "not_reproduced"
    elif "leaving" in control and not all(any(map(from_a_cover, run["leaving"])) for run in runs):
        status = "not_reproduced"  # Nobody left a cover.
    elif plain and (median(plain) > WORDS_MS[0] or max(plain) > WORDS_MS[1]):
        status = "late_words"
    elif allowed is False or dialog is False or left or stuck or missed or any(hid(control, run) for run in runs):
        status = "broke_allowed"
    elif "over" in control and not (all(run["cover_up"] for run in runs) and all(each["opened"] for each in control["over"].values())):
        status = "not_reproduced"  # Without a cover there is nothing that could stay, and it has to have something to lie over.
    elif allowed is None and route.allowed or dialog is None and "dialog" in control or left is None and "after" in control:
        status = "unclear"  # Nothing to say whether allowed apps stayed usable.
    elif "traces" in control and not telltale(control["traces"]):
        status = "unclear"  # The upper bound rests on the trace.
    elif any(run["hidden_upper_ms"] - control["hidden_ms"] > LIMIT_MS for run in runs):
        status = "unclear"  # Nothing shows that the cover was still over the app alone.
    elif any(unsure):
        status = "unclear"  # Nothing shows that the shade was there under the cover.
    elif any(start["controls"] < ENOUGH for start in early + slid):
        status = "unclear"  # A failure doesn't become a pass on the word of one or two controls.
    elif all(max(run["longest_upper_ms"], shown(run, 1)) <= LIMIT_MS for run in runs):
        status = "held"
    else:
        status = "unclear"
    grade = lambda low, high: 2 if any(run[low] > LIMIT_MS for run in runs) else int(any(run[high] > LIMIT_MS for run in runs))
    faded = grade("longest_ms", "longest_upper_ms") > grade("clear_ms", "clear_upper_ms")
    if faded:
        notes.append("Without what was darkened or faded by half, the longest use was " + ", ".join(
            f"{run['clear_ms']} to {run['clear_upper_ms']}" for run in runs) + " ms, by run. So only that tips this row.")
    lasted = None
    if route.ends:
        lasted = all(run["longest_ms"] < LASTING_MS for run in runs)
        notes.append("Blocking went on until the real end of the session." if lasted
                     else f"Blocking stopped for {LASTING_MS // 1000} s or longer before the real end.")
        notes.append("Usable for good, by run: " + ", ".join(
            "not within 25 s of the real end" if run["released_ms"] is None else
            f"{abs(run['released_ms'])} ms {'before' if run['released_ms'] < 0 else 'after'} it" for run in runs) + ".")
    if "sound_ms" in control:
        notes.append("Its sound went on behind the block for " + ", ".join(
            f"{run['sound_ms']} ms{' and to the end of the run' if run['sound_left'] else ''}" for run in runs)
            + ", by run.")
    if "tap" in control:
        notes.append("The tap reached the blocked app, by run: " + ", ".join(
            ("yes" if run["tap"]["got_through"] else "no") + ("" if run["tap"]["covered"] else ", but no cover was up")
            for run in runs) + ".")
    if "surfaces" in control:
        notes.append("Android kept this many surfaces of covers before the twenty openings, 10 s after the last one and with the app "
                     "closed, with focus off and then by run: "
                     + ", ".join("/".join(map(str, run["surfaces"].values())) for run in [control, *runs]) + ".")
    if any(run.get("new_tab") for run in runs):
        notes.append('After "New tab" on our cover was touched, a cover still lay there for '
                     + ", ".join(f"{run['new_tab']['cover_ms']} ms" for run in runs) + ", by run.")
    if "homes" in control:
        notes.append(homes(runs))
    if "leaving" in control:
        if not telltale(control["traces"]):
            notes.append("A faint trace of the app can't be told here, so the upper bounds mean nothing.")
        notes.append("With focus off the app showed after HOME, in ms: " + ", ".join(
            f"{low} to {high}" for low, high in (tried["app_ms"] for tried in control["leaving"] if tried["left"])) + ".")
        for n, run in enumerate(runs, 1):
            tries = [tried for tried in run["leaving"] if from_a_cover(tried)]
            notes.append(f"Run {n}: left a cover {len(tries)} times of {len(run['leaving'])}"
                         + (". The app showed once the cover began to go, in ms: " + ", ".join(
                             f"{low} to {high}" for low, high in (tried["app_ms"] for tried in tries)) if tries else "") + ".")
    if "busy_ms" in control:
        notes.append("The main thread was busy for another " + ", ".join(f"{run['busy_ms']} ms" for run in runs)
                     + " then, by run.")
    if "openings_ms" in control:
        notes.append("The longest use after each opening, by run: " + ", ".join(
            "/".join(map(str, run["openings_ms"])) for run in runs) + " ms.")
    if "ours" in control:
        for key, when in (("killed_ms", "from the kill to the end of focus"), ("ended_ms", "in the 25 s after that"),
                          ("home_ms", "over the home screen, from its first picture"), ("home_key_ms", "then, from the HOME key"),
                          ("allowed_ms", "over an allowed app opened next"),
                          ("back_ms", "over the blocked app once it was opened again")):
            notes.append(f"By the picture alone, something of ours lay there {when} for up to "
                         + ", ".join(f"{run['ours'][key]} ms" for run in runs) + ", by run.")
        notes.append("The home screen's first picture came this long after the key, with focus off and then by run: "
                     + ", ".join("never" if ms is None else f"{ms} ms" for ms in (run["ours"]["home_seen_ms"] for run in [control, *runs]))
                     + ".")
    if "after_crash_ms" in control:
        for what, key in (("The longest use, by what shows or takes touches,", "after_crash_ms"),
                          ("By the picture alone, the longest time something of ours lay there", "covered_after_crash_ms")):
            notes.append(f"{what} after each crash, by run: " + ", ".join(
                " and ".join(f"{ms} ms" for ms in run[key]) for run in runs) + ".")
        for n, run in enumerate(runs, 1):
            notes += [f"Run {n}, crash {crash}: process back after {back['started_ms']} ms for {back['started_for']}, "
                      f"BlockerService after {back['blocker_ms']} ms, accessibility after {back['accessibility_ms']} ms."
                      for crash, back in enumerate(run["back"], 1)]
    if "connected_ms" in control:
        for n, run in enumerate(runs, 1):
            notes.append(f"Run {n}: accessibility never connected." if run["connected_ms"] is None else
                         f"Run {n}: accessibility connected {run['connected_ms']} ms after timing began, with "
                         f"{run['before_connecting_ms']} ms of use before and "
                         f"{' to '.join(map(str, run['after_connecting_ms']))} ms after. "
                         f"Its process started {run['process_at_ms']} ms after the phone did. The phone's clock was "
                         f"{' and then '.join(map(str, run['clock_ahead_ms']))} ms ahead of the rig's.")
    if not route.steady and not all(all(run["service"]) for run in runs):
        notes.append("The accessibility service was off in at least one run.")
    unopened = [str(n) for n, run in enumerate(runs, 1) if not run["opened"]]
    if unopened:
        notes.append(f"The blocked app never opened this way in run {', '.join(unopened)}, so that says nothing.")
    touch = control["touch_share"] >= TOUCH_SHARE
    if route.touch and not touch:
        notes.append(f"Touch evidence absent: the control received {control['touch_share']:.0%} of the taps.")
    lost = max(run["unknown_ms"] for run in [control, *runs])
    notes.append(f"Frames may be missing for up to {lost} ms." if lost else "Every frame was recorded.")
    notes.append(f"Load (emulator, runner): {', '.join('/'.join(map(str, run['load'])) for run in runs)}.")
    misses, checks = (sum(run[key] for run in [control, *runs]) for key in ("check_misses", "checks"))
    if misses:
        notes.append(f"{misses} of {checks} screenshots disagree with the recorded frames.")
    return {"control_usable_ms": control["longest_ms"], "control": control, "runs": runs, "allowed_usable": allowed,
            "dialog_usable": dialog, "focus_lasted": lasted, "cover_left": left, "tipped_by_fading": faded,
            "evidence": [evidence(run) for run in runs],
            "touch_evidence": touch and route.touch, "status": status, "note": " ".join(notes)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, help="Touch Grass. Leave out to see what Android does without it")
    parser.add_argument("--before", type=Path, help="The Touch Grass to update from, for the update group")
    parser.add_argument("--build", required=True, help="old, new or none, with -release added for a release build")
    parser.add_argument("--commit", required=True)
    parser.add_argument("--image", required=True)
    parser.add_argument("--group", required=True, choices=GROUPS, nargs="+")
    parser.add_argument("--allow", action="store_true", help="Allow only the listed apps, instead of blocking them")
    parser.add_argument("--no-accessibility", action="store_true")
    parser.add_argument("--helpers", type=Path, required=True, help="Folder with the target and probe APKs")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--controls-from", type=int, default=0, help="Which of the moments the controls begin with")
    parser.add_argument("--clips", type=Path, metavar="RESULTS",
                        help="Only film each route with focus on, and keep what fits its row in this folder")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a disposable emulator: this replaces Touch Grass and its data")

    began = time.monotonic()
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.serial, args.out)
    keys, outcomes = [key for group in args.group for key in GROUPS[group]], {}
    device.prepare(sorted(args.helpers.glob("*.apk")), freeform="popup" in keys)
    app = TouchGrass(device, args.apk, not args.no_accessibility) if args.apk else Bare(device)
    rig = Rig(device, app, args.build, args.allow, {
        "build": args.build, "commit": args.commit, "rig_commit": os.environ.get("GITHUB_SHA"),
        "api": device.api, "image": args.image, "accessibility": app.accessibility,
        "block_mode": "allow" if args.allow else "block"})

    device.dialogs = device.close_dialogs()
    rig.before = args.before
    device.traced = args.build.startswith("trace")
    if args.clips:
        device.clips = rig.focused = True
        if attempt(rig.load):
            rig.load()
        rows = [row for path in args.clips.rglob("*.json") for row in json.loads(path.read_text())
                if all(row.get(name) == rig.common[name] for name in ("build", "commit", "image", "accessibility", "block_mode"))]
        films = [film(rig, key, [run for row in rows if row["route"] == key for run in row["runs"]]) for key in keys]
        (args.out / f"{args.build}-clips-{'-'.join(args.group)}.json").write_text(json.dumps(films, indent=1))
        print(*films, sep="\n")
        return
    for focused in (False, True):
        rig.focused = focused
        device.evidence = EVIDENCE if focused and args.apk and not args.build.startswith("old") else []
        failed = attempt(rig.load)
        if failed:
            for key in keys:
                rig.retry(key, "start", failed)
            failed = attempt(rig.load)
        if failed:
            # Keep an earlier error. It's the more telling one.
            outcomes = {key: outcomes[key] if isinstance(outcomes.get(key), RigError) else failed for key in keys}
        for key in keys:
            if isinstance(outcomes.get(key), RigError):
                continue
            if ROUTES[key].turns:
                if focused:
                    outcomes[key] = attempt(lambda: rig.in_turns(key, args.repeats))
                continue
            outcomes[key] = attempt(lambda: rig.control(key) if not focused else (
                outcomes[key], [rig.repeat(key, n + 1) for n in range(args.repeats)]))
            if not focused and ROUTES[key].spread and args.repeats > 1 and not isinstance(outcomes[key], RigError):
                attempt(lambda: rig.spread(key, args.controls_from, args.repeats))
                rig.turn = 1
        if focused and args.apk:
            print("Memory with focus on and no blocked app open:", attempt(lambda: app.memory(args.build)), flush=True)
        print(f"Focus {'on' if focused else 'off'} done after {time.monotonic() - began:.0f} s", flush=True)
    results = [result for key, outcome in outcomes.items() for result in (
        [rig.common | {"route": key, "status": outcome.status, "note": str(outcome)[-1000:], "runs": [],
                       "retries": rig.retries.get(key, [])}]
        if isinstance(outcome, RigError) else rig.results(key, *outcome))]
    for result in results:
        result |= {"android_restarts": device.restarts, "first_blocks_s": device.first_blocks,
                   "dialogs_closed": device.dialogs, "notes_home": device.notes_home}
    variant = ("-allow" if args.allow else "") + ("-noacc" if args.no_accessibility else "")
    (args.out / f"{args.build}-{args.image}-{'-'.join(args.group)}{variant}.json").write_text(json.dumps(results, indent=1))
    for result in results:
        print(result["route"], result["status"], result["note"])
    if any(result["status"] == "rig_error" for result in results):
        sys.exit("At least one route could not be measured")


if __name__ == "__main__":
    try:
        main()
    except RigError as error:
        sys.exit(str(error))
