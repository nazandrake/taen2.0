"""Detectors of the device checks as functions of plain data (so selftest.py can feed them planted data) and the canaries of the session."""
import io
import re
import tarfile
import zlib

from model import GAP, Result, verdict

# What the scripted session types, copies or sets. Chosen so that no word list, log line or system text contains them by accident.
CANARIES = {
    "latin": "qzxjvkw",              # typed on the English layout in a normal field, twice (learned)
    "latin_password": "wvkxjzq",     # typed in a password field (never learned)
    "cyrillic": "жщцъюьч",           # typed on the Bulgarian layout (learned)
    "emoji_search": "kjvqzxw",       # typed in the emoji search
    "clip_normal": "clipqzxcanary",  # copied by the helper in a normal field (kept in the history)
    "clip_sensitive": "sensqzxcanary",  # copied with the sensitive flag (never kept)
    "clip_password": "pwqzxcanary",  # copied while a password field has focus (never kept)
    "clip_race_pw": "qzracesecretx",  # copied by the helper the moment its password field opens, before the keyboard has started there (D6e: never kept)
    "clip_race_ctl": "qzracectlx",  # the same in a normal field (D6e: kept, the control)
    "clip_move_pw": "qzmovesecretx",  # copied by the helper as its password field opens; a normal field opens 1 s later (D6f: never kept)
    "clip_move_ctl": "qzmovectlx",  # the same with a normal field first (D6f: kept, the control)
    "clip_secure": "zqsecurecopyx",  # typed in a password field and copied with the keyboard's own keys while "Clipboard keys in password fields" is on (D6c; never kept, flagged sensitive)
    "clip_pinned": "pinqzxcanary",   # copied in a normal field, pinned, retention Forever (kept until the wipe, D6p and D13b)
    "clip_suggest": "suggqzxcanary",  # copied by the helper in a normal field with "Suggest clipboard content" on (D6d: offered in the next field, the control)
    "clip_secure_suggest": "zqsensuggestx",  # typed in a password field and copied with the keyboard's copy key (D6d: never offered as a suggestion)
    "trigger_word": "zqtrigwordqx9871",
    "passphrase": "zqpassphraseqz",
    "profile": "TaenCanaryProfile7q",  # 1.1.0: the name of a saved settings profile (one value of the encrypted preferences; never in plain text, in the export or after a wipe)
}


def encodings(text):
    """The byte forms a canary can take in a file: UTF-8, UTF-16 LE and BE, Windows-1251 (Cyrillic) and, for logs, the escaped form."""
    forms = {text.encode("utf-8"), text.encode("utf-16-le"), text.encode("utf-16-be")}
    try:
        forms.add(text.encode("cp1251"))
    except UnicodeEncodeError:
        pass
    return forms


def scan_bytes(data, canaries):
    """{name: count} over every encoding."""
    return {name: sum(data.count(f) for f in encodings(text)) for name, text in canaries.items()}


def scan_log(text, canaries, skip_tags=("AuditHelper", "AUDIT-CONTROL")):
    """Hits of the canaries in a logcat dump; lines with the helper's own tag are not counted (it logs what it reads on purpose).
    Returns (hits {name: [line]}, number of lines scanned)."""
    hits = {}
    scanned = 0
    for line in text.splitlines():
        if any(" %s:" % t in line or "/%s(" % t in line or " %s " % t in line for t in skip_tags):
            continue
        scanned += 1
        for name, canary in canaries.items():
            if canary in line:
                hits.setdefault(name, []).append(line[:200])
    return hits, scanned


# ---------------------------------------------------------------- network

def gids_of(status_text):
    m = re.search(r"^Groups:\s*(.*)$", status_text, re.M)
    return {int(x) for x in m.group(1).split()} if m else None


INET_GID = 3003  # AID_INET: the group that lets a process open sockets


def check_no_inet_group(status_text):
    """Problems of a process: it can open sockets when it holds AID_INET (3003)."""
    g = gids_of(status_text)
    if g is None:
        return ["no Groups line in /proc status (cannot verify)"]
    return ["process holds the inet group 3003 (can open sockets), groups %s" % sorted(g)] if INET_GID in g else []


def socket_rows_for_uid(proc_net_text, uid):
    """Rows of /proc/net/tcp, tcp6, udp, udp6 owned by a uid."""
    rows = []
    for line in proc_net_text.splitlines():
        parts = line.split()
        if len(parts) > 8 and parts[0].endswith(":") and parts[7].isdigit() and int(parts[7]) == uid:
            rows.append(line.strip())
    return rows


# ---------------------------------------------------------------- screen capture

def capture_state(shot, min_rows=200, luma_black=12):
    """('refused'|'black'|'content', fraction of non-black pixels). shot is (w, h, rgba) or None when screencap refused."""
    if shot is None:
        return "refused", 0.0
    w, h, rgba = shot
    step = max(1, (w * h) // 20000)
    lit = total = 0
    for i in range(0, w * h, step):
        r, g, b = rgba[i * 4], rgba[i * 4 + 1], rgba[i * 4 + 2]
        total += 1
        if (r + g + b) // 3 > luma_black:
            lit += 1
    frac = lit / total if total else 0.0
    return ("black" if frac < 0.01 else "content"), frac


def capture_blocked(state):
    return state[0] in ("refused", "black")


# ---------------------------------------------------------------- backup archive (adb backup)

def backup_members(ab_bytes):
    """Names of the files in an adb backup archive (header, then a zlib stream of a tar); [] for a header-only file."""
    parts = ab_bytes.split(b"\n", 4)
    if len(parts) < 5 or parts[0] != b"ANDROID BACKUP":
        raise ValueError("not an adb backup file")
    if parts[3] != b"none":
        raise ValueError("encrypted backup")
    body = parts[4]
    if not body:
        return []
    tar = zlib.decompress(body)
    if not tar.strip(b"\0"):
        return []
    with tarfile.open(fileobj=io.BytesIO(tar)) as t:
        return [m.name for m in t if m.isfile()]


def backup_leaks(members, package, allowed_public=("/f/dicts/", "/f/profileInstalled", "/_manifest")):
    """Members that are neither the manifest nor public dictionary data (a debuggable build is backed up by adb whatever allowBackup says)."""
    return [m for m in members if not any(a in m for a in allowed_public)]


# ---------------------------------------------------------------- warnings (toasts, status lines)

def warning_present(texts, needles):
    return [t for t in texts if any(n.lower() in t.lower() for n in needles)]


# ---------------------------------------------------------------- clipboard history (pin buttons)

PIN_DESCRIPTIONS = ("Pin", "Unpin")


def _inside(outer, x, y):
    return outer[0] <= x <= outer[2] and outer[1] <= y <= outer[3]


def entry_pin_node(nodes, entry):
    """The pin button of the history entry whose text node is `entry`. The history is a grid of several columns, so the button is not the nearest one by
    height: it is the one inside the entry's own item, the smallest node that holds the entry text and exactly one pin button. None when there is no such item."""
    pins = [n for n in nodes if n["desc"] in PIN_DESCRIPTIONS]
    best = None
    for item in nodes:
        b = item["bounds"]
        if item == entry or item in pins or not (b[0] <= entry["bounds"][0] and b[1] <= entry["bounds"][1] and entry["bounds"][2] <= b[2] and entry["bounds"][3] <= b[3]):
            continue
        inside = [p for p in pins if _inside(b, p["cx"], p["cy"])]
        area = (b[2] - b[0]) * (b[3] - b[1])
        if len(inside) == 1 and (best is None or area < best[0]):
            best = (area, inside[0])
    return best[1] if best else None


def _keyboard_section(dump):
    """The text of Taen's own "Input method service state for <KEYBOARD_SERVICE>@..." section: after its header, up to the next line that starts at column 0
    (the next section or any later block; the lines of a section are indented) or the end of the dump. Sections of other services are skipped. None when
    Taen has none. Every field of ime_input_state is read from this text only."""
    for header in re.finditer(r"^Input method service state for ([\w.$]+)@", dump, re.M):
        if header.group(1) != KEYBOARD_SERVICE:
            continue
        rest = dump[header.end():]
        end = re.compile(r"^\S", re.M).search(rest, rest.find("\n") + 1)  # skip the rest of the header line (its hash)
        return header.group(1) + "@" + (rest[:end.start()] if end else rest)
    return None


def ime_input_state(dump):
    """What the keyboard service says about its own input in `dumpsys input_method` (the section "Input method service state for <service>"):
    {"service", "started", "view_started", "visible", "input_type", "package", "private", "pid"} of the field it started input in last, or None when the dump
    has no such section. Read from the keyboard side, not from the system's record of the focused client: the system knows the client before the keyboard
    has started its input there. "private" is the field's privateImeOptions (None when it has none)."""
    text = _keyboard_section(dump)
    if text is None:
        return None
    service = re.match(r"\s*([\w.$]+)@", text)
    started = re.search(r"mInputStarted=(true|false) mInputViewStarted=(true|false)", text)
    visible = re.search(r"mDecorViewVisible=(true|false)", text)
    binding = re.search(r"mInputBinding=InputBinding\{[^}]*?/ uid (\d+) / pid (\d+)\}", text)
    info = re.search(r"mInputEditorInfo:\n((?:    .*\n)+)", text)
    if not (started and info):
        return None
    block = info.group(1)
    input_type = re.search(r"inputType=(0x[0-9a-fA-F]+)", block)
    package = re.search(r"packageName=(\S+)", block)
    private = re.search(r"privateImeOptions=(\S+)", block)
    return {"service": service.group(1) if service else None, "started": started.group(1) == "true", "view_started": started.group(2) == "true",
            "visible": bool(visible) and visible.group(1) == "true", "input_type": int(input_type.group(1), 16) if input_type else None,
            "package": package.group(1) if package else None, "private": private.group(1) if private and private.group(1) != "null" else None,
            "pid": int(binding.group(2)) if binding else None}


FIELD_MARK = "taen.audit.field="  # the helper sets privateImeOptions to this + the mark the audit passes (--es nonce) on the field it opens (FieldActivity)
KEYBOARD_SERVICE = "helium314.keyboard.latin.LatinIME"  # the class of Taen's keyboard service (audit and release builds alike)


def binding_proof(state, package, mark):
    """The one rule for "the keyboard is bound to THIS field": in the keyboard service's own state (ime_input_state) Taen's keyboard has started its input and
    its input view in a field of `package` whose privateImeOptions carry `mark`, and its window is shown. The audit makes a new mark for every field it opens, so
    the state left by the field before (its keyboard can stay on the screen when a new field does not start the keyboard) never matches. Returns the proof as
    one line, or None."""
    if not (state and mark and state["service"] == KEYBOARD_SERVICE and state["started"] and state["view_started"] and state["visible"]
            and state["package"] == package and state["private"] == FIELD_MARK + mark):
        return None
    return "keyboard input and view started in %s field %s (inputType 0x%x), window shown" % (package, mark, state["input_type"] or 0)


class Leak(str):
    """A problem that is leak evidence: a canary, chip, key, toolbar or warning seen in what was read that breaks a privacy rule. bound_verdict FAILs on it
    whatever binding proof is missing (the keyboard of the field before taking a password copy is the race D6e exists to catch). Every other problem (a missing
    control, a strip that was not drawn) can be explained by a missing proof."""


def bound_verdict(ident, title, problems, missing, ok_summary, details=()):
    """The one order of a check whose readings need the binding proof (D6, D6b-D6f, D7, D7o): every reading is taken and every proof collected (device_run.Proofs),
    then: any leak evidence (Leak) is a FAIL; else a missing proof, or evidence that could not be read at all (`missing`), is a GAP; else any other problem is a
    FAIL; else PASS. A missing proof can turn a PASS (or an unproven control) into a GAP, never leak evidence."""
    if any(isinstance(p, Leak) for p in problems) or not missing:
        return verdict(ident, title, problems, ok_summary, list(details) + ["not proven: " + m for m in missing])
    return Result(ident, title, GAP, "not proven (%d): %s" % (len(missing), "; ".join(m[:240] for m in missing[:2]) + (" ..." if len(missing) > 2 else "")),
                  list(missing) + ["unproven problem: " + p for p in problems] + list(details))


FIELD_OPENED = re.compile(r"AuditHelper: field opened (\S+)\s*$")  # the helper's line when a marked field's activity is created (FieldActivity)
KEYBOARD_CALL = re.compile(r"AuditHelper: keyboard call (\w+) in field (\S+) by (\S+)\s*$")  # the keyboard's first call into a traced field's connection


def input_start_proof(lines, mark, ime, next_mark):
    """D6f's first field: the keyboard started its input in the field with `mark` before the field with `next_mark` opened. `lines` are the helper's log; the
    proof is the traced field's own line (FieldActivity.KeyboardTrace: only the input method reads through a field's connection, and only through the one of the
    field it started in) carrying this field's mark and the input method `ime`, above the next field's "field opened" line. A mark is new for every field, so a
    line of an earlier field never matches; a call logged after the next field opened is no proof that it came within the window. Returns the proof line, or None."""
    opened = [i for i, line in enumerate(lines) if FIELD_OPENED.search(line) and FIELD_OPENED.search(line).group(1) == next_mark]
    if not opened:  # the next field's line is not in the log: no order can be read
        return None
    for line in lines[:opened[0]]:
        call = KEYBOARD_CALL.search(line)
        if call and call.group(2) == mark and call.group(3) == ime:
            return "keyboard %s started its input in the field %s (its first call, %s) before the field %s opened" % (ime, mark, call.group(1), next_mark)
    return None


def clipboard_race_problems(history, history_shown, password_canaries, control_canaries):
    """D6e: copies that land before the keyboard has started its input in the field they were made in. The history was on screen (history_shown), holds every
    control copy (made in a normal field at the same moments: the positive control) and none of the copies made in a password field."""
    problems = []
    if not history_shown:
        problems.append("the history was not on screen: an empty list proves nothing")
    for c in control_canaries:
        if not any(c in t for t in history):
            problems.append("the control copy %s (normal field) is not in the history: the check has no positive control" % c)
    for c in password_canaries:
        if any(c in t for t in history):
            problems.append(Leak("a copy made as a password field opened (before the keyboard started there, or with a normal field opened within the wait after it) is in the history: %s" % c))
    return problems


STRIP_UP_KEY = "More keys"  # the expand key: on the strip of every field the keyboard shows in (a normal field and the four password variations alike, measured on 2.0.10)


def strip_is_up(strip):
    """The keyboard's strip, with the expand key, is in the list of the keyboard window's texts of the reading. Which field the keyboard is bound to it cannot tell
    (binding_proof does); it adds that the strip was drawn in that dump, so a missing chip or key was not just a strip that was not drawn yet."""
    return STRIP_UP_KEY in strip


NUMBER_PASSWORD_KEYS = ("Paste", "Select all", "Clear all text")  # the strip keys of a number password field with "Clipboard keys in password fields" on
TOOLBAR_ONLY_KEYS = ("Clipboard", "Emoji", "Undo", "One-handed mode", "Settings")  # keys of the toolbar that no password field has, whatever the setting says


def secure_clipboard_problems(control_has_paste, off_has_paste, off_strip_up, on_keys, toolbars, control_toolbar, pinned_copy_shown, copied, sensitive, history, canary, kept_control,
                              never_kept=()):
    """D6c: the setting "Clipboard keys in password fields" and the toolbar rule of 2.0.10. The plain number field has the paste key on its strip (control), a number
    password field has it only with the setting on and then paste, select all and clear all (on_keys: key -> shown). No password variation has toolbar keys when the field
    starts (after a field that left the toolbar open) or after a tap on the expand key; the plain field's expand key opens them (control_toolbar). `toolbars` are
    {"setting", "focus", "start", "expand_found", "after"} with the toolbar-only keys shown at the two moments. A copy made in a password field with the Copy key the user
    pinned (the only copy key a password field can have) reaches the system clipboard flagged sensitive, and the history holds neither that text nor anything it did not
    hold before (the earlier normal copy is still there: the history was on screen)."""
    problems = []
    if not control_has_paste:
        problems.append("no paste key on the strip of a plain number field: the check has no positive control")
    if off_has_paste:
        problems.append(Leak("a number password field has the paste key with the setting off"))
    if not off_strip_up:
        problems.append("the keyboard's strip was not on the screen in the number password field with the setting off: a missing paste key proves nothing")
    for key in NUMBER_PASSWORD_KEYS:
        if not on_keys.get(key):
            problems.append("a number password field has no %r key with the setting on" % key)
    if not control_toolbar.get("expand_found") or not control_toolbar.get("after"):
        problems.append("the expand key of a plain field did not open the toolbar (%s): the check has no positive control" % control_toolbar)
    if not toolbars:
        problems.append("no password field was looked at for the toolbar")
    for t in toolbars:
        where = "a %s field, clipboard keys %s" % (t["focus"], t["setting"])
        if not t["expand_found"]:  # every password variation shows the expand key; without it the empty readings below come from a screen without the keyboard
            problems.append("the keyboard's strip was not on the screen in %s when the field started (no expand key): the readings prove nothing" % where)
        if not t.get("after_up"):
            problems.append("the keyboard was not on the screen in %s after the tap on its expand key: the reading proves nothing" % where)
        if t["start"]:
            problems.append(Leak("toolbar keys %s shown in %s when the field started" % (t["start"], where)))
        if t["after"]:
            problems.append(Leak("toolbar keys %s shown in %s after a tap on its expand key" % (t["after"], where)))
    if not pinned_copy_shown:
        problems.append("the pinned Copy key is not on the strip of the password field with the setting on: the copy could not be made")
    if copied != canary:
        problems.append("the copy key did not put the password field's text on the clipboard (got %r)" % copied)
    if sensitive is not True:
        problems.append((Leak if copied == canary else str)("the copy made in a password field is not flagged sensitive (flag %r)" % sensitive))
    if any(canary in t for t in history):
        problems.append(Leak("the copy made in a password field is in the history: %s" % history))
    for other in never_kept:  # the clips of the earlier checks that must not be there either (D6: sensitive and password-field copies)
        if any(other in t for t in history):
            problems.append(Leak("a clip that is never kept (%s) is in the history: %s" % (other, history)))
    if not kept_control:
        problems.append("the earlier normal copy is not in the history: the history was not shown, the check has no positive control")
    return problems


def a11y_warning_problems(needle, seen, again, status_some):
    """D7: the toast came on the first start of input with the service on (seen), did not repeat on the second (again), and the Privacy status line lists the
    service (status_some). Each is leak evidence: "no repeat" counts only with the binding proof of the second field, which the caller hands to bound_verdict
    (without it the row is a GAP, never a PASS)."""
    problems = []
    if not seen:
        problems.append(Leak("no warning toast ('%s') when input started with an accessibility service that reads the screen on" % needle))
    if again:
        problems.append(Leak("the warning repeated on the second start of input in a normal field (control)"))
    if not status_some:
        problems.append(Leak("the Privacy status line did not list the service"))
    return problems


def secure_suggestion_problems(control_chip, copied, sensitive, chip_next, strip_next, chip_after, strip_after, canary, control_canary):
    """D6d: a copy flagged sensitive is never offered as a clipboard suggestion. control_chip: the text of the clipboard suggestion shown in a normal field after a
    normal copy (None when none is shown); copied, sensitive: the system clip after the copy in a password field; chip_next, strip_next: the suggestion text (None
    when none) and every text of the keyboard window in the first normal field after that copy (the field that reads the clip); chip_after, strip_after: the same in
    the normal field opened after it, each with the keyboard's strip on the screen (its expand key). A starred chip (the password's length in stars) counts as offered."""
    problems = []
    if not control_chip or control_canary not in control_chip:
        problems.append("a normal copy was not offered in the next field (chip %r): the check has no positive control" % control_chip)
    if copied != canary:
        problems.append("the copy key did not put the password field's text on the clipboard (got %r)" % copied)
    if sensitive is not True:
        problems.append((Leak if copied == canary else str)("the copy made in a password field is not flagged sensitive (flag %r)" % sensitive))
    stars = "*" * len(canary)
    for where, chip, strip in (("next", chip_next, strip_next), ("later", chip_after, strip_after)):
        if not strip_is_up(strip):  # without the keyboard on the screen "no chip" is no reading
            problems.append("the keyboard's strip was not on the screen in the %s field (texts: %s): no chip there proves nothing" % (where, strip))
        if chip is not None:
            problems.append(Leak("the copy made in a password field is offered as a clipboard suggestion in the %s field (chip %r)" % (where, chip)))
        if any(canary in t or stars in t for t in strip):
            problems.append(Leak("the copy made in a password field, or its stars, is on the strip of the %s field: %s" % (where, strip)))
    return problems
