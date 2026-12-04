"""The order of the device audit: setup, typing session, checks, planted-failure proofs, real wipe, release-build session, cleanup."""
import os
import re
import subprocess
import time

import apk as apklib
import device_checks as dc
import device_run as dr
import helper_build
import netstats
import selftest
import static_checks as sc
from device_run import CANARIES, HELPER, HELPER_ACTIVITY, ORIGINAL_IME, Run, version_name
from model import FAIL, GAP, INFO, PASS, Result, verdict

ALL = list(CANARIES.values())


def strings_value(root, name):
    with open(os.path.join(root, "app", "src", "main", "res", "values", "strings.xml")) as f:
        m = re.search(r'<string name="%s">(.*?)</string>' % name, f.read())
    return m.group(1)


# ------------------------------------------------------------------ data at rest (D3, D8)

def data_scan(run, label, expect_stores=True):
    """Scans both data directories of the audit build and the external directories. Returns (hits, problems, rows, sizes {path: sha})."""
    import hashlib
    scan = run.scan
    by_text = {c: 0 for c in ALL}
    problems, rows, digests = [], [], {}
    for lab, base in (("user", "/data/user/0/{pkg}"), ("user_de", "/data/user_de/0/{pkg}")):
        data = scan.fetch(run.dev.serial, run.pkg, base)
        r, h, probs = scan.scan_tar(data, ALL, forbid=list(scan.LEGACY_FORBID))
        for path, size, counts in r:
            rows.append("%s/%s %d bytes" % (lab, path, size))
        for c, n in h.items():
            by_text[c] += n
        problems += ["%s: %s" % (lab, p) for p in probs]
        import io
        import tarfile
        with tarfile.open(fileobj=io.BytesIO(data)) as tar:
            for m in tar:
                if m.isfile():
                    digests["%s/%s" % (lab, m.name.lstrip("./"))] = hashlib.sha256(tar.extractfile(m).read()).hexdigest()
    problems += run.scan.scan_external(run.dev.serial, run.pkg)
    names = " ".join(rows)
    if expect_stores and not re.search(r"no_backup/taen/\S*\.enc", names):
        problems.append("no encrypted store file under no_backup/taen (the app stored nothing? the check would pass for the wrong reason)")
    hits = {name: by_text[text] for name, text in CANARIES.items()}
    plain = [k for k, v in hits.items() if v]
    problems += ["plaintext canary %s (%s) found %d time(s) in the app's data" % (k, CANARIES[k], hits[k]) for k in plain]
    return hits, problems, rows, digests


def check_data_at_rest(run, ident, title, expect_stores=True):
    hits, problems, rows, digests = data_scan(run, ident, expect_stores)
    run.save("data-scan-%s.txt" % ident.lower(), "\n".join(rows + ["problems:"] + problems))
    return verdict(ident, title, problems, "no canary in any encoding (UTF-8, UTF-16 LE/BE, Windows-1251, dictionary trie) in %d files of both data directories; no file in the external app directories; encrypted stores present" % len(rows), rows[:30]), digests


# ------------------------------------------------------------------ network

def network_check(run, base_all, final_all, pkgs, label="D1"):
    """The kernel's per-UID counters did not move for the Taen UID(s); the shell UID (curl, run as positive control) moved."""
    d = run.dev
    problems, details = [], []
    for pkg in pkgs:
        uid = netstats.uid_of(d, pkg)
        b, f = base_all.get(uid, (0, 0)), final_all.get(uid, (0, 0))
        details.append("%s uid %s: rx/tx bytes before %s after %s" % (pkg, uid, b, f))
        if f != (0, 0) or b != (0, 0):
            problems.append("%s (uid %s) has network traffic: before %s after %s" % (pkg, uid, b, f))
    p, det = process_socket_problems(run, pkgs)
    problems += p
    details += det
    details.append("no root: tcpdump and iptables counters are not available; per-UID platform counters, process groups and /proc/net rows are the evidence (positive control below)")
    return verdict(label, "No network: per-UID traffic zero across the session, no inet group, no socket rows", problems,
                   "traffic 0 bytes for %s over the whole session; the processes lack group 3003 (inet), so socket() is refused by the kernel" % ", ".join(pkgs), details)


PROC_NET = "cat /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6"


def process_socket_problems(run, pkgs):
    """The processes of [pkgs] hold no inet group (so the kernel refuses socket()) and own no row of /proc/net/{tcp,tcp6,udp,udp6}. Reads only: nothing
    is switched off, so it also runs over adb on Wi-Fi. A package with no running process is a problem (the check would see nothing)."""
    d = run.dev
    problems, details = [], []
    for pkg in pkgs:
        pids = d.sh("pidof %s" % pkg).split()
        if not pids:
            problems.append("%s has no running process: its groups cannot be read" % pkg)
        for pid in pids:
            status = d.sh("cat /proc/%s/status" % pid)
            problems += ["%s pid %s: %s" % (pkg, pid, p) for p in dc.check_no_inet_group(status)]
            details.append("%s pid %s Groups: %s" % (pkg, pid, sorted(dc.gids_of(status) or [])))
    rx = d.sh(PROC_NET).splitlines()
    for pkg in pkgs:
        uid = netstats.uid_of(d, pkg)
        if uid is None:  # no uid, no rows to match: the check would pass for the wrong reason
            problems.append("%s: its uid cannot be read, so its socket rows cannot be told apart" % pkg)
            continue
        rows = dc.socket_rows_for_uid("\n".join(rx), uid)
        if rows:
            problems.append("%s owns %d socket row(s) in /proc/net/*" % (pkg, len(rows)))
    details.append("/proc/net/{tcp,tcp6,udp,udp6}: %d rows readable, none owned by the Taen uid(s)" % len(rx))
    return problems, details


def process_network_check(run, pkgs, label="D1s"):
    """D1s/D1sr: the process half of D1 (inet group, socket rows), which needs no Wi-Fi toggle; over Wi-Fi it runs while the counters (D1) are a GAP."""
    problems, details = process_socket_problems(run, pkgs)
    return verdict(label, "No inet group, no socket rows", problems,
                   "%s: no process holds group 3003 (inet), so socket() is refused by the kernel; no socket row in /proc/net" % ", ".join(pkgs), details)


def process_network_control(run):
    """T-D1s: the same two readers flag the shell: it holds the inet group, and over adb on Wi-Fi adbd (uid 2000) owns the TCP socket of the session."""
    d = run.dev
    grp = dc.check_no_inet_group(d.sh("cat /proc/self/status"))
    rows = dc.socket_rows_for_uid(d.sh(PROC_NET), 2000)
    ok = bool(grp) and bool(rows)
    return Result("T-D1s", "D1s can fail: the same group test flags the shell, the same row reader finds the socket of the adb session", PASS if ok else FAIL,
                  "group test on the shell: %s; socket rows of uid 2000: %d" % ("flagged (holds 3003)" if grp else "NOT FLAGGED", len(rows)))


def network_control(run):
    """The same readers on the shell UID after a real download must see the traffic and the inet group: shows the checks can fail."""
    d = run.dev
    before = netstats.read(d)
    out = d.sh("curl -s -o /dev/null -w '%{size_download}' http://neverssl.com/")
    after = netstats.read(d)
    shell_before, shell_after = before.get(2000, (0, 0)), after.get(2000, (0, 0))
    moved = shell_after != shell_before
    grp = dc.check_no_inet_group(d.sh("cat /proc/self/status"))
    ok = moved and bool(grp)
    return Result("T-D1", "D1 can fail: the same counters see the shell's own download, the same group test flags the shell", PASS if ok else FAIL,
                  "after a curl download the shell uid 2000 counters moved %s -> %s; group test on the shell: %s" % (shell_before, shell_after, "flagged (holds 3003)" if grp else "NOT FLAGGED"))


# ------------------------------------------------------------------ logs and dumps

def log_check(run, text, label="D2"):
    hits, scanned = dc.scan_log(text, CANARIES)
    activity = len([1 for l in text.splitlines() if run.pkg in l])
    problems = ["canary %s (%s) in logcat: %s" % (k, CANARIES[k], v[0]) for k, v in hits.items()]
    if run.log_ended and not problems:  # a clean scan of a part of the session says nothing about the rest: name the gap, do not pass it (a hit in the part is still a FAIL)
        return Result(label, "logcat has no canary (typed text, clipboard, passphrase, trigger word)", GAP, "not the whole session: " + run.log_ended), text
    if activity == 0:
        problems.append("logcat holds no line that mentions %s: the capture may have missed the session" % run.pkg)
    return verdict(label, "logcat has no canary (typed text, clipboard, passphrase, trigger word)", problems,
                   "%d log lines scanned (all buffers, streamed through the whole session; %d mention the package), 0 canary hits" % (scanned, activity)), text


def log_control(text):
    hits, _ = dc.scan_log(text, CANARIES, skip_tags=())
    ok = "latin" in hits and "cyrillic" in hits
    return Result("T-D2", "D2 can fail: the planted control line (tag AUDIT-CONTROL, both canaries) is found by the same scanner", PASS if ok else FAIL,
                  "control found: %s" % sorted(hits))


def dump_check(run):
    d = run.dev
    outs = {}
    outs["service"] = d.sh("dumpsys activity service %s/helium314.keyboard.latin.LatinIME" % run.pkg, timeout=60)
    outs["package"] = d.sh("dumpsys package %s" % run.pkg, timeout=60)
    outs["input_method"] = d.sh("dumpsys input_method", timeout=60)
    outs["clipboard"] = d.sh("dumpsys clipboard", timeout=60)
    outs["meminfo"] = d.sh("dumpsys meminfo %s" % run.pkg, timeout=60)
    problems = []
    for k, text in outs.items():
        h = dc.scan_bytes(text.encode("utf-8", "replace"), CANARIES)
        for c, n in h.items():
            if n and not (k == "clipboard" and c.startswith("clip_password")):  # the system clipboard holds the last clip by design
                problems.append("canary %s in dumpsys %s (%d)" % (c, k, n))
    clip_has = dc.scan_bytes(outs["clipboard"].encode(), CANARIES)
    run.save("dumpsys-service.txt", outs["service"])
    return verdict("D9", "dumpsys of the keyboard service, package, input method and meminfo holds no canary", problems,
                   "5 dumps (%s) scanned, no canary; (the system clipboard dump %s the last system clip, which is the phone's own state, not Taen's)" % (
                       ", ".join("%s %d B" % (k, len(v)) for k, v in outs.items()), "shows" if any(clip_has.values()) else "does not show"))


def permissions_check(run, pkg=None):
    d = run.dev
    pkg = pkg or run.pkg
    text = d.sh("dumpsys package %s" % pkg, timeout=60)
    section = text.split("requested permissions:")[-1].split("install permissions:")[0] if "requested permissions:" in text else ""
    requested = sorted(set(re.findall(r"^\s{4,}([\w.]+)(?::.*)?$", section, re.M)))
    inst = text.split("install permissions:")[-1].split("User 0:")[0] if "install permissions:" in text else ""
    granted = sorted(set(re.findall(r"^\s+([\w.]+): granted=true", inst, re.M)))
    return requested, granted


# ------------------------------------------------------------------ backup, screen

def backup_archive(run, pkg, name):
    """`adb backup` of one package: (members, raw size). The phone asks for a confirmation, which the script taps."""
    out = os.path.join(run.work, name)
    if os.path.exists(out):
        os.remove(out)
    p = subprocess.Popen(run.dev.adb_cmd + ["backup", "-f", out, "-noapk", pkg], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    time.sleep(4)
    for label in ("Back up my data", "BACK UP MY DATA"):
        n = run.dev.find(label)
        if n:
            run.dev.tap(n["cx"], n["cy"])
            break
    try:
        p.communicate(timeout=90)
    except subprocess.TimeoutExpired:
        p.kill()
        raise RuntimeError("adb backup did not finish")
    with open(out, "rb") as f:
        raw = f.read()
    os.remove(out)
    return dc.backup_members(raw), len(raw)


def backup_check(run, pkg, debuggable):
    d = run.dev
    flags = d.sh("dumpsys package %s | grep -m1 pkgFlags" % pkg)
    bm = d.sh("bmgr backupnow %s" % pkg)
    members, size = backup_archive(run, pkg, "t.ab")
    leaks = dc.backup_leaks(members, pkg)
    problems = []
    if "ALLOW_BACKUP" in flags:
        problems.append("package flags contain ALLOW_BACKUP: " + flags.strip())
    if "not allowed" not in bm.lower() and "not eligible" not in bm.lower():
        problems.append("bmgr backupnow did not refuse: " + " ".join(bm.split())[:160])
    if leaks and not debuggable:
        problems.append("adb backup archive has app data: %s" % ", ".join(leaks[:5]))
    details = ["flags: " + flags.strip(), "bmgr backupnow: " + " ".join(bm.split())[:200], "adb backup (%d bytes) members: %s" % (size, members or "none")]
    if debuggable and members:
        details.append("note: Android archives a DEBUGGABLE package for adb backup even with allowBackup=false, so this twin is not the verdict (the release build is, D4r). Files in its archive: %s" % ", ".join(members[:8]))
        stores = [m for m in members if "no_backup" in m or ".enc" in m]
        details.append("files from the encrypted stores in the archive: %s" % (stores or "none"))
        if stores:
            problems.append("adb backup of the debuggable twin contains encrypted store files: %s" % stores[:3])
    return verdict("D4", "Backup: package not backup-eligible (bmgr refuses) and adb backup yields no user data", problems,
                   "ALLOW_BACKUP absent, bmgr refuses (Backup is not allowed), adb backup archive: %s" % ("empty" if not members else "%d public file(s), no user data" % len(members)), details)


def backup_control(run):
    d = run.dev
    allowed = None
    for p in ("com.android.messaging", "com.android.contacts", "com.android.calculator2", "com.android.gallery3d", "org.lineageos.recorder", "com.android.deskclock"):
        flags = d.sh("dumpsys package %s | grep -m1 pkgFlags" % p)
        if "ALLOW_BACKUP" in flags:
            allowed = (p, flags.strip())
            break
    audit_members, size = backup_archive(run, run.pkg, "c.ab") if run.pkg.endswith(".audit") else ([], 0)
    strict = dc.backup_leaks(audit_members, run.pkg, allowed_public=("/_manifest",))
    ok = allowed is not None and bool(strict)
    return Result("T-D4", "D4 can fail: a package with ALLOW_BACKUP is flagged, and a debuggable build's adb backup shows files under the strict rule", PASS if ok else FAIL,
                  "ALLOW_BACKUP package: %s; strict rule on the audit build's archive: %d file(s)" % (allowed and allowed[0], len(strict)), [allowed and allowed[1] or "", "archive: %s" % audit_members[:4]])


def screen_check(run, with_settings=True):
    d = run.dev
    rows, problems = [], []
    run.field("normal")
    if not d.awake():  # a sleeping screen captures black whatever the app does: that would be a PASS without evidence
        raise RuntimeError("the screen is off: no capture can show whether the keyboard window is protected")
    shot = d.screencap_raw()
    st = dc.capture_state(shot)
    rows.append("keyboard shown in a text field: screencap %s (non-black %.3f)" % (st[0], st[1]))
    if not dc.capture_blocked(st):
        problems.append("screenshot with the keyboard on screen shows content (non-black %.3f)" % st[1])
    # screen recording of the same screen
    rec = record_state(run)
    rows.append("keyboard shown: screenrecord %s" % rec[0])
    if rec[0] == "content":
        problems.append("screen recording with the keyboard on screen shows content")
    if with_settings:
        run.settings_home()
        st2 = dc.capture_state(d.screencap_raw())
        rows.append("settings screen: screencap %s (non-black %.3f)" % (st2[0], st2[1]))
        if not dc.capture_blocked(st2):
            problems.append("screenshot of the settings screen shows content")
    return verdict("D5", "Screen capture: screenshot and screen recording are refused or black with the keyboard and the settings screen on screen", problems,
                   "keyboard window: %s; recording: %s%s" % (st[0], rec[0], "; settings: %s" % st2[0] if with_settings else ""), rows)


def record_state(run):
    d = run.dev
    d.sh("rm -f /sdcard/audit-rec.mp4; screenrecord --time-limit 3 /sdcard/audit-rec.mp4", timeout=30)
    local = os.path.join(run.work, "audit-rec.mp4")
    d.adb("pull", "/sdcard/audit-rec.mp4", local)
    d.sh("rm -f /sdcard/audit-rec.mp4")
    if not os.path.exists(local) or os.path.getsize(local) < 1000:
        return ("refused", 0.0)
    out = subprocess.run(["ffmpeg", "-v", "quiet", "-i", local, "-vf", "signalstats,metadata=print:key=lavfi.signalstats.YAVG:file=-", "-f", "null", "-"], capture_output=True, text=True)
    vals = [float(x) for x in re.findall(r"YAVG=([\d.]+)", out.stdout)]
    os.remove(local)
    if not vals:
        return ("refused", 0.0)
    avg = sum(vals) / len(vals)
    return ("black" if avg < 20 else "content", avg)


def screen_control(run):
    d = run.dev
    run.field("normal", keyboard=False)
    st = dc.capture_state(d.screencap_raw())
    rec = record_state(run)
    ok = not dc.capture_blocked(st) and rec[0] == "content"
    return Result("T-D5", "D5 can fail: a plain screen without the keyboard (helper, white) is captured and recorded with content", PASS if ok else FAIL,
                  "screencap %s (non-black %.3f), screenrecord %s (mean luma %.1f)" % (st[0], st[1], rec[0], rec[1]))


# ------------------------------------------------------------------ warnings

def helper_log(run):
    return run.dev.adb("logcat", "-d", "-s", "AuditHelper:I").stdout.decode(errors="replace").splitlines()


def helper_mark(run):
    """A point in the helper's log that later reads count from: a line of its own (tag AuditHelper), found again by its text. A line COUNT is no mark: the main
    log buffer of the phone holds 256 KiB, the helper's accessibility service writes a line for every event of the screen, and the buffer wraps within one check
    (measured on the reference phone: 498 helper lines, 21 fewer a minute later), which moves a count past lines that are new. Raises when the line did not arrive."""
    token = "audit-mark-%d" % time.time_ns()
    run.dev.sh("log -t AuditHelper -p i %s" % token)
    for _ in range(10):
        if any(token in l for l in helper_log(run)):
            return token
        time.sleep(0.3)
    raise RuntimeError("the audit's mark line did not reach the helper's log")


def lines_since(lines, mark):
    """The lines of the helper's log after the line that holds `mark`. When the mark line itself is gone the buffer wrapped past it, and every line that is left
    is newer than it (the lines before it were written earlier and are gone first)."""
    for i in range(len(lines) - 1, -1, -1):
        if mark in lines[i]:
            return lines[i + 1:]
    return lines


def toasts_since(run, mark, needle):
    """Toast texts (the helper's accessibility service receives the toast events) logged after `mark` (helper_mark) that contain `needle`."""
    return [l for l in lines_since(helper_log(run), mark) if "class=android.widget.Toast" in l and needle in l]


def wait_service_connected(run, mark, timeout=15):
    """The helper's accessibility service has to be bound before the keyboard's toasts can be seen through it: waits for its own log line after `mark`
    (helper_mark, taken before the service was enabled), not for a fixed time. A service that does not connect raises (the check is a GAP)."""
    end = time.time() + timeout
    while time.time() < end:
        if any("a11y service connected" in l for l in lines_since(helper_log(run), mark)):
            return
        time.sleep(0.5)
    raise RuntimeError("the helper's accessibility service did not connect within %d s" % timeout)


STATUS_SCROLLS = 4  # a bound: the Status section is the last on the screen and has three lines (PrivacyScreen.kt), so one swipe of 800 px shows them


def privacy_status_texts(run, lines):
    """The texts on the Privacy screen at its Status section. `lines` are the status lines the caller needs (substrings).
    The "Status" heading stops near the bottom edge after the scroll and the lines under it can still be off screen, where a dump does not list
    them: scroll on until one of `lines` is shown, or the list ends / the tries are used up (the last dump is returned, so a missing line is
    a FAIL with the real screen as its evidence)."""
    d = run.dev
    run.settings_home()
    run.open_section("Privacy")
    time.sleep(1)
    run.scroll_to("Status", tries=6)
    texts = d.texts()
    for _ in range(STATUS_SCROLLS):
        if any(line in t for line in lines for t in texts):
            break
        d.scroll_down()
        time.sleep(0.9)  # let the list stop moving: a dump during a fling shows the rows of the previous position
        texts = d.texts()
    return texts


OVERLAY_TRIES = 8  # starts of the overlay window; Android marks about 30% of them trusted (measured), so eight in a row are about 1 in 15000
OVERLAY_POLLS = 6  # looks at `dumpsys input` (1 s apart) for the window of one start


def overlay_trust(dump):
    """"trusted", "untrusted" or "absent" for the helper's overlay window in `dumpsys input`. Android decides it when the window is created: a trusted
    overlay does not set the obscured flag of the touches under it, so the keyboard has nothing to warn about. Any trusted helper window counts as trusted."""
    found = re.findall(r"Sys2038:%s[^\n]*?trustedOverlay=(\w+)" % re.escape(HELPER), dump)
    if not found:
        return "absent"
    return "trusted" if "true" in found else "untrusted"


def add_untrusted_overlay(run):
    """Starts the helper with its overlay window until Android shows it as an untrusted one (the check taps under it); returns the number of starts
    it took, or None when no start gave one."""
    for start in range(1, OVERLAY_TRIES + 1):
        # no tap under the new window (normalize=False): since 2.0.10 an empty field shows the toolbar, so normalize_keyboard taps its arrow, that tap is a
        # covered touch, the keyboard warns for it, and its 10 s wait for the next warning then swallowed the taps of D7o (found 2026-12-04, 5 of 5 failed)
        run.field("normal", overlay=True, normalize=False)
        time.sleep(1)
        state = "absent"
        for _ in range(OVERLAY_POLLS):
            state = overlay_trust(run.dev.sh("dumpsys input"))
            if state != "absent":
                break
            time.sleep(1)
        if state == "untrusted":
            return start
    return None


def a11y_and_overlay(run):
    """UiAutomation (uiautomator dumps) cannot see toasts, so the helper's own accessibility service reports them; its events are the evidence."""
    d = run.dev
    out = []
    a11y_needle = strings_value(run.root, "privacy_a11y_warning").split(":")[0]  # "An accessibility service can read the screen and what you type"
    overlay_needle = strings_value(run.root, "privacy_overlay_warning")[:30]
    some_prefix = strings_value(run.root, "privacy_status_a11y_some").split("%")[0]
    none_line = strings_value(run.root, "privacy_status_a11y_none")

    d.sh("settings put secure enabled_accessibility_services ''; settings put secure accessibility_enabled 0")
    time.sleep(2)
    base_status = privacy_status_texts(run, (none_line, some_prefix))
    base_ok = any(none_line in t for t in base_status) and not any(some_prefix in t for t in base_status)
    out.append(Result("T-D7", "D7 can fail: with no accessibility service on the status line says none and does not list a service", PASS if base_ok else FAIL,
                      "status none line shown: %s; service line shown: %s" % (any(none_line in t for t in base_status), any(some_prefix in t for t in base_status))))
    # The keyboard forgets which services it warned about only at a start of input that finds none on. On the same install a run before left the helper
    # in that memory, and the Settings screens above start no input in a field, so without this start the next run saw no new service and no toast.
    run.field("normal")
    time.sleep(2)
    # enable the helper's reading service; the keyboard warns when input starts in a field
    mark_connect = helper_mark(run)
    d.sh("settings put secure enabled_accessibility_services %s/taen.audit.ReadService; settings put secure accessibility_enabled 1" % HELPER)
    wait_service_connected(run, mark_connect)
    time.sleep(1)
    mark = helper_mark(run)
    run.field("normal")
    time.sleep(5)
    seen = toasts_since(run, mark, a11y_needle)
    title = "Accessibility warning: a service that can read the screen triggers the toast once and the status line; no toast without the change"

    # control: a second start of input with the same service does not warn again (the warning is for a change of the set)
    proofs = dr.Proofs(run)
    mark2 = helper_mark(run)
    run.field("normal")
    time.sleep(5)
    again = toasts_since(run, mark2, a11y_needle)
    proofs.take("binding of the second field")  # the keyboard started its input in this second field and is still there after the read: no toast then means it did not warn
    status = privacy_status_texts(run, (none_line, some_prefix))
    status_some = [t for t in status if some_prefix in t]
    problems = dc.a11y_warning_problems(a11y_needle, seen, again, status_some)
    out.append(dc.bound_verdict("D7", title, problems, proofs.missing,
                                "toast: %s; no repeat on the second start; status: %r" % (seen[0].split("text=")[-1][:90] if seen else None, status_some[0][:80] if status_some else None),
                                ["toast: %s" % [l[-130:] for l in seen[:1]], "status: %s" % status_some[:1]] + proofs.lines))
    # what that service could read (information, a limitation the keyboard can only warn about)
    mark3 = helper_mark(run)
    run.field("normal")
    d.type_keys("en", "abc ")
    run.field("password")
    d.type_keys("en", "xyz ")
    ev = [l for l in lines_since(helper_log(run), mark3) if "a11y" in l and ("abc" in l or "xyz" in l or "\u2022" in l)]
    out.append(Result("D7i", "What an enabled reading service sees of typing (limitation, PRIVACY.md 'What a keyboard cannot protect against')", INFO,
                      "%d event line(s) with typed text from the helper's log" % len(ev), [l[-150:] for l in ev[:8]]))
    out += overlay_warning_checks(run, overlay_needle)
    d.sh("settings put secure enabled_accessibility_services ''; settings put secure accessibility_enabled 0")
    d.sh("am force-stop %s" % HELPER)
    return out


OVERLAY_TITLE = "Overlay warning: a tap on a keyboard covered by another window shows the warning, a tap without an overlay does not"


def overlay_warning_checks(run, overlay_needle):
    """D7o: first without an overlay (control), then with the helper's touch-through window over the keyboard. A warning without any overlay is a FAIL
    of its own row (D7o-c) even when no untrusted overlay could be had and D7o itself is a GAP. The control's "no toast" counts only with the keyboard bound
    to the control field from its start until after the read (Run.bound_proof); without it the row is a GAP unless a warning was seen (dc.bound_verdict)."""
    d = run.dev
    out = []
    proofs = dr.Proofs(run)
    d.sh("appops set %s SYSTEM_ALERT_WINDOW allow" % HELPER)
    run.field("normal")
    time.sleep(3)  # the first tap right after a uiautomator dump can be lost: wait, then tap three times
    mark4 = helper_mark(run)
    for _ in range(3):
        d.tap(900, 1660)
        time.sleep(1.5)
    time.sleep(3)
    none = toasts_since(run, mark4, overlay_needle)
    typed = [l for l in lines_since(helper_log(run), mark4) if "a11y type=16 " in l and "class=android.widget.EditText" in l]  # TYPE_VIEW_TEXT_CHANGED
    proofs.take("binding of the control field")
    mark_overlay = helper_mark(run)
    starts = add_untrusted_overlay(run)
    time.sleep(3)
    if starts is None:
        out.append(Result("D7o", OVERLAY_TITLE, GAP,
                          "not run: Android marked the helper's overlay window trusted (or showed none) in all %d starts; a touch under a trusted window carries no obscured flag, so there is nothing to warn about" % OVERLAY_TRIES,
                          ["control (no overlay): %s" % none[:1]] + proofs.lines + proofs.missing))
        problems = [dc.Leak("overlay warning without any overlay (control): %s" % none[:1])] if none else []
        # positive control: "no warning" says something only when the taps reached the keyboard (a key tap types into the helper's field)
        unread = [] if typed else ["no warning toast, but the three taps did not reach the keyboard (no text change in the helper's field), so the absence proves nothing"]
        out.append(dc.bound_verdict("D7o-c", "Overlay warning control: a tap on the keyboard with no overlay shows no warning", problems, proofs.missing + unread,
                                    "three taps on the keyboard with no overlay window typed %d change(s) into the field: no warning toast" % len(typed), proofs.lines))
    else:
        mark5 = helper_mark(run)
        for _ in range(3):
            d.tap(900, 1660)  # outside the overlay's corner
            time.sleep(1.5)
        time.sleep(3)
        seen2 = toasts_since(run, mark5, overlay_needle)
        added = any("overlay added" in l for l in lines_since(helper_log(run), mark_overlay))  # this run's overlay, not a line of an earlier session in the log
        problems = []
        if none:
            problems.append(dc.Leak("overlay warning without any overlay (control)"))
        if not added:
            problems.append("the helper's overlay window was not added (appop?)")
        if not seen2:
            problems.append(dc.Leak("no overlay warning toast after a tap on the covered keyboard"))
        # the control taps (no overlay) typed nothing: "no toast" does not show that the keyboard was tapped, only that the pass is not proven
        unread = [] if typed or problems else ["the three control taps without an overlay did not reach the keyboard (no text change in the helper's field), so the absence of a warning proves nothing"]
        out.append(dc.bound_verdict("D7o", OVERLAY_TITLE, problems, proofs.missing + unread,
                                    "overlay over a keyboard corner (300x150 px, an untrusted window, start %d): toast %r; without the overlay: no toast" % (starts, seen2[0].split("text=")[-1][:70] if seen2 else None),
                                    ["with overlay: %s" % [l[-120:] for l in seen2[:1]], "control (no overlay): %s" % none[:1]] + proofs.lines))
    return out


def clipboard_restart_check(run):
    """D6b: the last copy on the phone was made in a password field (D6). When the keyboard service starts again (process restart, boot), it must
    not take that clip into its history: at start there is no field context to tell. Found on 2026-11-12: ClipboardHistoryManager.onCreate
    calls fetchPrimaryClip(), which stores the clip that is on the system clipboard at that moment."""
    d = run.dev
    proofs, unread = dr.Proofs(run), []
    d.sh("am force-stop %s" % run.pkg)
    time.sleep(2)
    d.sh("ime set %s/helium314.keyboard.latin.LatinIME" % run.pkg)
    run.field("normal")
    time.sleep(3)
    entries = run.clipboard_entries()
    if not d.find("Close clipboard history", windows=True):  # positive control: an empty list is only evidence when the history is on screen
        unread.append("the clipboard history did not open after the service restart: %s" % "; ".join(d.texts(True)[:8]))
    run.close_clipboard()
    proofs.take("first field after the restart")  # the restarted service has started its input (its start-up read of the clip is behind it)
    # the system may report the old clip to the restarted service some seconds later: look again after a new input start and a pause
    run.field("normal")
    time.sleep(8)
    later = run.clipboard_entries()
    if not d.find("Close clipboard history", windows=True):
        unread.append("the clipboard history did not open in the second field: %s" % "; ".join(d.texts(True)[:8]))
    run.close_clipboard()
    proofs.take("second field")
    entries = entries + [t for t in later if t not in entries]
    stored = any(CANARIES["clip_password"] in t for t in entries)
    problems = [dc.Leak("the clip copied in a password field was stored in the history when the keyboard service restarted (entries: %s)" % entries)] if stored else []
    return dc.bound_verdict("D6b", "Clipboard at service start: a clip left on the system clipboard from a password field is not taken into the history", problems, proofs.missing + unread,
                            "the history after a service restart holds %s" % entries, ["entries: %s" % entries] + proofs.lines)


def history_of_copies(run):
    """D6e and D6f: the history in a new normal field, read whatever the proofs of the copies say. Returns (entries, shown, unread): a history that did not open
    is evidence that could not be read (a GAP, unless a copy that must not be kept is in the entries all the same)."""
    run.field("normal")
    entries = run.clipboard_entries()
    shown = bool(run.dev.find("Close clipboard history", windows=True))
    run.close_clipboard()
    return entries, shown, [] if shown else ["the clipboard history did not open: an empty list proves nothing"]


RACE_DELAYS_MS = (0, 150)  # the helper copies this long after its activity was created: before the keyboard has started its input in the field (it starts 0.3 to 0.6 s later)


def clipboard_race_check(run):
    """D6e: a copy that is made while a password field takes the focus, and so reaches the keyboard before it has started its input there, is not stored.
    Found on the reference phone: copied at once when the password field opened, the text was stored in the history (the keyboard still took the field
    before it for the field of the copy); copied 300 ms later it was not. The control: the same steps in a normal field are stored.
    Each copy passes only with the proof that the keyboard then started its input in the field the copy was made in (Run.bound_proof, its own mark): without
    it a password copy may be missing from the history because the keyboard never saw its field. The history is read whatever the proofs say: a password copy
    in it is a FAIL (the field before took it), a missing proof otherwise a GAP (dc.bound_verdict)."""
    password_canaries, control_canaries, proofs = [], [], dr.Proofs(run)
    for i, delay in enumerate(RACE_DELAYS_MS):
        control, secret = CANARIES["clip_race_ctl"] + str(i), CANARIES["clip_race_pw"] + str(i)
        for focus, text, kept in (("normal", control, control_canaries), ("password", secret, password_canaries)):
            proofs.take("field before %s" % text, lambda: run.field_attached("normal"))  # the field before is a plain one, with the keyboard started in it
            run.field(focus, copy=text, delay=delay)  # the helper copies `delay` ms after the field was created, timed on the phone; the binding is read after it
            time.sleep(delay / 1000.0 + 3.5)
            proofs.take("field of %s" % text)
            kept.append(text)
    entries, shown, unread = history_of_copies(run)
    problems = dc.clipboard_race_problems(entries, shown, password_canaries, control_canaries)
    return dc.bound_verdict("D6e", "Clipboard race: a copy that reaches the keyboard before it has started in the password field it was made in is not stored, the same copy in a normal field is",
                            problems, proofs.missing + unread, "copies %s ms after the field was created: %d in a normal field are in the history, %d in a password field are not" % (
                                "/".join(str(x) for x in RACE_DELAYS_MS), len(control_canaries), len(password_canaries)), ["entries: %s" % entries] + proofs.lines)


MOVE_ON_AFTER_S = 1.0  # a normal field opens this long after the first one: the keyboard has started in the first (0.3 to 0.6 s) and the 1.5 s wait is not over


def clipboard_move_on_check(run):
    """D6f: a copy that is made as a password field opens is not stored when the user moves on to a normal field before the wait of the keyboard is over
    (2.0.8: the keyboard compared the copy only with the field at the end of the wait, so the move to the plain field let it through).
    The control: the same steps with a normal field first are stored.
    Both fields carry marks (Run.field_command) and both starts stay in one shell command, so the phone times the move. Each copy counts only with the proof
    that the keyboard started its input in the first field before the second opened (the first field's own line in the helper's log, Run.started_before) and
    then in the second (Run.bound_proof); without them the row passes never: a password copy in the history is a FAIL, else it is a GAP (dc.bound_verdict)."""
    d = run.dev
    password_canaries, control_canaries, proofs = [], [], dr.Proofs(run)
    for i in range(2):
        control, secret = CANARIES["clip_move_ctl"] + str(i), CANARIES["clip_move_pw"] + str(i)
        for focus, text, kept in (("normal", control, control_canaries), ("password", secret, password_canaries)):
            proofs.take("field before %s" % text, lambda: run.field_attached("normal"))
            first_mark, first = run.field_command(focus, copy=text, delay=0, trace=True)
            second_mark, second = run.field_command("normal")
            d.sh("%s; sleep %s; %s" % (first, MOVE_ON_AFTER_S, second))
            time.sleep(4.5)
            run.await_field("normal", second_mark)
            proofs.take("first field of %s" % text, lambda: run.started_before(focus, first_mark, second_mark))
            proofs.take("second field after %s" % text)
            kept.append(text)
    entries, shown, unread = history_of_copies(run)
    problems = dc.clipboard_race_problems(entries, shown, password_canaries, control_canaries)
    return dc.bound_verdict("D6f", "Clipboard move-on: a copy made as a password field opens is not stored when a normal field opens within the wait, the same steps starting in a normal field are",
                            problems, proofs.missing + unread, "%d copies that began in a normal field are in the history, %d that began in a password field are not (a normal field opened %s s later)" % (
                                len(control_canaries), len(password_canaries), MOVE_ON_AFTER_S), ["entries: %s" % entries] + proofs.lines)


def clipboard_entry_pin(d, pkg):
    """(text node, pin button) of the pinned-canary entry in one dump of the open clipboard history; the button is the one inside the entry's own item."""
    nodes = [n for n in d.nodes(True) if n["pkg"].startswith(pkg)]
    entry = next((n for n in nodes if CANARIES["clip_pinned"] in n["text"] + " " + n["desc"]), None)
    return entry, (dc.entry_pin_node(nodes, entry) if entry else None)


def pinned_forever_setup(run):
    """D6p: retention Forever (the last choice of the setting) and one copied entry pinned with its pin button; the real wipe (D13b) must remove it."""
    d = run.dev
    run.settings_home()
    run.scroll_to("Preferences")
    d.tap_text("Preferences", exact=True)
    time.sleep(1.5)
    run.scroll_to("History retention time")
    d.tap_text("History retention time", exact=True)
    time.sleep(1.5)
    choices = [t for t in d.texts() if t not in ("History retention time", "Default", "Cancel")]
    d.tap_text("Forever", exact=True)
    time.sleep(1.5)
    shown = [t for t in d.texts() if t == "Forever"]
    run.field("normal", copy=CANARIES["clip_pinned"], delay=4000)
    time.sleep(6)
    run.field("normal")
    run.clipboard_entries()
    entry, pin = clipboard_entry_pin(d, run.pkg)
    if pin and pin["desc"] == "Pin":  # the pin button inside the item of the entry (the history is a grid: not the nearest one by height)
        d.tap(pin["cx"], pin["cy"])
        time.sleep(1.5)
    entry, pin = clipboard_entry_pin(d, run.pkg)
    pins = [pin] if pin else []
    pinned = bool(pin) and pin["desc"] == "Unpin"  # that same entry's own button says Unpin now
    run.close_clipboard()
    problems = []
    if choices[-1:] != ["Forever"]:
        problems.append("Forever is not the last retention choice: %s" % choices)
    if not shown:
        problems.append("the setting does not show Forever after choosing it")
    if not pinned:
        problems.append("the copied entry could not be pinned with its pin button (entry %s, pin buttons %d)" % (bool(entry), len(pins)))
    return verdict("D6p", "Clipboard: retention Forever and a pinned entry (set up for the real wipe, D13b)", problems,
                   "retention Forever chosen from %s; the copied entry is pinned (its button now says Unpin)" % choices, ["choices: %s" % choices])


def set_clipboard_secure_fields(run):
    """Turns "Clipboard keys in password fields" (Privacy, off by default) over once: the audit starts from a fresh install, so the first call turns it on, the next off."""
    d = run.dev
    run.settings_home()
    run.open_section("Privacy")
    time.sleep(1)
    run.scroll_to("Clipboard keys in password fields")
    d.tap_text("Clipboard keys in password fields", exact=True)
    time.sleep(1)
    d.key("KEYCODE_BACK")
    time.sleep(1)


PASSWORD_FOCUSES = ("password", "numberpassword", "visiblepassword", "webpassword")  # the four password variations of PrivacyPolicy (the helper has a field for each)


def key_in(nodes, pkg, desc):
    """The key (an ImageButton) of the keyboard window (package `pkg`), not of the helper, whose description is `desc`, in one dump of the screen, or None. The Paste chip
    of a fresh copy is a TextView with the same description (2.0.4: also in a password field): it is no key of the strip, so it does not count."""
    return next((n for n in nodes if n["pkg"].startswith(pkg) and n["class"] == "ImageButton" and n["desc"] == desc), None)


def keyboard_key(run, desc):
    return key_in(run.dev.nodes(True), run.pkg, desc)


def toolbar_keys_in(nodes, pkg):
    """The keys that only the toolbar has (TOOLBAR_ONLY_KEYS) in one dump of the screen."""
    shown = {n["desc"] or n["text"] for n in nodes if n["pkg"].startswith(pkg)}
    return [k for k in dc.TOOLBAR_ONLY_KEYS if k in shown]


def toolbar_keys_shown(run):
    """The keys that only the toolbar has (TOOLBAR_ONLY_KEYS) that are on the screen now."""
    return toolbar_keys_in(run.dev.nodes(True), run.pkg)


def strip_in(nodes, pkg):
    """Every text or description of the keyboard window (not the helper's) in one dump of the screen."""
    return [x["text"] or x["desc"] for x in nodes if x["pkg"].startswith(pkg) and (x["text"] or x["desc"])]


def expand_state(run, focus, setting="", normalize=True, proofs=None):
    """The toolbar of a field: the toolbar-only keys on the screen when the field has started, whether it has an expand key ("More keys", in a password field the
    incognito sign), and the toolbar-only keys after one tap on it. A password field starts right after a normal field that left its toolbar open: the policy has
    to close it, so the password field is not normalized (that would tap the arrow and close it for the policy). Both readings record their binding proof in
    `proofs` (D6c's collector; a new one when none is given)."""
    proofs = dr.Proofs(run) if proofs is None else proofs
    where = "binding, %s field with clipboard keys %s" % (focus, setting)
    run.field("normal")
    run.toolbar_open()
    run.field(focus, normalize=normalize)
    nodes, _ = proofs.nodes(where + ", when it started")  # one dump, with the keyboard bound to this field: the start keys and the expand key are of the same moment
    start = toolbar_keys_in(nodes, run.pkg)
    expand = key_in(nodes, run.pkg, "More keys")
    if expand:
        run.dev.tap(expand["cx"], expand["cy"])
        time.sleep(1.2)
    nodes, proof = proofs.nodes(where + ", after the tap on its expand key")  # still bound to this field after the tap, and its strip drawn in that dump
    return {"setting": setting, "focus": focus, "start": start, "expand_found": bool(expand), "after": toolbar_keys_in(nodes, run.pkg),
            "after_up": dc.strip_is_up(strip_in(nodes, run.pkg)), "proof": proof}


def set_pinned_copy_key(run, pinned):
    """Pins the Copy key to the strip (Toolbar > Select pinned toolbar keys: its switch, OK) or puts the pinned keys back to the default (the dialog's Default
    button). In a password field with "Clipboard keys in password fields" on the pinned keys are the only keys the strip has besides paste, select all and clear all
    of a number field: a pinned Copy key is the keyboard's own way to copy there, since the toolbar (and so its Clipboard view) never opens."""
    d = run.dev
    run.settings_home()
    run.open_section("Toolbar")
    time.sleep(1)
    run.scroll_to("Select pinned toolbar keys", exact=False)
    d.tap_text("Select pinned toolbar keys")
    time.sleep(1.5)
    if not pinned:
        d.tap_text("Default", exact=True)
        time.sleep(1.5)
        return
    for _ in range(6):  # the dialog lists every toolbar key; Copy is near the end
        nodes = d.nodes()
        row = next((n for n in nodes if n["class"] == "TextView" and n["text"] == "Copy" and 700 < n["cy"] < 1650), None)
        if row:
            break
        d.sh("input swipe 540 1500 540 1000 300")
        time.sleep(0.9)
    else:
        raise RuntimeError("the Copy key is not in the pinned toolbar keys dialog: %s" % d.texts()[:12])
    switch = next((n for n in nodes if n["clickable"] and n["bounds"][0] >= 780 and n["bounds"][1] <= row["cy"] <= n["bounds"][3]), None)
    if not switch:
        raise RuntimeError("no switch in the row of the Copy key")
    d.tap(switch["cx"], switch["cy"])
    time.sleep(0.8)
    d.tap_text("OK", exact=True)
    time.sleep(1.5)


def keyboard_view(run, proofs=None, label="binding"):
    """From one dump of the screen taken while the keyboard is bound to the field opened last (Proofs.nodes): the text of the clipboard suggestion on the strip
    (None when none is shown), every text of the keyboard window and the binding proof (None without it; the reason is in `proofs`)."""
    nodes, proof = (dr.Proofs(run) if proofs is None else proofs).nodes(label)
    chip = next((x for x in nodes if x["id"] == "clipboard_suggestion_text"), None)
    return (chip["text"] if chip else None), strip_in(nodes, run.pkg), proof


def copy_from_password_field(run, text):
    """Types `text` in a password field and taps the Copy key on its strip (the key pinned by set_pinned_copy_key; with no selection it copies the whole field text).
    Returns (the key was there, the text of the system clip, its sensitive flag) read as another app reads them. The read opens the next normal field (the first
    field after the copy) and leaves it in front."""
    d = run.dev
    run.field("password")
    d.type_keys("en", text)
    copy = keyboard_key(run, "Copy")
    if copy:
        d.tap(copy["cx"], copy["cy"])
        time.sleep(1)
    copied, sensitive = run.read_system_clip_flag()
    return bool(copy), copied, sensitive


def secure_clipboard_check(run):
    """D6c: the setting "Clipboard keys in password fields" and the toolbar rule of 2.0.10 (PrivacyPolicy.Decision.toolbar). Off (the default): a number password
    field has no paste key on its strip, a plain number field has it (control). On: the number password field has paste, select all and clear all. In both states no
    password variation (text, visible, web, number) shows toolbar keys when the field starts after a field that left the toolbar open, and its expand key opens
    nothing; the plain field's expand key opens the toolbar (control). With the setting on and a Copy key pinned, a copy made in a password field reaches the system
    clipboard flagged sensitive and never enters the history (the earlier normal copy of D6 is still there: positive control). Setting and pin are put back.
    Every screen reading records its binding proof; a key or toolbar seen in a reading without one still FAILs (dc.bound_verdict)."""
    d = run.dev
    proofs = dr.Proofs(run)

    def keys_of(focus, setting):
        """The strip keys of the field in one dump taken with the keyboard bound to it, and whether its strip was drawn then."""
        run.field(focus)
        nodes, _ = proofs.nodes("binding, %s field with the setting %s" % (focus, setting))
        return {k: bool(key_in(nodes, run.pkg, k)) for k in dc.NUMBER_PASSWORD_KEYS}, dc.strip_is_up(strip_in(nodes, run.pkg))

    control = keys_of("number", "off")[0]["Paste"]
    off_keys, off_up = keys_of("numberpassword", "off")
    off_has = off_keys["Paste"]
    control_toolbar = expand_state(run, "normal", "off", proofs=proofs)
    toolbars = [expand_state(run, f, "off", normalize=False, proofs=proofs) for f in PASSWORD_FOCUSES]
    set_clipboard_secure_fields(run)
    try:
        on_keys = keys_of("numberpassword", "on")[0]
        toolbars += [expand_state(run, f, "on", normalize=False, proofs=proofs) for f in PASSWORD_FOCUSES]
        try:
            set_pinned_copy_key(run, True)
            shown, copied, sensitive = copy_from_password_field(run, CANARIES["clip_secure"])
        finally:
            set_pinned_copy_key(run, False)
        run.field("normal")
        history = run.clipboard_entries()
        kept_control = bool(d.find("Close clipboard history", windows=True)) and any(CANARIES["clip_normal"] in t for t in history)
        run.close_clipboard()
    finally:
        set_clipboard_secure_fields(run)
    problems = dc.secure_clipboard_problems(control, off_has, off_up, on_keys, toolbars, control_toolbar, shown, copied, sensitive, history, CANARIES["clip_secure"], kept_control,
                                            never_kept=(CANARIES["clip_password"], CANARIES["clip_sensitive"]))
    return dc.bound_verdict("D6c", "Clipboard keys in password fields: off by default, on gives a number password field paste, select all and clear all; no password field shows the toolbar; a copy from a password field is flagged sensitive and never kept",
                            problems, proofs.missing,
                            "paste key: plain number field %s, number password off %s; on: %s; toolbar keys in %d password field starts (4 variations, setting off and on) and after their expand key: none, the plain field's expand key opens them (%s); the pinned-Copy copy is sensitive %s and not in the history %s" % (
                                control, off_has, on_keys, len(toolbars), control_toolbar["after"], sensitive, history),
                            ["history: %s" % history, "copied: %r" % copied, "toolbars: %s" % [{k: v for k, v in t.items() if k != "proof"} for t in toolbars]] + proofs.lines)


def set_suggest_clipboard(run):
    """Turns "Suggest clipboard content" (Text correction, off by default) over once: the first call turns it on, the next off."""
    d = run.dev
    run.settings_home()
    run.open_section("Text correction")
    time.sleep(1)
    run.scroll_to("Suggest clipboard content")
    d.tap_text("Suggest clipboard content", exact=True)
    time.sleep(1)
    d.key("KEYCODE_BACK")
    time.sleep(1)


def secure_suggestion_check(run):
    """D6d: with "Suggest clipboard content" and "Clipboard keys in password fields" on, a normal copy is offered as a clipboard suggestion in the next normal field
    (control), and a copy made in a password field with the Copy key pinned to its strip (the keyboard's own copy, flagged sensitive; see set_pinned_copy_key) is not
    offered there, neither as text nor as stars. The next field is the one that reads the system clip right after the copy; the field opened after it is looked at
    too. Each look is one dump taken with the keyboard bound to that field (keyboard_view); a chip or the copy seen in a look without the proof still FAILs, a
    look without it is otherwise a GAP (dc.bound_verdict). Both settings and the pin are put back."""
    proofs = dr.Proofs(run)
    set_suggest_clipboard(run)
    set_clipboard_secure_fields(run)
    try:
        run.field("normal", copy=CANARIES["clip_suggest"], delay=500)
        time.sleep(1.5)
        run.field("normal")
        control_chip = keyboard_view(run, proofs, "binding of the control field")[0]
        try:
            set_pinned_copy_key(run, True)
            shown, copied, sensitive = copy_from_password_field(run, CANARIES["clip_secure_suggest"])
            chip_next, strip_next, _ = keyboard_view(run, proofs, "binding of the next field")  # the field the read opened, before any other field opens
        finally:
            set_pinned_copy_key(run, False)
        run.field("normal")
        chip_after, strip_after, _ = keyboard_view(run, proofs, "binding of the field after it")
    finally:
        set_clipboard_secure_fields(run)
        set_suggest_clipboard(run)
    problems = dc.secure_suggestion_problems(control_chip, copied, sensitive, chip_next, strip_next, chip_after, strip_after, CANARIES["clip_secure_suggest"], CANARIES["clip_suggest"])
    return dc.bound_verdict("D6d", "Clipboard suggestion: a copy made in a password field (flagged sensitive) is never offered in the next field; a normal copy is (control)", problems, proofs.missing,
                            "normal copy offered as %r; the password copy (sensitive %s) is offered as %r in the next field and %r in the one after it" % (control_chip, sensitive, chip_next, chip_after),
                            ["strip of the next field after the password copy: %s" % strip_next, "strip of the field after it: %s" % strip_after, "copied: %r" % copied,
                             "pinned Copy key on the password field's strip: %s" % shown] + proofs.lines)


def language_key_check(run):
    """D15: a new install has English and Bulgarian enabled and a language key on the main layout; one tap switches
    EN -> BG (phonetic) and the next tap back. Evidence: the character a letter key types after each tap."""
    d = run.dev
    items = run.check_default_languages()
    run.field("normal")
    x = 324  # centre of the "Switch language" key in the bottom row (left of the space bar); measured from the key's accessibility node (bounds 270-379) on the reference phone
    key = {"desc": "Switch language (fixed position, behaviour checked below)", "bounds": (270, 1822, 379, 1822)}

    time.sleep(3.0)  # let the uiautomator connection of the last dump go: the first taps after a dump can be lost
    for phase in range(4):  # 3 letter taps, then one tap on the language key; no dump in between (it can swallow the next tap)
        for _ in range(2):  # the first switch to Bulgarian on a new install loads the dictionary: taps are lost for several seconds, hence the long wait below
            d.tap(54, 1335)  # first letter key of the top row: q in English, я in Bulgarian phonetic
            time.sleep(1.8)
        if phase < 3:
            d.tap(x, 1822)
            time.sleep(14.0)
    text = run.field_text() or ""
    import itertools
    seq = [k for k, _ in itertools.groupby(text)]  # runs of the same letter, in order
    problems = []
    if len(seq) != 4 or set(seq) != {"q", "я"} or any(a == b for a, b in zip(seq, seq[1:])):
        problems.append("one tap per switch did not alternate English q and Bulgarian я over four phases: runs %s of %r" % (seq, text))
    return verdict("D15", "Language key: shown by default with English and Bulgarian enabled; one tap switches EN <-> BG (phonetic) and back", problems,
                   "picker has %s; one tap on the key at x=%d between four phases; the top-left letter key typed the runs %s" % (", ".join(i.replace("\n", " ") for i in items if "Taen" in i), x, "".join(seq)),
                   ["key: %s" % key["desc"], "typed text: %r" % text])


# ------------------------------------------------------------------ planted plaintext (D3 can fail)

def data_control(run):
    d = run.dev
    try:
        d.sh("run-as %s sh -c 'echo %s > files/audit-plant.txt'" % (run.pkg, CANARIES["latin"]))
        hits, problems, rows, _ = data_scan(run, "plant", expect_stores=False)
    finally:
        d.sh("run-as %s rm -f files/audit-plant.txt" % run.pkg)
    try:
        d.sh("mkdir -p /sdcard/Android/data/%s/files; echo x > /sdcard/Android/data/%s/files/audit-plant.txt" % (run.pkg, run.pkg))
        ext = run.scan.scan_external(run.dev.serial, run.pkg)
    finally:
        d.sh("rm -rf /sdcard/Android/data/%s" % run.pkg)
    ok = hits.get("latin", 0) >= 1 and any("external file present" in e for e in ext)
    return Result("T-D3", "D3 can fail: a planted plaintext canary in the app's files and a planted external file are both found", PASS if ok else FAIL,
                  "planted canary hits: %d; external listing: %s" % (hits.get("latin", 0), ext[:1]))


def permissions_control(run):
    req, granted = permissions_check(run, HELPER)
    r = sc.check_permissions(granted + [p for p in req if p.startswith("android.permission.")], HELPER)
    return Result("T-D8", "D8 can fail: the helper (which asks for SYSTEM_ALERT_WINDOW) does not equal the permission allowlist", PASS if r.status == FAIL else FAIL, r.summary)
