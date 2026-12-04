"""The scripted session on the reference phone and the device checks (D1-D12). See BUILDING.md section 9 and PRIVACY.md (leak audit).

Needs: the phone on adb (no root), the audit APK (debuggable twin of the release build: same R8 rules, applicationId .audit), optionally the signed
release APK (non-debuggable: network, log, backup, screenshot and dump checks only, run-as cannot read it). Installs and removes its own helper app
(taen.audit.helper, no network permission). Restores the default keyboard and leaves the phone asleep, whatever happens."""
import glob
import importlib.util
import itertools
import os
import re
import shutil
import subprocess
import sys
import time
import traceback

import apk as apklib
import device_checks as dc
import helper_build
import netstats
import selftest
import static_checks as sc
from dev import Dev
from model import FAIL, GAP, INFO, PASS, Result, verdict

CANARIES = dc.CANARIES
HELPER = helper_build.PACKAGE
HELPER_ACTIVITY = HELPER + "/taen.audit.FieldActivity"
LAUNCH_FLAGS = "-f 0x10008000"  # NEW_TASK | CLEAR_TASK: a fresh helper task every time
ORIGINAL_IME = "com.android.inputmethod.latin/.LatinIME"
CLIP_SETTLE_WAIT = 3.5  # seconds after a copy: the keyboard keeps a copy ClipboardHistoryManager.SETTLE_MILLIS (1.5 s) before it stores it


FIELD_MARKS = itertools.count(1)  # with the time in microseconds: a mark no field opened before (in this run or an earlier one) has


class UnboundField(RuntimeError):
    """No proof that the keyboard is bound to the field the audit opened last (Run.bound_proof): a reading then proves no PASS (device_checks.bound_verdict)."""


class Proofs:
    """The binding proofs of one check, collected without ending it: every reading is still taken, so leak evidence in it counts (device_checks.bound_verdict
    decides: leak evidence FAILs, else a missing proof is a GAP). `lines` are the proofs, `missing` the readings without one and why."""

    def __init__(self, run):
        self.run, self.lines, self.missing = run, [], []

    def take(self, label, read=None):
        """Runs read() (default: run.bound_proof; also run.field_attached, run.started_before) and records its proof under `label`, or the reason it has none
        (UnboundField). Returns the proof or None."""
        try:
            proof = (read or self.run.bound_proof)()
        except UnboundField as e:
            self.missing.append("%s: %s" % (label, e))
            return None
        self.lines.append("%s: %s" % (label, proof))
        return proof

    def nodes(self, label):
        """One dump of the screen for a reading behind a negative assertion (no chip, no key, no toolbar): the binding is proven before and after the dump. The
        dump is taken and returned whatever the proofs say (what it shows still counts); a binding lost before the dump is missing even if it comes back after.
        Returns (nodes, proof or None)."""
        try:
            self.run.bound_proof()
            lost = None
        except UnboundField as e:
            lost = e
        nodes = self.run.dev.nodes(True)
        if lost is not None:
            self.missing.append("%s: %s" % (label, lost))
            return nodes, None
        return nodes, self.take(label)


def load_device_scan(root):
    spec = importlib.util.spec_from_file_location("device_scan", os.path.join(root, "tools", "device-scan.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def version_name(root):
    with open(os.path.join(root, "app", "build.gradle.kts")) as f:
        return re.search(r'versionName = "([^"]+)"', f.read()).group(1)


class Run:
    def __init__(self, root, args):
        self.root, self.args = root, args
        self.dev = Dev(args.serial)
        self.out = os.path.join(args.out, "device")
        os.makedirs(self.out, exist_ok=True)
        self.work = os.path.expanduser("~/.cache/taen-audit")
        self.results = []
        self.meta = {}
        self.pkg = None
        self.log_proc = None
        self.log_ended = None  # when the logcat stream ended before stop_logcat: where, and how (then the capture is not the whole session)
        self.log_path = os.path.join(self.out, "logcat-session.txt")
        self.scan = load_device_scan(root)
        self.test_mode_started = None

    # ------------------------------------------------------------ bookkeeping
    def add(self, r):
        self.results.append(r)
        print(r, flush=True)
        return r

    def step(self, ident, title, fn):
        """Runs one check; an exception becomes a GAP (could not run), never a PASS."""
        try:
            out = fn()
            for r in out if isinstance(out, list) else [out]:
                if r is not None:
                    self.add(r)
        except Exception as e:  # noqa: BLE001
            self.add(Result(ident, title, GAP, "could not run: %s: %s" % (type(e).__name__, str(e)[:160]), traceback.format_exc().splitlines()[-6:]))
        self.stream_check("the end of step " + ident)

    def save(self, name, text):
        with open(os.path.join(self.out, name), "w") as f:
            f.write(text)

    # ------------------------------------------------------------ phone helpers
    def settings_home(self):
        d = self.dev
        d.sh("am start %s -n %s/helium314.keyboard.settings.SettingsActivity" % (LAUNCH_FLAGS, self.pkg))
        time.sleep(2.5)
        if d.find("Finished", exact=True):  # first-run wizard
            d.tap_text("Finished", exact=True)
            d.sh("am start %s -n %s/helium314.keyboard.settings.SettingsActivity" % (LAUNCH_FLAGS, self.pkg))
            time.sleep(2.5)
        if d.find("Welcome to Taen", exact=True):  # 1.1.0 first-run guide (shown once after a fresh install): Skip sets its flag
            d.tap_text("Skip", exact=True)
            time.sleep(1)
        if not d.wait_text("Languages & Layouts", 6):
            try:
                self.scroll_to("Languages & Layouts")  # the Everyday section (1.1.0) is above it
            except RuntimeError:
                raise RuntimeError("settings home not shown: " + "; ".join(d.texts()[:8]))

    def open_section(self, name):
        """A section of the settings home (Privacy, Advanced...): since 1.1.0 the Everyday section is above them, so they are below the first screen."""
        self.scroll_to(name, max_y=1780)  # at the end of the list Advanced and About sit at y 1686 and 1842 (measured on the reference phone)
        self.dev.tap_text(name, exact=True)

    def scroll_to(self, text, exact=True, tries=10, up=False, max_y=1600):
        d = self.dev
        for _ in range(tries):
            n = d.find(text, exact=exact)
            if n and 300 < n["cy"] < max_y:
                return n
            d.sh("input swipe 540 %d 540 %d 400" % ((700, 1300) if up else (1300, 700)))
            time.sleep(0.9)
        raise RuntimeError("not found by scrolling: " + text)

    BIND_TIMEOUT_S, BIND_POLLS, BIND_POLL_S = 20, 40, 0.5  # field() waits for the keyboard to bind to the new field: 20 s, at most 40 readings 0.5 s apart

    binding = None  # {"focus", "mark", "proof", "state"} of the field that field() opened last; proof None when the keyboard never bound to it

    def field(self, focus="normal", **extras):
        """Opens the helper's field and waits (bounded) until the keyboard is bound to it (binding_proof); the result is self.binding, which bound_proof and
        Proofs.nodes use. Every field gets a new mark (the helper puts it in the field's privateImeOptions), so the keyboard of the field before can never pass
        for this one. `normalize=False` (not an extra of the helper) leaves the keyboard as it is: normalize_keyboard taps (the arrow of the toolbar, Close of
        the clipboard view), and a tap under the helper's overlay is a covered touch that makes the keyboard warn, which starts its 10 s wait for the next one."""
        normalize = extras.pop("normalize", True)
        mark, command = self.field_command(focus, **extras)
        self.dev.sh(command)
        time.sleep(2.5)
        self.binding = None
        if extras.get("keyboard", True) is not False:
            self.await_field(focus, mark)
            time.sleep(0.8)
            if normalize:
                self.normalize_keyboard()

    @staticmethod
    def field_command(focus, **extras):
        """(mark, the `am start` of the helper's `focus` field with that new mark). field() runs it; D6f runs two of them in one shell command, so that the
        phone itself times the second start (the marks change nothing of that timing)."""
        mark = "%s.%d.%d" % (focus, time.time_ns() // 1000, next(FIELD_MARKS))
        return mark, "am start %s -n %s --es focus %s --es nonce %s%s" % (LAUNCH_FLAGS, HELPER_ACTIVITY, focus, mark, "".join(
            (" --ez %s %s" % (k, str(v).lower())) if isinstance(v, bool) else (" --ei %s %d" % (k, v)) if isinstance(v, int) else (" --es %s '%s'" % (k, v)) for k, v in extras.items()))

    def await_field(self, focus, mark):
        """Waits (bounded) for the keyboard to bind to the field opened with `mark` (field_command) and makes it the field of bound_proof and Proofs.nodes."""
        self.binding = self.await_binding(focus, mark)

    def started_before(self, focus, mark, next_mark):
        """The proof that the keyboard started its input in the traced field with `mark` (opened with trace=True) before the field with `next_mark` opened:
        the field's own line in the helper's log (device_checks.input_start_proof), by this build's keyboard. Raises UnboundField otherwise (a GAP, never a PASS)."""
        lines = self.dev.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace").splitlines()
        proof = dc.input_start_proof(lines, mark, "%s/%s" % (self.pkg, dc.KEYBOARD_SERVICE), next_mark)
        if not proof:
            raise UnboundField("no proof that the keyboard started its input in the %s field %s before the next field %s opened (helper log: %s)" % (
                focus, mark, next_mark, [l[-120:] for l in lines if mark in l or next_mark in l][:4]))
        return proof

    def ime_state(self):
        return dc.ime_input_state(self.dev.sh("dumpsys input_method", timeout=30))

    def await_binding(self, focus, mark):
        state, end = None, time.time() + self.BIND_TIMEOUT_S
        for _ in range(self.BIND_POLLS):
            state = self.ime_state()
            proof = dc.binding_proof(state, HELPER, mark)
            if proof:
                return {"focus": focus, "mark": mark, "proof": proof, "state": state}
            if time.time() > end:
                break
            time.sleep(self.BIND_POLL_S)
        return {"focus": focus, "mark": mark, "proof": None, "state": state}

    def bound_proof(self):
        """The owner of "the keyboard is bound to the field that field() opened last": that field's binding was proven when it opened, and the keyboard's state
        now still proves it (same mark). Returns the proof line; raises UnboundField otherwise (the check is a GAP, never a PASS)."""
        b = self.binding
        if not b or not b["proof"]:
            raise UnboundField("no proof that the keyboard bound to the %s field just opened (keyboard state: %s)" % (b and b["focus"], b and b["state"]))
        now = self.ime_state()
        if not dc.binding_proof(now, HELPER, b["mark"]):
            raise UnboundField("the keyboard is no longer bound to the %s field %s (keyboard state: %s)" % (b["focus"], b["mark"], now))
        return b["proof"] + "; still bound after the reading"

    def field_attached(self, focus, **extras):
        """Opens the helper's field in a NEW process and returns the proof that the keyboard has started its input there (bound_proof), so what follows
        happens with the keyboard attached, however long that took. Raises UnboundField when it did not (the field is open all the same; Proofs.take records it)."""
        self.dev.sh("am force-stop %s" % HELPER)
        time.sleep(1)
        self.field(focus, **extras)
        return self.bound_proof()

    def copy_in_field(self, text, sensitive=False):
        """The helper puts `text` on the clipboard now (it is in front with its field focused). Raises when the helper did not do it."""
        d = self.dev
        before = d.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace").count("clip set")
        d.sh("am broadcast -a taen.audit.COPY -p %s --es copy '%s' --ez sensitive %s" % (HELPER, text, "true" if sensitive else "false"))
        for _ in range(10):
            time.sleep(0.5)
            if d.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace").count("clip set") > before:
                return
        raise RuntimeError("the helper did not put the text on the clipboard after the command")

    def normalize_keyboard(self):
        """The keyboard remembers the clipboard view and the open toolbar across fields: back to the plain letter keys with the suggestion strip."""
        d = self.dev
        self.close_clipboard()
        if d.find("Undo", windows=True, exact=True):  # toolbar open: the arrow closes it and the strip shows suggestions again
            m = d.find("More keys", windows=True)
            if m:
                d.tap(m["cx"], m["cy"])
                time.sleep(0.8)

    def field_text(self, focus="normal"):
        n = self.dev.find("field_" + focus)
        return n["text"] if n else None

    def switch_layout(self, label):
        """Long press on space opens the system input method picker; pick 'label' (language name, then Taen)."""
        d = self.dev
        self.picker_items()
        item = d.find(label + "\nTaen", exact=True)
        if not item:
            raise RuntimeError("no input method item %r: %s" % (label, d.texts()))
        d.tap(item["cx"], item["cy"])
        time.sleep(1.3)

    def strip_texts(self):
        return [t for t in self.dev.texts(True) if t and "notification" not in t and "kB/s" not in t]

    def clipboard_entries(self):
        """Opens the keyboard's clipboard history (toolbar key) and returns the entry texts in the list below the toolbar."""
        d = self.dev
        for _ in range(4):
            if d.find("Close clipboard history", windows=True):
                break
            n = d.find("Clipboard", windows=True)
            if n:
                d.tap(n["cx"], n["cy"])
                time.sleep(1.5)
            else:
                m = d.find("More keys", windows=True)
                if m:
                    d.tap(m["cx"], m["cy"])
                time.sleep(1.0)
        nodes = d.nodes(True)
        close = next((x for x in nodes if x["desc"] == "Close clipboard history"), None)
        below = close["bounds"][3] if close else 1250  # the entries are below the toolbar row of the open history
        return [x["text"] for x in nodes if x["pkg"].startswith(self.pkg) and x["bounds"][1] >= below and x["text"]]

    def read_system_clip_flag(self):
        """(text, sensitive) of the primary clip as another app reads it: the helper logs both when it comes to the front."""
        self.field("normal", read=True)
        time.sleep(1.5)
        text = self.dev.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace")
        t = re.findall(r"primary clip read: text=(.*)", text)
        f = re.findall(r"primary clip sensitive: (\w+)", text)
        return (t[-1].strip() if t else None), ({"true": True, "false": False}.get(f[-1]) if f else None)

    def toolbar_open(self):
        d = self.dev
        if not d.find("Clipboard", windows=True):
            n = d.find("More keys", windows=True)
            if n:
                d.tap(n["cx"], n["cy"])
                time.sleep(1)

    # ------------------------------------------------------------ setup
    def stream_check(self, where):
        """The logcat stream is a child process. If it has ended without our stop, remember where we noticed it: D2 then names the gap
        (log_check) instead of reporting a clean scan of a part of the session."""
        p = self.log_proc
        if p is None or self.log_ended is not None:
            return
        rc = p.poll()
        if rc is not None:
            self.log_ended = "the logcat stream (adb logcat, exit code %s) had ended by the %s: the capture holds %d bytes and not the whole session" % (
                rc, where, os.path.getsize(self.log_path))

    def start_logcat(self):
        self.log_ended = None
        self.dev.logcat_clear()
        self.log_path = os.path.join(self.out, "logcat-%s.txt" % self.pkg)  # one file per build under test
        self.log_file = open(self.log_path, "wb")
        self.log_proc = subprocess.Popen(self.dev.adb_cmd + ["logcat", "-b", "all", "-v", "threadtime"], stdout=self.log_file, stderr=subprocess.DEVNULL)
        time.sleep(1)
        self.dev.sh("log -t AUDIT-CONTROL 'planted control %s %s'" % (CANARIES["latin"], CANARIES["cyrillic"]))

    def stop_logcat(self):
        time.sleep(1.5)
        self.stream_check("stop of the capture")
        if self.log_proc:
            self.log_proc.terminate()
            self.log_proc.wait(timeout=10)
            self.log_file.close()
            self.log_proc = None
        with open(self.log_path, "rb") as f:
            return f.read().decode("utf-8", "replace")

    def install(self, apk_path, package, uninstall_first=True):
        d = self.dev
        if uninstall_first:
            d.sh("pm uninstall %s" % package)
        out = d.adb("install", "-r", apk_path, timeout=180).stdout.decode(errors="replace")
        if "Success" not in out:
            raise RuntimeError("install failed: " + out[:200])

    def enable_ime(self, package):
        d = self.dev
        ime = package + "/helium314.keyboard.latin.LatinIME"
        for _ in range(6):
            if "now enabled" in d.sh("ime enable " + ime) or ime in d.sh("ime list -s"):
                d.sh("ime enable " + ime)
                break
            time.sleep(1.5)
        out = d.sh("ime set " + ime)
        if "selected" not in out:
            raise RuntimeError("ime set failed: " + out[:120])

    def language_switch(self, name, row_text=None):
        """Turns the switch at the right edge of a language row in Languages & Layouts (the row text is `name`)."""
        d = self.dev
        self.settings_home()
        d.tap_text("Languages & Layouts")
        time.sleep(1)
        if name == "English (US)":
            for _ in range(8):
                d.sh("input swipe 540 600 540 1500 250")
                time.sleep(0.4)
        n = self.scroll_to(name)
        d.tap(954, n["cy"])
        time.sleep(1.5)
        d.key("KEYCODE_BACK")
        time.sleep(1)

    def picker_items(self):
        """Opens the input method picker (long press on space, once the keyboard is up) and returns its item texts; leaves it open."""
        d = self.dev
        for _ in range(10):
            if d.find("More keys", windows=True):
                break
            time.sleep(1)
        d.sh("input swipe 540 1812 540 1812 900")
        time.sleep(1.3)
        return [t for t in d.texts() if "\n" in t]

    def check_default_languages(self):
        """A new install has English and Bulgarian enabled without any setup: both are in the picker."""
        d = self.dev
        items = []
        for _ in range(3):  # the first keyboard start after an install can be slow enough to lose the long press: an empty picker is a lost press, not a missing language
            self.field("normal")
            items = self.picker_items()
            d.key("KEYCODE_BACK")
            if items:
                break
            time.sleep(3)
        if not any(i.startswith("Bulgarian\nTaen") for i in items) or not any(i.startswith("English (US)\nTaen") for i in items):
            raise RuntimeError("English and Bulgarian are not both enabled by default: %s" % items)
        return items

    def setup_trigger_word(self):
        d = self.dev
        self.settings_home()
        self.open_section("Privacy")
        time.sleep(1)
        self.scroll_to("Self-destruct")
        d.tap_text("Self-destruct", exact=True)
        time.sleep(1)
        d.tap_text("Set a trigger word")
        time.sleep(1.2)
        fields = [n for n in d.nodes() if n["class"] == "EditText"]
        if len(fields) < 2:
            raise RuntimeError("trigger word dialog not shown: " + "; ".join(d.texts()[:8]))
        d.tap(fields[0]["cx"], fields[0]["cy"])
        time.sleep(0.5)
        d.type_text_field(CANARIES["trigger_word"])
        d.key(61)  # TAB to the second field
        time.sleep(0.4)
        d.type_text_field(CANARIES["trigger_word"])
        d.tap_text("OK", exact=True)
        time.sleep(2)

    def start_test_mode(self):
        d = self.dev
        self.settings_home()
        self.open_section("Privacy")
        time.sleep(1)
        self.scroll_to("Self-destruct")
        d.tap_text("Self-destruct", exact=True)
        time.sleep(1)
        d.tap_text("Start test mode")
        time.sleep(1.5)
        if d.find("Start", exact=True):  # a confirmation dialog, when there is one
            d.tap_text("Start", exact=True)
        self.test_mode_started = time.time()

    # ------------------------------------------------------------ the typing session
    def session(self):
        d = self.dev
        notes = []
        # 1. English: letters, learned word (typed twice with a space)
        self.field("normal")
        self.switch_layout("English (US)")
        d.type_keys("en", CANARIES["latin"] + " " + CANARIES["latin"] + " ")
        notes.append("english normal field: %r" % self.field_text())
        # 2. emoji suggestions in the strip for an English and a Bulgarian keyword
        d.type_keys("en", "dog")
        notes.append("strip after 'dog': %s" % "; ".join(self.strip_texts()[-6:]))
        d.sh("input keyevent 67 67 67")
        # 3. glide in English
        d.glide("en", "hello")
        time.sleep(0.8)
        notes.append("english glide 'hello': %r" % self.field_text())
        # 4. Bulgarian: letters, glide
        self.switch_layout("Bulgarian")
        d.type_keys("bg", " " + CANARIES["cyrillic"] + " " + CANARIES["cyrillic"] + " ")
        d.glide("bg", "здравей")
        time.sleep(0.8)
        notes.append("bulgarian typing and glide: %r" % self.field_text())
        d.type_keys("bg", "куче")
        notes.append("strip after 'куче': %s" % "; ".join(self.strip_texts()[-6:]))
        self.switch_layout("English (US)")
        # 5. password field and the no-learning field (nothing may be learned there)
        self.field("password")
        d.type_keys("en", CANARIES["latin_password"] + " ")
        notes.append("password field typed (strip shows %s)" % "; ".join(self.strip_texts()[-4:]))
        self.field("nolearn")
        d.type_keys("en", CANARIES["latin_password"] + " ")
        # 6. incognito evidence: prefix in a normal field suggests the learned word but not the password-field word
        self.field("normal")
        d.type_keys("en", CANARIES["latin"][:4])
        strip_normal = self.strip_texts()
        d.sh("input keyevent 67 67 67 67")
        d.type_keys("en", CANARIES["latin_password"][:4])
        strip_pw = self.strip_texts()
        d.sh("input keyevent 67 67 67 67")
        self.save("session-notes.txt", "\n".join(notes))
        return notes, strip_normal, strip_pw

    def clipboard_session(self):
        """D6: a normal copy is kept, a sensitive one and one made in a password field are not; paste from the history leaves the system clip alone. Each copy
        is made whatever its field's proof says (Proofs: a missing one is recorded), so the history is always read. Returns (found, pasted, proofs)."""
        d = self.dev
        found, proofs = {}, Proofs(self)
        for key, focus, sens in (("clip_normal", "normal", False), ("clip_sensitive", "normal", True), ("clip_password", "password", False)):
            proofs.take("%s copied with the keyboard bound" % key, lambda: self.field_attached(focus))  # the copy comes when the keyboard has started its input there, not after a fixed wait
            self.copy_in_field(CANARIES[key], sensitive=sens)
            time.sleep(CLIP_SETTLE_WAIT)
        self.field("normal")
        shown = self.clipboard_entries()
        for key in ("clip_normal", "clip_sensitive", "clip_password"):
            found[key] = any(CANARIES[key] in t for t in shown)
        pasted = None
        item = d.find(CANARIES["clip_normal"], windows=True)
        if item:
            d.tap(item["cx"], item["cy"])
            time.sleep(1.2)
            pasted = self.field_text()
        self.close_clipboard()
        return found, pasted, proofs

    def close_clipboard(self):
        n = self.dev.find("Close clipboard history", windows=True)
        if n:
            self.dev.tap(n["cx"], n["cy"])
            time.sleep(1)

    def read_system_clip(self):
        self.field("normal", read=True)
        time.sleep(1.5)
        text = self.dev.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace")
        m = re.findall(r"primary clip read: (.*)", text)
        return m[-1].strip() if m else None
