"""D6 and D6e wait for the keyboard to have started its input in the helper's field, from the keyboard's own state in `dumpsys input_method`, instead of a fixed
number of seconds (a copy that reaches the keyboard before that is judged by the field before). The parser is run on a section of a real dump (reference phone,
Android 12), the wait on a phone that attaches late, never, or is still showing the field of the process before.
Run: python3 -m unittest discover -s tools/leak_audit -p "test_*.py"  (make leak-audit-test)"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_checks as dc  # noqa: E402
import device_flow as fl  # noqa: E402
import device_run as dr  # noqa: E402

# the section of the real dump that names the keyboard's own state (the lines of the other sections are left out)
REAL = """Input method client state for android.view.inputmethod.InputMethodManager@4a1738f:
  mActive=true mBindSequence=1155 mCurId=io.github.nazandrake.taen/helium314.keyboard.latin.LatinIME

Input method service state for helium314.keyboard.latin.LatinIME@32c0897:
  mViewsCreated=true
  mDecorViewVisible=true mDecorViewWasVisible=true mWindowVisible=true mInShowWindow=false
  mToken=android.os.BinderProxy@d0a4587
  mInputBinding=InputBinding{android.os.BinderProxy@78c0b00 / uid 10963 / pid 17338}
  mInputConnection=InputConnectionWrapper{idHash=#3fadf39 mMissingMethods=}
  mInputStarted=true mInputViewStarted=true mCandidatesViewStarted=false
  mInputEditorInfo:
    inputType=0x81 imeOptions=0xc000005 privateImeOptions=null
    actionLabel=null actionId=0
    initialSelStart=0 initialSelEnd=0 initialCapsMode=0x0
    hintText=password label=null
    packageName=taen.audit.helper autofillId=1073741824 fieldId=-1 fieldName=null
    extras=null
    hintLocales=null
    contentMimeTypes=null
  mShowInputRequested=true mLastShowInputRequested=true mShowInputFlags=0x0
Last computed insets:
"""


def dump(pid=17338, input_type="0x81", package="taen.audit.helper", started="true"):
    return (REAL.replace("pid 17338", "pid %d" % pid).replace("inputType=0x81", "inputType=%s" % input_type)
            .replace("packageName=taen.audit.helper", "packageName=%s" % package).replace("mInputStarted=true", "mInputStarted=%s" % started))


class Phone:
    """Answers the commands of field_attached/copy_in_field. `dumps` is what dumpsys input_method says on its 1st, 2nd... call (the last one repeats)."""

    def __init__(self, dumps, pid="17338", copies=True):
        self.dumps, self.pid, self.copies = dumps, pid, copies
        self.cmds, self.dump_calls, self.logs = [], 0, 0

    def sh(self, cmd, timeout=120):
        self.cmds.append(cmd)
        if cmd.startswith("pidof"):
            return self.pid
        if cmd.startswith("dumpsys input_method"):
            text = self.dumps[min(self.dump_calls, len(self.dumps) - 1)]
            self.dump_calls += 1
            return text
        if cmd.startswith("am broadcast") and self.copies:
            self.logs += 1
        return ""

    def adb(self, *args, **kw):
        class Out:
            stdout = ("I AuditHelper: clip set, sensitive=false\n" * self.logs).encode()
        return Out()


def run_with(phone):
    r = dr.Run.__new__(dr.Run)
    r.dev = phone
    r.field = lambda focus, **extras: phone.cmds.append("field %s" % focus)
    return r


class ParserTest(unittest.TestCase):
    def test_a_real_dump_is_read(self):
        self.assertEqual(dc.ime_input_state(REAL), {"started": True, "input_type": 0x81, "package": "taen.audit.helper", "pid": 17338})

    def test_a_dump_without_the_keyboard_section_is_none(self):
        self.assertIsNone(dc.ime_input_state("Current Input Method Manager state:\n  mCurId=x\n"))

    def test_only_the_process_type_and_started_state_of_this_field_count(self):
        state = dc.ime_input_state(REAL)
        self.assertTrue(dc.keyboard_started_in(state, "taen.audit.helper", 17338, 0x81))
        self.assertFalse(dc.keyboard_started_in(state, "taen.audit.helper", 17339, 0x81))  # the field of the process before
        self.assertFalse(dc.keyboard_started_in(state, "taen.audit.helper", 17338, 0x1))  # another input type
        self.assertFalse(dc.keyboard_started_in(state, "other.app", 17338, 0x81))
        self.assertFalse(dc.keyboard_started_in(dc.ime_input_state(dump(started="false")), "taen.audit.helper", 17338, 0x81))
        self.assertFalse(dc.keyboard_started_in(None, "taen.audit.helper", 17338, 0x81))


class WaitTest(unittest.TestCase):
    def setUp(self):
        self.sleeps = []
        self._sleep = dr.time.sleep
        dr.time.sleep = lambda s: self.sleeps.append(s)

    def tearDown(self):
        dr.time.sleep = self._sleep

    def test_it_returns_only_when_the_keyboard_has_started_in_the_new_process(self):
        stale = dump(pid=17000)  # the keyboard is still in the field of the helper process before
        phone = Phone([stale, stale, dump(pid=17338, input_type="0x1", package="taen.audit.helper"), dump()], pid="17338")
        run_with(phone).field_attached("password")
        self.assertEqual(phone.dump_calls, 4)  # waited through the stale state and through the right process with the wrong type
        self.assertIn("am force-stop taen.audit.helper", phone.cmds)  # a new process for each field
        self.assertEqual(phone.cmds.index("field password") > phone.cmds.index("am force-stop taen.audit.helper"), True)

    def test_a_normal_field_is_the_input_type_1(self):
        phone = Phone([dump(input_type="0x1")])
        run_with(phone).field_attached("normal")
        self.assertEqual(phone.dump_calls, 1)

    def test_a_keyboard_that_never_attaches_raises_instead_of_passing(self):
        phone = Phone([dump(pid=17000)])
        real_time = dr.time.time
        clock = iter(range(0, 1000))
        dr.time.time = lambda: next(clock)  # one second per reading: the 20 second limit ends the wait
        try:
            with self.assertRaisesRegex(RuntimeError, "did not start its input"):
                run_with(phone).field_attached("password", timeout=5)
        finally:
            dr.time.time = real_time

    def test_a_helper_without_a_process_raises(self):
        with self.assertRaisesRegex(RuntimeError, "no process"):
            run_with(Phone([dump()], pid="")).field_attached("normal")


class CopyTest(unittest.TestCase):
    def setUp(self):
        self._sleep = dr.time.sleep
        dr.time.sleep = lambda s: None

    def tearDown(self):
        dr.time.sleep = self._sleep

    def test_the_helper_is_told_to_copy_and_has_to_confirm_in_its_log(self):
        phone = Phone([dump()])
        run_with(phone).copy_in_field("abc", sensitive=True)
        self.assertIn("am broadcast -a taen.audit.COPY -p taen.audit.helper --es copy 'abc' --ez sensitive true", phone.cmds)

    def test_no_confirmation_raises_so_the_check_is_a_gap_and_not_a_missing_control(self):
        with self.assertRaisesRegex(RuntimeError, "did not put the text on the clipboard"):
            run_with(Phone([dump()], copies=False)).copy_in_field("abc")


class A11yWaitTest(unittest.TestCase):
    """D7 and D7o read the keyboard's toasts through the helper's accessibility service: they wait for its own "connected" line, not a fixed time."""

    def setUp(self):
        self._log, self._sleep, self._time = fl.helper_log, fl.time.sleep, fl.time.time
        fl.time.sleep = lambda s: None

    def tearDown(self):
        fl.helper_log, fl.time.sleep, fl.time.time = self._log, self._sleep, self._time

    def test_it_returns_when_the_service_has_connected_after_the_mark(self):
        calls = []
        old = ["I AuditHelper: a11y service connected", "I AuditHelper: audit-mark-1"]  # an earlier session's line: before the mark, not this one
        fl.helper_log = lambda run: calls.append(1) or (old if len(calls) < 3 else old + ["I AuditHelper: a11y type=1", "I AuditHelper: a11y service connected"])
        fl.wait_service_connected(None, mark="audit-mark-1")
        self.assertEqual(len(calls), 3)

    def test_a_connected_line_from_before_the_mark_does_not_count(self):
        fl.helper_log = lambda run: ["I AuditHelper: a11y service connected", "I AuditHelper: audit-mark-1"]
        clock = iter(range(0, 1000))
        fl.time.time = lambda: next(clock)
        with self.assertRaisesRegex(RuntimeError, "did not connect"):
            fl.wait_service_connected(None, mark="audit-mark-1", timeout=5)

    def test_a_service_that_never_connects_raises(self):
        fl.helper_log = lambda run: []
        clock = iter(range(0, 1000))
        fl.time.time = lambda: next(clock)
        with self.assertRaisesRegex(RuntimeError, "did not connect"):
            fl.wait_service_connected(None, mark="audit-mark-1", timeout=5)


class CanaryTest(unittest.TestCase):
    def test_no_canary_contains_another_one(self):
        """The history is searched for each canary as a substring: a canary that contains another one (as the race copy once contained the password copy) makes
        the check of the shorter one find the longer one's entry."""
        c = dc.CANARIES
        self.assertEqual([(a, b) for a in c for b in c if a != b and c[a] in c[b]], [])


class RaceVerdictTest(unittest.TestCase):
    pw, ctl = ["qzracesecretx0", "qzracesecretx1"], ["qzracectlx0", "qzracectlx1"]

    def test_clean_history_with_both_controls_has_no_problem(self):
        self.assertEqual(dc.clipboard_race_problems(["x " + self.ctl[0], self.ctl[1]], True, self.pw, self.ctl), [])

    def test_a_password_copy_in_the_history_is_a_problem_and_names_it(self):
        problems = dc.clipboard_race_problems([self.ctl[0], self.ctl[1], "y " + self.pw[1]], True, self.pw, self.ctl)
        self.assertEqual(len(problems), 1)
        self.assertIn(self.pw[1], problems[0])

    def test_a_missing_control_or_an_unshown_history_is_a_problem(self):
        self.assertEqual(len(dc.clipboard_race_problems([self.ctl[0]], True, self.pw, self.ctl)), 1)
        self.assertEqual(len(dc.clipboard_race_problems([], True, self.pw, self.ctl)), 2)
        self.assertEqual(len(dc.clipboard_race_problems([self.ctl[0], self.ctl[1]], False, self.pw, self.ctl)), 1)


if __name__ == "__main__":
    unittest.main()
