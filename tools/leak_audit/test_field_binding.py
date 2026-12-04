"""A reading behind a negative assertion (no chip, no toolbar key, no toast) counts only when the keyboard is bound to the field that was just opened.
"The keyboard is on the screen" cannot tell which field it is bound to: when a new field does not start the keyboard's input, the window of the field before
stays up with its expand key and no chip. These tests run the real steps (Run.field, the D6c, D6d, D7 and D7o flows) on a fake phone whose keyboard can stay in
the field before.
Run: python3 -m unittest discover -s tools/leak_audit -p "test_*.py"  (make leak-audit-test)"""
import os
import re
import sys
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_audit  # noqa: E402
import device_checks as dc  # noqa: E402
import device_flow as fl  # noqa: E402
import device_run as dr  # noqa: E402
from test_clipboard_attach import REAL  # noqa: E402  (the keyboard's section of a real dumpsys input_method, reference phone)

PKG = "io.github.nazandrake.taen.audit"
INPUT_TYPES = {"normal": 0x1, "password": 0x81, "number": 0x2, "numberpassword": 0x12, "visiblepassword": 0x91, "webpassword": 0xe1}  # FieldActivity
PASSWORDS = ("password", "numberpassword", "visiblepassword", "webpassword")
KEYS = ("More keys", "Copy", "Paste", "Select all", "Clear all text", "Clipboard", "Emoji", "Undo")
SUGGEST = dc.CANARIES["clip_suggest"]
SECURE_SUGGEST = dc.CANARIES["clip_secure_suggest"]
IME = PKG + "/helium314.keyboard.latin.LatinIME"  # the default input method as the helper reads it (Settings.Secure, reference phone)


def node(desc="", text="", cls="ImageButton", rid="", x=0):
    bounds = (x, 1067, x + 100, 1187)
    return {"desc": desc, "text": text, "class": cls, "pkg": PKG, "id": rid, "bounds": bounds, "cx": x + 50, "cy": 1127, "clickable": True, "checked": "", "password": False}


class Phone:
    """The helper and the keyboard. Every `am start` of the helper opens a field; binds(n, field) says whether the keyboard starts its input in the n-th field
    opened (0 = the first). When it does not, the keyboard stays bound to the field before and its window keeps showing that field's keys (the stale case)."""

    def __init__(self, binds=lambda n, field: True, late=0):
        self.binds = binds
        self.late = late  # a field that binds does so only at the late-th reading of dumpsys input_method after it opened (0: at once)
        self.pending = None  # [field, readings left] of a late binding
        self.during_dump = None  # what happens to the binding while the screen is dumped
        self.dumps = 0
        self.opened = []
        self.bound = None  # the field the keyboard has started its input in; its window shows that field's keys
        self.clip, self.sensitive = None, False
        self.toolbar = False  # the toolbar of a normal field is open
        self.secure_on = False  # "Clipboard keys in password fields"
        self.leak = False  # the keyboard offers a sensitive clip as a chip
        self.on_expand = None  # what a tap on the expand key of a password field does to the binding (stale after the tap)
        self.log = []
        self.events = []
        self.history_shown = False
        self.copies = []  # (text, field, the field the keyboard was in right after it, sensitive) of every copy the helper made
        self.stale_copies = False  # the keyboard takes a copy for the field it is in, which is the field before when the new one never bound (the race of D6e)
        self.trace_late = False  # the keyboard's first call into a traced field is logged only after the next field opened
        self.late_calls = []

    # ---- adb
    def sh(self, cmd, timeout=120):
        self.events.append(("sh", cmd))
        if cmd.startswith("am start") and dr.HELPER in cmd:
            for part in cmd.split("; "):  # D6f: both starts in one shell command, `sleep` between them on the phone
                if part.startswith("am start"):
                    self.open(part)
        elif cmd.startswith("dumpsys input_method"):
            return self.dump()
        elif cmd.startswith("am broadcast -a taen.audit.COPY"):
            self.broadcast_copy(cmd)
        elif cmd.startswith("pidof"):
            return "17338"
        elif cmd.startswith("ls /data/user/0/"):  # another UID (the shell) cannot list the app's private directory
            return "ls: %s: Permission denied" % cmd.split()[1]
        return ""

    def adb(self, *args, **kw):
        class Out:
            stdout = "\n".join(self.log).encode()
        return Out()

    def open(self, cmd):
        mark = re.search(r"--es nonce '?([\w.:-]+)", cmd)
        field = {"focus": re.search(r"--es focus (\S+)", cmd).group(1), "mark": mark.group(1) if mark else None, "text": "", "traced": "--ez trace true" in cmd}
        if field["mark"]:
            self.log.append("I AuditHelper: field opened %s" % field["mark"])
        self.log += self.late_calls
        self.late_calls = []
        copy = re.search(r"--es copy '([^']*)'", cmd)
        field["copy"] = copy.group(1) if copy else None
        if copy:
            self.clip, self.sensitive = copy.group(1), "--ez sensitive true" in cmd
        if "--ez read true" in cmd:  # the helper reads the primary clip when it comes to the front, whatever the keyboard does
            self.log += ["I AuditHelper: primary clip read: text=%s" % self.clip, "I AuditHelper: primary clip sensitive: %s" % str(self.sensitive).lower()]
        n = len(self.opened)
        self.opened.append(field)
        self.pending = None
        if "--ez keyboard false" not in cmd and self.binds(n, field):
            if self.late:
                self.pending = [field, self.late]
            else:
                self.bind(field)
        if copy:
            self.copies.append((copy.group(1), field, self.bound, self.sensitive))

    def broadcast_copy(self, cmd):
        """The helper's COPY broadcast (Run.copy_in_field): the clip is set in the field in front, and the helper logs it."""
        text = re.search(r"--es copy '([^']*)'", cmd).group(1)
        self.clip, self.sensitive = text, "--ez sensitive true" in cmd
        self.copies.append((text, self.opened[-1] if self.opened else None, self.bound, self.sensitive))
        self.log.append("I AuditHelper: clip set, sensitive=%s" % str(self.sensitive).lower())

    def bind(self, field):
        """The keyboard starts its input in `field`: a traced field logs the keyboard's first call into its connection."""
        self.bound = field
        field["seen"] = True
        if field["traced"]:
            line = "I AuditHelper: keyboard call getSelectedText in field %s by %s" % (field["mark"], IME)
            if self.trace_late:
                self.late_calls.append(line)
            else:
                self.log.append(line)

    def history(self):
        """The keyboard's history: a copy is stored when the keyboard started in the field it was made in, unless that is a password field or the copy is flagged
        sensitive (or it leaks). With stale_copies the keyboard judges a copy by the field it was in right after the copy, the field before when the new one never bound."""
        out = []
        for text, field, at, sensitive in self.copies:
            target = at if self.stale_copies else (field if field and field.get("seen") else None)
            if target is not None and ((target["focus"] not in PASSWORDS and not sensitive) or self.leak):
                out.append("x " + text)
        return out

    def dump(self):
        self.dumps += 1
        if self.pending:
            self.pending[1] -= 1
            if self.pending[1] <= 0:
                self.bind(self.pending[0])
                self.pending = None
        f = self.bound
        if f is None:
            return "Current Input Method Manager state:\n  mCurMethodId=null\n"
        private = (dc.FIELD_MARK + f["mark"]) if f["mark"] and hasattr(dc, "FIELD_MARK") else "null"
        return REAL.replace("inputType=0x81", "inputType=0x%x" % INPUT_TYPES[f["focus"]]).replace("privateImeOptions=null", "privateImeOptions=%s" % private)

    # ---- screen
    def keyboard(self):
        f = self.bound
        if f is None:
            return []
        focus, keys = f["focus"], ["More keys"]
        if focus in PASSWORDS:
            keys.append("Copy")  # the pinned Copy key
        if focus == "number" or (focus == "numberpassword" and self.secure_on):
            keys.append("Paste")
        if focus == "numberpassword" and self.secure_on:
            keys += ["Select all", "Clear all text"]
        if focus == "normal" and self.toolbar:
            keys += ["Clipboard", "Emoji", "Undo"]
        out = [node(k, x=120 * KEYS.index(k)) for k in keys]
        if focus == "normal" and self.clip and (not self.sensitive or self.leak):
            out.append(node(text=self.clip, cls="TextView", rid="clipboard_suggestion_text", x=2000))
        return out

    def nodes(self, windows=False):
        out = self.keyboard()
        if self.during_dump:
            self.during_dump(self)
        return out

    def tree(self, windows=False):
        return '<hierarchy><node type="TYPE_INPUT_METHOD"/></hierarchy>' if self.bound else "<hierarchy/>"

    def find(self, text, windows=False, exact=False):
        if text == "Close clipboard history":
            return node("Close clipboard history", x=3000) if self.history_shown else None
        if text.startswith("field_"):  # the helper's field (Run.field_text): the text typed or pasted into the field the keyboard is in
            return {"text": self.bound["text"]} if self.bound else None
        if self.history_shown and any(text in e for e in self.history()):  # an entry of the open history
            self.picked = text
            return node(text=text, cls="TextView", x=4000)
        return next((n for n in self.nodes(windows) if text in (n["text"], n["desc"])), None)

    def texts(self, windows=False):
        return [n["text"] or n["desc"] for n in self.nodes(windows)]

    def tap(self, x, y):
        self.events.append(("tap", x, y))
        if self.history_shown and getattr(self, "picked", None) and 4000 <= x <= 4100 and self.bound:  # a tap on a history entry pastes it; the system clip stays
            self.bound["text"] += self.picked
            return
        hit = next((n for n in self.keyboard() if n["bounds"][0] <= x <= n["bounds"][2]), None)
        if not hit or not self.bound:
            return
        focus = self.bound["focus"]
        if hit["desc"] == "More keys":
            if focus == "normal":
                self.toolbar = not self.toolbar
            elif self.on_expand:
                self.on_expand(self)
        elif hit["desc"] == "Copy" and focus in PASSWORDS:
            self.clip, self.sensitive = self.bound["text"], True

    def type_keys(self, layout, text, delay=0.3):
        if self.bound:
            self.bound["text"] += text

    def key(self, code):
        pass


def make_run(phone):
    run = dr.Run.__new__(dr.Run)
    run.dev, run.pkg, run.root = phone, PKG, "/nowhere"
    run.results, run.log_proc, run.log_ended = [], None, None
    return run


def step(run, ident, fn):
    """The audit's own step: an exception is a GAP, never a PASS. Returns the rows it added."""
    with mock.patch("builtins.print"):
        run.step(ident, ident, fn)
    return run.results


class NoWaits(unittest.TestCase):
    def setUp(self):
        patches = [mock.patch.object(dr.time, "sleep", lambda s: None)]
        patches += [mock.patch.object(fl, n, lambda *a, **k: None) for n in ("set_suggest_clipboard", "set_clipboard_secure_fields", "set_pinned_copy_key")]
        for p in patches:
            p.start()
            self.addCleanup(p.stop)


class SuggestionAfterAPasswordCopy(NoWaits):
    """D6d: the field that reads the clip after the password copy (the 4th field D6d opens) and the field after it (the 5th)."""

    def run_d6d(self, phone):
        run = make_run(phone)
        rows = step(run, "D6d", lambda: fl.secure_suggestion_check(run))
        self.assertEqual(len(rows), 1)
        return rows[0]

    def test_the_next_field_never_binds_while_the_password_fields_keyboard_stays_up(self):
        phone = Phone(binds=lambda n, field: n != 3)  # fields: copy, control, password, the field that reads the clip (never bound), the one after
        r = self.run_d6d(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)
        self.assertIn("strip of the next field after the password copy: ['More keys', 'Copy']", r.details)  # the keyboard was still in the password field: its window was the stale reading

    def test_the_field_after_it_never_binds(self):
        r = self.run_d6d(Phone(binds=lambda n, field: n != 4))
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)

    def test_the_field_after_it_never_binds_and_the_chip_it_shows_fails(self):
        phone = Phone(binds=lambda n, field: n != 4)  # the keyboard stays in the field that read the clip, and that field offers the password copy
        phone.leak = True
        r = self.run_d6d(phone)
        self.assertEqual(phone.bound, phone.opened[3])  # the stale keyboard was the next field's
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("offered as a clipboard suggestion in the later field (chip %r)" % SECURE_SUGGEST, " ".join(r.details))
        self.assertIn("not proven: binding of the field after it: no proof that the keyboard bound to the normal field just opened", " ".join(r.details))

    def test_both_fields_bound_and_no_chip_pass_with_the_proofs_in_the_result(self):  # positive control
        phone = Phone()
        r = self.run_d6d(phone)
        self.assertEqual(r.status, "PASS", r.summary)
        self.assertEqual([f["focus"] for f in phone.opened], ["normal", "normal", "password", "normal", "normal"])
        for label, field in (("next field", phone.opened[3]), ("field after it", phone.opened[4])):
            self.assertIn("binding of the %s: keyboard input and view started in taen.audit.helper field %s (inputType 0x1), window shown; still bound after the reading"
                          % (label, field["mark"]), r.details)

    def test_both_fields_bound_and_the_sensitive_chip_fail(self):
        phone = Phone()
        phone.leak = True
        r = self.run_d6d(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("offered as a clipboard suggestion in the next field (chip %r)" % SECURE_SUGGEST, r.summary)


class OneSectionOnly(unittest.TestCase):
    """ime_input_state reads Taen's own "Input method service state for" section only, up to the next top-level line, never what a later section says. The base is
    the keyboard's section of the real dump (REAL, reference phone) with the helper's mark; another service's section is the same text under another service."""
    MARK = dc.FIELD_MARK + "normal.17"
    TAEN = REAL[REAL.index("Input method service state for"):REAL.index("Last computed insets:")].replace("privateImeOptions=null", "privateImeOptions=" + MARK)
    OTHER = TAEN.replace("helium314.keyboard.latin.LatinIME@32c0897", "com.other.ime.OtherIME@77aa")
    PREFIX, TRAIL = REAL[:REAL.index("Input method service state for")], REAL[REAL.index("Last computed insets:"):]
    NOT_STARTED = TAEN.replace("mInputStarted=true", "mInputStarted=false").replace("mInputViewStarted=true", "mInputViewStarted=false").replace(
        "mDecorViewVisible=true", "mDecorViewVisible=false")

    def proof(self, *sections):
        return dc.binding_proof(dc.ime_input_state(self.PREFIX + "".join(sections) + self.TRAIL), "taen.audit.helper", "normal.17")

    def test_the_control_alone_is_proven(self):
        self.assertIsNotNone(self.proof(self.TAEN))

    def test_a_later_section_of_another_service_is_not_taens_proof(self):
        self.assertIsNone(self.proof(self.NOT_STARTED, "\n" + self.OTHER))
        state = dc.ime_input_state(self.PREFIX + self.NOT_STARTED + "\n" + self.OTHER + self.TRAIL)
        self.assertEqual((state["service"], state["started"], state["visible"]), (dc.KEYBOARD_SERVICE, False, False))

    def test_another_service_first_and_taen_second_reads_taens_values(self):
        other_started_taen_not = self.OTHER
        self.assertIsNone(self.proof(other_started_taen_not, "\n" + self.NOT_STARTED))
        state = dc.ime_input_state(self.PREFIX + self.OTHER + "\n" + self.TAEN.replace("pid 17338", "pid 4242") + self.TRAIL)
        self.assertEqual((state["service"], state["pid"], state["started"]), (dc.KEYBOARD_SERVICE, 4242, True))
        self.assertIsNotNone(self.proof(self.OTHER.replace("pid 17338", "pid 1"), "\n" + self.TAEN))

    def test_trailing_unrelated_sections_leave_the_proof_unchanged(self):
        later = "Some other dump section:\n  mInputStarted=false mInputViewStarted=false\n  mDecorViewVisible=false\n  mInputBinding=InputBinding{x / uid 1 / pid 2}\n"
        state = dc.ime_input_state(self.PREFIX + self.TAEN + later + self.TRAIL)
        self.assertEqual(state, dc.ime_input_state(self.PREFIX + self.TAEN + self.TRAIL))
        self.assertEqual((state["started"], state["visible"], state["pid"]), (True, True, 17338))

    def test_an_editor_info_only_in_a_later_section_is_none(self):
        no_info = self.TAEN[:self.TAEN.index("  mInputEditorInfo:")] + "  mShowInputRequested=true\n"
        self.assertIsNone(dc.ime_input_state(self.PREFIX + no_info + "\n" + self.OTHER + self.TRAIL))
        self.assertIsNotNone(dc.ime_input_state(self.PREFIX + self.TAEN + self.TRAIL))  # control: the same dump with its own EditorInfo is read

    def test_fields_missing_from_taens_section_are_not_taken_from_a_later_one(self):
        no_binding = self.TAEN.replace("  mInputBinding=InputBinding{android.os.BinderProxy@78c0b00 / uid 10963 / pid 17338}\n", "")
        no_visible = self.TAEN.replace("mDecorViewVisible=true ", "")
        self.assertIsNone(dc.ime_input_state(self.PREFIX + no_binding + "\n" + self.OTHER + self.TRAIL)["pid"])
        self.assertFalse(dc.ime_input_state(self.PREFIX + no_visible + "\n" + self.OTHER + self.TRAIL)["visible"])

    def test_only_another_service_is_none(self):
        self.assertIsNone(dc.ime_input_state(self.PREFIX + self.OTHER + self.TRAIL))


class BindingProof(unittest.TestCase):
    """device_checks.binding_proof on the keyboard's own section of a real dump (reference phone, Android 12) with the helper's mark."""

    def state(self, mark="normal.17", **change):
        text = REAL.replace("privateImeOptions=null", "privateImeOptions=%s" % (dc.FIELD_MARK + mark if mark else "null"))
        for old, new in change.items():
            text = text.replace(old, new)
        return dc.ime_input_state(text)

    def test_the_real_dump_with_the_mark_is_read(self):
        self.assertEqual(self.state(), {"service": "helium314.keyboard.latin.LatinIME", "started": True, "view_started": True, "visible": True, "input_type": 0x81,
                                        "package": "taen.audit.helper", "private": "taen.audit.field=normal.17", "pid": 17338})

    def test_the_field_with_its_own_mark_is_proven(self):
        self.assertEqual(dc.binding_proof(self.state(), "taen.audit.helper", "normal.17"),
                         "keyboard input and view started in taen.audit.helper field normal.17 (inputType 0x81), window shown")

    def test_a_binding_left_from_the_field_before_is_rejected(self):
        self.assertIsNone(dc.binding_proof(self.state("normal.16"), "taen.audit.helper", "normal.17"))
        self.assertIsNone(dc.binding_proof(self.state("normal.17"), "taen.audit.helper", "normal.1"))  # a mark that only starts like the one asked for
        self.assertIsNone(dc.binding_proof(self.state(None), "taen.audit.helper", "normal.17"))  # a field without a mark (an app the audit did not open)
        self.assertIsNotNone(dc.binding_proof(self.state("normal.17"), "taen.audit.helper", "normal.17"))  # positive control

    def test_each_condition_of_the_binding(self):
        changes = {"input not started": {"mInputStarted=true": "mInputStarted=false"}, "input view not started": {"mInputViewStarted=true": "mInputViewStarted=false"},
                   "window not shown": {"mDecorViewVisible=true": "mDecorViewVisible=false"},
                   "another keyboard": {"helium314.keyboard.latin.LatinIME@": "com.android.inputmethod.latin.LatinIME@"},
                   "another app": {"packageName=taen.audit.helper": "packageName=other.app"}}
        for why, change in changes.items():
            self.assertIsNone(dc.binding_proof(self.state(**change), "taen.audit.helper", "normal.17"), why)
        self.assertIsNone(dc.binding_proof(None, "taen.audit.helper", "normal.17"))
        self.assertIsNone(dc.binding_proof(self.state(), "taen.audit.helper", ""))
        bare = self.state(**{"privateImeOptions=taen.audit.field=normal.17": "privateImeOptions=" + dc.FIELD_MARK})
        self.assertIsNone(dc.binding_proof(bare, "taen.audit.helper", ""))  # an empty mark proves nothing, even on a field that carries the bare prefix
        self.assertIsNone(dc.ime_input_state("Current Input Method Manager state:\n  mCurId=x\n"))

    def test_the_selftest_plants_each_refusal(self):
        import selftest
        rows = selftest.binding_checks()
        self.assertEqual((rows[0].ident, rows[0].status), ("T-bind", "PASS"), rows[0].summary)
        self.assertNotIn("=False", rows[0].summary)
        self.assertIn("control: accepted", rows[0].summary)

    def test_the_helper_sets_the_same_mark_on_the_field_it_focuses(self):
        with open(os.path.join(HERE, "helper", "taen", "audit", "FieldActivity.java")) as f:
            java = f.read()
        self.assertIn('static final String FIELD_MARK = "%s";' % dc.FIELD_MARK, java)
        self.assertIn('String mark = getIntent().getStringExtra("nonce");', java)
        self.assertIn("if (mark != null) {\n            target.setPrivateImeOptions(FIELD_MARK + mark);", java)
        self.assertLess(java.index("target.setPrivateImeOptions"), java.index("target.requestFocus()"))  # before the field takes the focus (the keyboard starts there)


class FieldOwner(NoWaits):
    """Run.field, bound_proof, Proofs.nodes and field_attached: the one owner of "the keyboard is bound to THIS field"."""

    def test_every_field_gets_a_new_mark_and_its_proof(self):
        phone = Phone()
        run = make_run(phone)
        run.field("normal")
        first = run.binding
        run.field("password")
        starts = [c for k, c in phone.events if k == "sh" and c.startswith("am start")]
        self.assertEqual(len(starts), 2)
        self.assertIn("--es nonce %s" % first["mark"], starts[0])
        self.assertIn("--es nonce %s" % run.binding["mark"], starts[1])
        self.assertNotEqual(first["mark"], run.binding["mark"])
        self.assertEqual(run.binding["proof"], "keyboard input and view started in taen.audit.helper field %s (inputType 0x81), window shown" % run.binding["mark"])

    def test_a_late_binding_is_waited_for(self):
        phone = Phone(late=3)
        run = make_run(phone)
        run.field("normal")
        self.assertEqual(phone.dumps, 3)  # two readings without it, the third with it
        self.assertEqual(run.bound_proof(), run.binding["proof"] + "; still bound after the reading")

    def test_a_field_that_never_binds_has_no_proof_after_a_bounded_wait(self):
        phone = Phone(binds=lambda n, field: n == 0)
        run = make_run(phone)
        run.field("normal")
        before = phone.dumps
        run.field("normal")
        self.assertIsNone(run.binding["proof"])
        self.assertEqual(phone.dumps - before, dr.Run.BIND_POLLS)  # with a clock that does not move, the count bounds the wait
        with self.assertRaisesRegex(dr.UnboundField, "no proof that the keyboard bound to the normal field just opened"):
            run.bound_proof()
        proofs = dr.Proofs(run)
        nodes, proof = proofs.nodes("reading")
        self.assertEqual((proof, proofs.lines), (None, []))
        self.assertEqual([m.split(" (keyboard state")[0] for m in proofs.missing], ["reading: no proof that the keyboard bound to the normal field just opened"])
        self.assertEqual([n["desc"] for n in nodes], ["More keys"])  # the dump is still taken (the first field's keyboard): leak evidence in it counts

    def test_the_wait_ends_after_its_time(self):
        clock = iter(range(1000))
        with mock.patch.object(dr.time, "time", lambda: next(clock)):
            phone = Phone(binds=lambda n, field: False)
            make_run(phone).field("normal")
        self.assertEqual(phone.dumps, dr.Run.BIND_TIMEOUT_S + 1)  # one reading a second on this clock: the 21st is past the 20 s

    def test_a_binding_from_the_field_before_is_rejected_by_the_owner(self):
        phone = Phone()
        run = make_run(phone)
        run.field("normal")
        before = phone.bound
        run.field("normal")
        self.assertTrue(run.bound_proof())  # positive control: bound to the new field
        phone.bound = before  # the keyboard is back in the field before (same type, same app)
        with self.assertRaisesRegex(dr.UnboundField, "no longer bound to the normal field"):
            run.bound_proof()

    def test_a_binding_lost_while_the_screen_is_dumped_is_no_reading(self):
        phone = Phone()
        run = make_run(phone)
        run.field("password")
        proofs = dr.Proofs(run)
        nodes, proof = proofs.nodes("kept")  # positive control: the same reading with the binding kept
        self.assertEqual(([n["desc"] for n in nodes], proof), (["More keys", "Copy"], run.binding["proof"] + "; still bound after the reading"))
        self.assertEqual((proofs.lines, proofs.missing), (["kept: " + proof], []))
        phone.during_dump = lambda p: setattr(p, "bound", None)
        nodes, proof = proofs.nodes("lost")
        self.assertIsNone(proof)
        self.assertEqual([m[:60] for m in proofs.missing], ["lost: the keyboard is no longer bound to the password field "])

    def test_a_binding_lost_before_the_dump_is_no_reading_even_if_it_comes_back(self):
        phone = Phone()
        run = make_run(phone)
        run.field("password")
        field = phone.bound
        phone.bound = dict(field, mark=None)  # another field shows its keyboard when the dump is taken
        phone.during_dump = lambda p: setattr(p, "bound", field)  # and the keyboard is back in the field right after
        proofs = dr.Proofs(run)
        nodes, proof = proofs.nodes("reading")
        self.assertIsNone(proof)
        self.assertEqual(len(proofs.missing), 1)
        self.assertIn("reading: the keyboard is no longer bound to the password field", proofs.missing[0])
        self.assertEqual(phone.dumps, 2)  # the field's own wait, then the check before the dump: no proof after it can make up for that one
        self.assertEqual(phone.bound, field)  # the screen dump was taken (and returned, for its leak evidence)

    def test_a_field_without_the_keyboard_has_no_binding(self):
        phone = Phone()
        run = make_run(phone)
        run.field("normal")
        self.assertTrue(run.bound_proof())  # positive control: the field before was bound
        before = phone.dumps
        run.field("normal", keyboard=False)
        self.assertIsNone(run.binding)
        self.assertEqual(phone.dumps, before)  # no wait for a keyboard that is not asked for
        with self.assertRaises(dr.UnboundField):
            run.bound_proof()  # the binding of the field before does not carry over

    def test_field_attached_starts_a_new_process_and_returns_the_proof_or_raises(self):
        phone = Phone()
        run = make_run(phone)
        proof = run.field_attached("password")
        self.assertEqual(proof, "keyboard input and view started in taen.audit.helper field %s (inputType 0x81), window shown; still bound after the reading" % run.binding["mark"])
        cmds = [c for k, c in phone.events if k == "sh"]
        self.assertLess(cmds.index("am force-stop taen.audit.helper"), next(i for i, c in enumerate(cmds) if c.startswith("am start")))
        with self.assertRaises(dr.UnboundField):
            make_run(Phone(binds=lambda n, field: False)).field_attached("normal")


class ExpandRead(NoWaits):
    """D6c: the toolbar keys of a password field are read when it starts and again after a tap on its expand key; both readings need the keyboard bound to it."""

    def run_d6c(self, phone):
        run = make_run(phone)
        run.clipboard_entries = lambda: (setattr(phone, "history_shown", True), ["x " + dc.CANARIES["clip_normal"]])[1]
        run.close_clipboard = lambda: setattr(phone, "history_shown", False)
        with mock.patch.object(fl, "set_clipboard_secure_fields", lambda r: setattr(phone, "secure_on", not phone.secure_on)):
            rows = step(run, "D6c", lambda: fl.secure_clipboard_check(run))
        self.assertEqual(len(rows), 1)
        return rows[0]

    def test_the_keyboard_leaves_the_password_field_after_the_tap_on_its_expand_key(self):
        phone = Phone()
        phone.on_expand = lambda p: setattr(p, "bound", dict(p.bound, mark=None))  # another field of the same type, its window with the same keys and no toolbar
        r = self.run_d6c(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no longer bound to the password field", r.summary)

    def test_the_start_reading_needs_the_binding_too(self):
        phone = Phone()
        run = make_run(phone)
        real_field = run.field

        def field(focus="normal", **extras):
            real_field(focus, **extras)
            if focus == "webpassword":  # proven bound; then the field before shows its keyboard (toolbar open) when the start reading is taken, and it is back after
                own = phone.bound
                phone.bound = dict(phone.opened[-2])
                phone.during_dump = lambda p: (setattr(p, "bound", own), setattr(p, "during_dump", None))
        run.field = field
        proofs = dr.Proofs(run)
        fl.expand_state(run, "webpassword", "off", normalize=False, proofs=proofs)
        self.assertEqual(len(proofs.missing), 1, proofs.missing)
        self.assertIn("binding, webpassword field with clipboard keys off, when it started: the keyboard is no longer bound to the webpassword field", proofs.missing[0])
        bound = dr.Proofs(make_run(Phone()))
        self.assertEqual(fl.expand_state(bound.run, "webpassword", "off", normalize=False, proofs=bound)["start"], [])  # positive control: bound, no toolbar keys
        self.assertEqual((len(bound.lines), bound.missing), (2, []))

    def test_a_number_password_field_that_never_binds_is_no_reading_but_its_paste_key_fails(self):  # fields: 0 number (control), 1 number password with the setting off
        phone = Phone(binds=lambda n, field: n != 1)
        r = self.run_d6c(phone)
        self.assertEqual((phone.opened[0]["focus"], phone.opened[1]["focus"], phone.opened[1].get("seen")), ("number", "numberpassword", None))  # the stale keyboard was the number field's, with its paste key
        self.assertEqual(r.status, "FAIL", r.summary)  # a paste key in what was read is leak evidence: the missing proof does not hide it
        self.assertIn("a number password field has the paste key with the setting off", r.summary)
        self.assertIn("not proven: binding, numberpassword field with the setting off: no proof that the keyboard bound to the numberpassword field just opened", " ".join(r.details))

    LABELS = (["binding, number field with the setting off", "binding, numberpassword field with the setting off",
               "binding, normal field with clipboard keys off, when it started", "binding, normal field with clipboard keys off, after the tap on its expand key"]
              + ["binding, %s field with clipboard keys off, %s" % (f, w) for f in PASSWORDS for w in ("when it started", "after the tap on its expand key")]
              + ["binding, numberpassword field with the setting on"]
              + ["binding, %s field with clipboard keys on, %s" % (f, w) for f in PASSWORDS for w in ("when it started", "after the tap on its expand key")])

    def test_all_bound_passes_with_a_proof_for_each_reading(self):  # positive control
        r = self.run_d6c(Phone())
        self.assertEqual(r.status, "PASS", r.summary)
        proofs = [d for d in r.details if d.startswith("binding, ")]
        self.assertEqual([p.split(": ")[0] for p in proofs], self.LABELS)  # every screen reading of D6c, in order
        self.assertTrue(all(p.endswith("window shown; still bound after the reading") for p in proofs), proofs)

    def test_a_toolbar_after_the_expand_tap_of_a_bound_password_field_fails(self):
        phone = Phone()
        phone.on_expand = lambda p: setattr(p, "toolbar_in_password", True)
        real = Phone.keyboard

        def keyboard(p):
            out = real(p)
            if getattr(p, "toolbar_in_password", False) and p.bound and p.bound["focus"] in PASSWORDS:
                out.append(node("Clipboard", x=120 * KEYS.index("Clipboard")))
            return out
        with mock.patch.object(Phone, "keyboard", keyboard):
            r = self.run_d6c(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("toolbar keys ['Clipboard'] shown in a password field, clipboard keys off after a tap on its expand key", r.summary)


class RestartedService(NoWaits):
    """D6b: the history after a restart of the keyboard service says something only when the restarted service has started its input in the field (fields 0 and 1)."""

    def run_d6b(self, phone, histories=None, shown=(True, True)):
        """histories: the entries of the first and the second reading (default: the normal copy only); shown: whether each reading's history view was on screen."""
        run = make_run(phone)
        reads = iter(zip(histories or [["x " + dc.CANARIES["clip_normal"]]] * 2, shown))

        def entries():
            texts, on_screen = next(reads)
            phone.history_shown = on_screen
            return list(texts)
        run.clipboard_entries = entries
        run.close_clipboard = lambda: setattr(phone, "history_shown", False)
        rows = step(run, "D6b", lambda: fl.clipboard_restart_check(run))
        self.assertEqual(len(rows), 1)
        return rows[0]

    LEAKED = ["x " + dc.CANARIES["clip_normal"], "x " + dc.CANARIES["clip_password"]]

    def test_a_second_field_that_never_binds_is_no_reading(self):
        r = self.run_d6b(Phone(binds=lambda n, field: n != 1))
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)

    def test_a_second_field_that_never_binds_with_the_password_clip_stored_fails(self):
        r = self.run_d6b(Phone(binds=lambda n, field: n != 1), histories=[self.LEAKED[:1], self.LEAKED])
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("the clip copied in a password field was stored in the history", r.summary)
        self.assertIn("not proven: second field: no proof that the keyboard bound to the normal field just opened", " ".join(r.details))

    def test_both_bound_and_the_password_clip_stored_fails(self):
        r = self.run_d6b(Phone(), histories=[self.LEAKED, self.LEAKED[:1]])
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("the clip copied in a password field was stored in the history", r.summary)

    def test_a_history_that_did_not_open_is_a_gap_and_a_stored_clip_still_fails(self):
        r = self.run_d6b(Phone(), shown=(False, True))
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("the clipboard history did not open after the service restart", r.summary)
        r = self.run_d6b(Phone(), histories=[[], self.LEAKED], shown=(False, True))
        self.assertEqual(r.status, "FAIL", r.summary)  # the second reading is still taken, and what it shows decides first
        self.assertIn("the clip copied in a password field was stored in the history", r.summary)
        r = self.run_d6b(Phone(), shown=(True, False))
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("the clipboard history did not open in the second field", r.summary)

    def test_both_bound_pass_with_the_proofs(self):  # positive control
        phone = Phone()
        r = self.run_d6b(phone)
        self.assertEqual(r.status, "PASS", r.summary)
        proof = "keyboard input and view started in taen.audit.helper field %s (inputType 0x1), window shown; still bound after the reading"
        self.assertEqual(r.details[1:], ["first field after the restart: " + proof % phone.opened[0]["mark"], "second field: " + proof % phone.opened[1]["mark"]])


class A11yAndOverlay(NoWaits):
    """D7 and D7o through a11y_and_overlay: the fields it opens are 0 (forget), 1 (the warning), 2 (no repeat), 3 and 4 (D7i), 5 (D7o control), 6 (the overlay)."""

    STRINGS = {"privacy_a11y_warning": "A11Y warning: can read", "privacy_overlay_warning": "Overlay warning text of over thirty characters",
               "privacy_status_a11y_some": "Services: %s", "privacy_status_a11y_none": "No services"}

    def rows(self, phone, toasts=None):
        run = make_run(phone)
        toasts = list(toasts or [["toast text=A11Y warning"], [], [], ["toast text=Overlay warning text of over thirty"]])  # D7 first start, its repeat, D7o control, D7o with the overlay
        status = iter([["No services"], ["Services: helper"]])
        marks = iter("mark%d" % i for i in range(20))
        fakes = dict(strings_value=lambda root, name: self.STRINGS[name], privacy_status_texts=lambda r, needles: next(status), helper_mark=lambda r: next(marks),
                     wait_service_connected=lambda r, mark: None, toasts_since=lambda r, mark, needle: toasts.pop(0), helper_log=lambda r: [],
                     lines_since=lambda lines, mark: ["I AuditHelper: a11y type=16 class=android.widget.EditText text=x", "I AuditHelper: overlay added"],
                     add_untrusted_overlay=lambda r: (r.field("normal", overlay=True, normalize=False), 1)[1])
        with mock.patch.multiple(fl, **fakes):
            return {r.ident: r for r in fl.a11y_and_overlay(run)}

    def test_no_repeat_in_a_second_field_that_never_binds_is_no_pass(self):
        rows = self.rows(Phone(binds=lambda n, field: n != 2))
        self.assertEqual(rows["D7"].status, "GAP", rows["D7"].summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", rows["D7"].summary)
        self.assertEqual(rows["D7o"].status, "PASS")  # the other checks of the step still run

    def test_a_repeated_warning_in_a_second_field_that_never_binds_fails(self):
        rows = self.rows(Phone(binds=lambda n, field: n != 2), toasts=[["toast text=A11Y warning"], ["toast text=A11Y warning"], [], ["toast text=Overlay warning text of over thirty"]])
        self.assertEqual(rows["D7"].status, "FAIL", rows["D7"].summary)
        self.assertIn("the warning repeated on the second start of input", rows["D7"].summary)
        self.assertIn("not proven: binding of the second field: no proof that the keyboard bound to the normal field just opened", " ".join(rows["D7"].details))
        self.assertEqual(rows["D7o"].status, "PASS")  # positive control: the rest of the step ran

    def test_a_warning_without_an_overlay_in_a_control_field_that_never_binds_fails(self):
        rows = self.rows(Phone(binds=lambda n, field: n != 5), toasts=[["toast text=A11Y warning"], [], ["toast text=Overlay warning text of over thirty"],
                                                                         ["toast text=Overlay warning text of over thirty"]])
        self.assertEqual(rows["D7o"].status, "FAIL", rows["D7o"].summary)
        self.assertIn("overlay warning without any overlay (control)", rows["D7o"].summary)
        self.assertIn("not proven: binding of the control field: no proof that the keyboard bound to the normal field just opened", " ".join(rows["D7o"].details))
        self.assertEqual(rows["D7"].status, "PASS")  # positive control

    def test_a_control_field_of_d7o_that_never_binds_is_no_pass(self):
        rows = self.rows(Phone(binds=lambda n, field: n != 5))
        self.assertEqual(rows["D7o"].status, "GAP", rows["D7o"].summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", rows["D7o"].summary)
        self.assertEqual(rows["D7"].status, "PASS")

    def test_all_bound_pass_with_the_proofs_in_the_results(self):  # positive control
        phone = Phone()
        rows = self.rows(phone)
        self.assertEqual((rows["D7"].status, rows["D7o"].status), ("PASS", "PASS"), (rows["D7"].summary, rows["D7o"].summary))
        proof = "keyboard input and view started in taen.audit.helper field %s (inputType 0x1), window shown; still bound after the reading"
        self.assertIn("binding of the second field: " + proof % phone.opened[2]["mark"], rows["D7"].details)
        self.assertIn("binding of the control field: " + proof % phone.opened[5]["mark"], rows["D7o"].details)


class CopyFields(NoWaits):
    """D6e and D6f: a copy says something about the keyboard only when the keyboard started its input in the field the copy was made in. Without that
    the password copy is missing from the history because the keyboard never saw its field, and the row would pass without testing the password path."""

    def row(self, phone, ident, check):
        run = make_run(phone)
        run.clipboard_entries = lambda: (setattr(phone, "history_shown", True), phone.history())[1]
        run.close_clipboard = lambda: setattr(phone, "history_shown", False)
        rows = step(run, ident, lambda: check(run))
        self.assertEqual(len(rows), 1)
        return rows[0]

    def d6e(self, phone):
        return self.row(phone, "D6e", fl.clipboard_race_check)

    def d6f(self, phone):
        return self.row(phone, "D6f", fl.clipboard_move_on_check)

    def test_d6e_a_password_field_that_never_binds_is_no_pass(self):
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        r = self.d6e(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the password field just opened", r.summary)

    def test_d6f_a_first_password_field_that_never_binds_is_no_pass(self):
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        r = self.d6f(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard started its input in the password field", r.summary)

    BOUND = "keyboard input and view started in taen.audit.helper field %s (inputType 0x%x), window shown; still bound after the reading"
    RACE = [dc.CANARIES["clip_race_ctl"] + "0", dc.CANARIES["clip_race_pw"] + "0", dc.CANARIES["clip_race_ctl"] + "1", dc.CANARIES["clip_race_pw"] + "1"]
    MOVE = [dc.CANARIES["clip_move_ctl"] + "0", dc.CANARIES["clip_move_pw"] + "0", dc.CANARIES["clip_move_ctl"] + "1", dc.CANARIES["clip_move_pw"] + "1"]

    def copy_field(self, phone, text):
        return next(f for f in phone.opened if f["copy"] == text)

    # ---- D6e
    def test_d6e_a_control_field_that_never_binds_is_no_pass(self):
        r = self.d6e(Phone(binds=lambda n, field: field["copy"] != self.RACE[2]))
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)

    def test_d6e_the_keyboard_back_in_the_field_before_is_rejected(self):
        phone = Phone()
        run = make_run(phone)
        real_field = run.field

        def field(focus="normal", **extras):
            real_field(focus, **extras)
            if extras.get("copy") == self.RACE[1]:  # proven bound when it opened; then the keyboard is in the field before again, with that field's mark
                phone.bound = phone.opened[-2]
        run.field = field
        run.clipboard_entries = lambda: (setattr(phone, "history_shown", True), phone.history())[1]
        run.close_clipboard = lambda: setattr(phone, "history_shown", False)
        r = step(run, "D6e", lambda: fl.clipboard_race_check(run))[0]
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no longer bound to the password field %s" % self.copy_field(phone, self.RACE[1])["mark"], r.summary)

    def test_d6e_an_unbound_password_field_whose_copy_the_field_before_stored_fails(self):  # the race D6e exists to catch: the leak evidence decides before the missing proof
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        phone.stale_copies = True
        r = self.d6e(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("is in the history: %s" % self.RACE[1], r.summary)
        self.assertEqual(phone.history(), ["x " + t for t in self.RACE])  # positive control: the stale binding of the field before stored both password copies

    def test_d6e_a_history_that_did_not_open_is_a_gap_and_a_password_copy_seen_still_fails(self):
        phone = Phone()
        run = make_run(phone)
        run.clipboard_entries = lambda: phone.history()  # the list is read, but the history view never shows (no Close button)
        run.close_clipboard = lambda: None
        r = step(run, "D6e", lambda: fl.clipboard_race_check(run))[0]
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("the clipboard history did not open: an empty list proves nothing", r.summary)
        phone = Phone()
        phone.leak = True
        run = make_run(phone)
        run.clipboard_entries = lambda: phone.history()
        run.close_clipboard = lambda: None
        r = step(run, "D6e", lambda: fl.clipboard_race_check(run))[0]
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("is in the history: %s" % self.RACE[1], r.summary)
        self.assertEqual(self.d6e(Phone()).status, "PASS")  # positive control: the same phone with the history on screen

    def test_d6e_bound_and_a_password_copy_stored_fails(self):
        phone = Phone()
        phone.leak = True
        r = self.d6e(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("is in the history: %s" % self.RACE[1], r.summary)

    def test_d6e_bound_and_not_stored_passes_with_the_proof_of_every_copy_field(self):  # positive control
        phone = Phone()
        r = self.d6e(phone)
        self.assertEqual(r.status, "PASS", r.summary)
        for text, focus in zip(self.RACE, ("normal", "password", "normal", "password")):
            f = self.copy_field(phone, text)
            self.assertEqual(f["focus"], focus)
            self.assertIn("field of %s: " % text + self.BOUND % (f["mark"], INPUT_TYPES[focus]), r.details)
        self.assertEqual(phone.history(), ["x " + self.RACE[0], "x " + self.RACE[2]])

    def test_d6e_keeps_the_copy_timing_on_the_phone(self):
        phone = Phone()
        self.d6e(phone)
        copies = [c for k, c in phone.events if k == "sh" and "--es copy" in c]
        self.assertEqual(len(copies), 4)
        for cmd, text, delay in zip(copies, self.RACE, (0, 0, 150, 150)):
            self.assertTrue(cmd.endswith("--es copy '%s' --ei delay %d" % (text, delay)), cmd)

    # ---- D6f
    def test_d6f_a_second_field_that_never_binds_is_no_pass(self):
        phone = Phone()
        phone.binds = lambda n, field: not (n > 0 and phone.opened[n - 1]["traced"])
        r = self.d6f(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)

    def test_d6f_a_first_field_started_only_after_the_second_opened_is_no_pass(self):
        phone = Phone()
        phone.trace_late = True  # the keyboard's call into the first field is logged after the second field's "field opened": not within the window
        r = self.d6f(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard started its input in the normal field %s before the next field" % self.copy_field(phone, self.MOVE[0])["mark"], r.summary)

    def test_d6f_an_unbound_password_field_whose_copy_the_field_before_stored_fails(self):  # the same trace for the move-on check
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        phone.stale_copies = True
        r = self.d6f(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("is in the history: %s" % self.MOVE[1], r.summary)
        self.assertIn("first field of %s: no proof that the keyboard started its input in the password field %s" % (self.MOVE[1], self.copy_field(phone, self.MOVE[1])["mark"]),
                      " ".join(r.details))
        self.assertEqual(phone.history(), ["x " + t for t in self.MOVE])  # positive control: the stale binding stored the password copies

    def test_d6f_unbound_and_no_password_copy_stored_is_a_gap_with_every_missing_proof(self):
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        r = self.d6f(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertEqual(phone.history(), ["x " + self.MOVE[0], "x " + self.MOVE[2]])  # positive control: the history was read, the controls are in it
        missing = [d for d in r.details if d.startswith("first field of ") and "no proof" in d]
        self.assertEqual([m.split(":")[0] for m in missing], ["first field of " + self.MOVE[1], "first field of " + self.MOVE[3]])  # both copies read on, not just the first

    def test_d6f_a_history_that_did_not_open_is_a_gap(self):
        phone = Phone()
        run = make_run(phone)
        run.clipboard_entries = lambda: phone.history()
        run.close_clipboard = lambda: None
        r = step(run, "D6f", lambda: fl.clipboard_move_on_check(run))[0]
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("the clipboard history did not open: an empty list proves nothing", r.summary)
        self.assertEqual(self.d6f(Phone()).status, "PASS")  # positive control

    def test_d6f_bound_and_a_password_copy_stored_fails(self):
        phone = Phone()
        phone.leak = True
        r = self.d6f(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("is in the history: %s" % self.MOVE[1], r.summary)

    def test_d6f_bound_and_not_stored_passes_with_both_proofs_of_every_copy(self):  # positive control
        phone = Phone()
        r = self.d6f(phone)
        self.assertEqual(r.status, "PASS", r.summary)
        for text, focus in zip(self.MOVE, ("normal", "password", "normal", "password")):
            first = self.copy_field(phone, text)
            second = phone.opened[phone.opened.index(first) + 1]
            self.assertEqual((first["focus"], first["traced"], second["focus"], second["traced"]), (focus, True, "normal", False))
            self.assertIn("first field of %s: keyboard %s started its input in the field %s (its first call, getSelectedText) before the field %s opened"
                          % (text, IME, first["mark"], second["mark"]), r.details)
            self.assertIn("second field after %s: " % text + self.BOUND % (second["mark"], 0x1), r.details)
        self.assertEqual(phone.history(), ["x " + self.MOVE[0], "x " + self.MOVE[2]])

    def test_d6f_keeps_the_move_timed_on_the_phone(self):
        phone = Phone()
        self.d6f(phone)
        moves = [c for k, c in phone.events if k == "sh" and "; sleep " in c]
        self.assertEqual(len(moves), 4)
        start = "am start -f 0x10008000 -n taen.audit.helper/taen.audit.FieldActivity --es focus "
        for cmd, text, focus in zip(moves, self.MOVE, ("normal", "password", "normal", "password")):
            m = re.fullmatch(re.escape(start + focus) + r" --es nonce (\S+) --es copy '%s' --ei delay 0 --ez trace true; sleep 1\.0; " % text
                             + re.escape(start + "normal") + r" --es nonce (\S+)", cmd)
            self.assertIsNotNone(m, cmd)
            self.assertNotEqual(m.group(1), m.group(2))
        self.assertEqual(fl.MOVE_ON_AFTER_S, 1.0)


class ClipboardD6(NoWaits):
    """D6 (device_audit.clipboard_check): three copies, each made after field_attached; the history is read whatever the proofs say."""

    BOUND = CopyFields.BOUND

    def d6(self, phone):
        run = make_run(phone)
        run.clipboard_entries = lambda: (setattr(phone, "history_shown", True), phone.history())[1]
        run.close_clipboard = lambda: setattr(phone, "history_shown", False)
        rows = step(run, "D6", lambda: device_audit.clipboard_check(run))
        self.assertEqual(len(rows), 1)
        return rows[0]

    def test_an_unbound_password_field_whose_copy_the_field_before_stored_fails(self):
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        phone.stale_copies = True
        r = self.d6(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("the copy made in a password field is in the history", r.summary)
        self.assertIn("not proven: clip_password copied with the keyboard bound: no proof that the keyboard bound to the password field just opened", " ".join(r.details))
        self.assertEqual(phone.history(), ["x " + dc.CANARIES["clip_normal"], "x " + dc.CANARIES["clip_password"]])  # positive control: the stale field took it

    def test_unbound_and_no_password_copy_stored_is_a_gap(self):
        phone = Phone(binds=lambda n, field: field["focus"] != "password")
        r = self.d6(phone)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("clip_password copied with the keyboard bound: no proof that the keyboard bound to the password field just opened", r.summary)
        self.assertEqual(phone.history(), ["x " + dc.CANARIES["clip_normal"]])  # positive control: the history was read, the normal copy is in it

    def test_bound_and_kept_out_passes_with_a_proof_for_each_copy(self):  # positive control
        phone = Phone()
        r = self.d6(phone)
        self.assertEqual(r.status, "PASS", r.summary)
        copies = [f for f in phone.opened if f["focus"] in ("normal", "password")][:3]
        for key, f in zip(("clip_normal", "clip_sensitive", "clip_password"), copies):
            self.assertIn("%s copied with the keyboard bound: " % key + self.BOUND % (f["mark"], INPUT_TYPES[f["focus"]]), r.details)
        self.assertEqual([f["focus"] for f in copies], ["normal", "normal", "password"])

    def test_bound_and_stored_fails(self):
        phone = Phone()
        phone.leak = True
        r = self.d6(phone)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("the copy flagged sensitive is in the history", r.summary)
        self.assertIn("the copy made in a password field is in the history", r.summary)


class InputStartProof(unittest.TestCase):
    """device_checks.input_start_proof on the helper's log lines as the reference phone wrote them (probe 2026-12-04, logcat threadtime)."""

    IME = "io.github.nazandrake.taen/helium314.keyboard.latin.LatinIME"
    LOG = ["12-04 14:52:27.246 15803 15803 I AuditHelper: field opened password.1796388748056191.4",
           "12-04 14:52:27.276 15803 15803 I AuditHelper: clip set, sensitive=false",
           "12-04 14:52:27.430 15803 15803 I AuditHelper: keyboard call getSelectedText in field password.1796388748056191.4 by io.github.nazandrake.taen/helium314.keyboard.latin.LatinIME",
           "12-04 14:52:28.300 15803 15803 I AuditHelper: field opened normal.1796388748056197.1004"]
    FIRST, SECOND = "password.1796388748056191.4", "normal.1796388748056197.1004"

    def test_the_own_line_before_the_next_field_is_the_proof(self):
        self.assertEqual(dc.input_start_proof(self.LOG, self.FIRST, self.IME, self.SECOND),
                         "keyboard %s started its input in the field %s (its first call, getSelectedText) before the field %s opened" % (self.IME, self.FIRST, self.SECOND))

    def test_a_line_of_another_field_is_stale(self):
        self.assertIsNotNone(dc.input_start_proof(self.LOG, self.FIRST, self.IME, self.SECOND))  # positive control
        self.assertIsNone(dc.input_start_proof(self.LOG, "password.1796388748056191.3", self.IME, self.SECOND))  # the field before's mark
        self.assertIsNone(dc.input_start_proof(self.LOG, "password.1796388748056191", self.IME, self.SECOND))  # a mark the line only starts with
        longer = [l.replace(self.FIRST + " by", self.FIRST + "0 by") for l in self.LOG]
        self.assertIsNone(dc.input_start_proof(longer, self.FIRST, self.IME, self.SECOND))  # a line of a field whose mark only starts like this one

    def test_a_call_after_the_next_field_opened_is_no_proof(self):
        late = [self.LOG[0], self.LOG[1], self.LOG[3], self.LOG[2]]
        self.assertIsNone(dc.input_start_proof(late, self.FIRST, self.IME, self.SECOND))

    def test_another_keyboard_is_no_proof(self):
        other = [l.replace(" by " + self.IME, " by com.android.inputmethod.latin/.LatinIME") for l in self.LOG]
        self.assertIsNone(dc.input_start_proof(other, self.FIRST, self.IME, self.SECOND))

    def test_without_the_next_fields_line_no_order_is_read(self):
        self.assertIsNone(dc.input_start_proof(self.LOG[:3], self.FIRST, self.IME, self.SECOND))
        self.assertIsNone(dc.input_start_proof(self.LOG, self.FIRST, self.IME, "normal.1796388748056197.1005"))

    def test_empty_values_prove_nothing(self):
        self.assertIsNone(dc.input_start_proof(self.LOG, "", self.IME, self.SECOND))
        self.assertIsNone(dc.input_start_proof(self.LOG, self.FIRST, "", self.SECOND))
        self.assertIsNone(dc.input_start_proof(self.LOG, self.FIRST, self.IME, ""))
        self.assertIsNone(dc.input_start_proof([], self.FIRST, self.IME, self.SECOND))
        blank = ["I AuditHelper: keyboard call getSelectedText in field  by " + self.IME, "I AuditHelper: keyboard call getSelectedText in field %s by " % self.FIRST, self.LOG[3]]
        self.assertIsNone(dc.input_start_proof(blank, "", self.IME, self.SECOND))  # a line without a mark proves no field
        self.assertIsNone(dc.input_start_proof(blank, self.FIRST, "", self.SECOND))  # nor one without the keyboard

    def test_the_helper_writes_the_lines_the_proof_reads(self):
        with open(os.path.join(HERE, "helper", "taen", "audit", "FieldActivity.java")) as f:
            java = f.read()
        self.assertIn('Log.i("AuditHelper", "field opened " + mark);', java)
        self.assertIn('Log.i("AuditHelper", "keyboard call " + method + " in field " + mark + " by " + Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD));', java)
        self.assertIn("new KeyboardTrace(ic, own.substring(FIELD_MARK.length()))", java)
        self.assertLess(java.index('trace = getIntent().getBooleanExtra("trace", false);'), java.index('field("normal", InputType.TYPE_CLASS_TEXT, 0)'))  # set before the fields are made

    def test_the_selftest_plants_each_refusal(self):
        import selftest
        rows = selftest.input_start_checks()
        self.assertEqual((rows[0].ident, rows[0].status), ("T-start", "PASS"), rows[0].summary)
        self.assertIn("control: accepted", rows[0].summary)
        self.assertNotIn("=False", rows[0].summary)
        with mock.patch.object(dc, "input_start_proof", lambda lines, mark, ime, next_mark: "accepted"):  # a proof that refuses nothing
            self.assertEqual(selftest.input_start_checks()[0].status, "FAIL")


if __name__ == "__main__":
    unittest.main()
