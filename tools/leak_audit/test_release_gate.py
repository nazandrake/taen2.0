"""The release gate of the audit's exit status: a GAP in a device check exits 1 unless it is one of the accepted GAPs (model.ACCEPTED_GAPS); a FAIL always does.
Run: python3 -m unittest discover -s tools/leak_audit -p "test_*.py"  (make leak-audit-test)"""
import os
import sys
import tempfile
import types
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_audit  # noqa: E402
import device_checks as dc  # noqa: E402
import model  # noqa: E402
from model import FAIL, GAP, NEEDS_USB, PASS, Result, Store  # noqa: E402
from test_wifi_audit import load_main  # noqa: E402


def device(results, out=None):
    """Runs `leak_audit device` with these results; returns (exit status, printed lines)."""
    out = out or tempfile.mkdtemp()
    with mock.patch.object(device_audit, "run_all", return_value=(results, {"release apk sha256": "abc"})), mock.patch("builtins.print") as printed:
        status = load_main().main(["device", "--out", out])
    return status, [str(c.args[0]) for c in printed.call_args_list]


class PrivacyRowGap(unittest.TestCase):
    def test_a_gap_in_a_binding_proof_row_exits_1_with_the_line(self):
        status, lines = device([Result("D6", "t", PASS, "ok"), Result("D6e", "t", GAP, "not proven: field of x: no proof")])
        self.assertEqual(status, 1)
        self.assertIn("the release may NOT pass: Device check(s) D6e are GAP and not among the accepted GAPs (V0 without the voice model, D3r, "
                      "D1/T-D1/D1r over Wi-Fi with the static proof): a release may NOT pass.", lines)
        status, lines = device([Result("D6", "t", PASS, "ok"), Result("D6e", "t", PASS, "ok")])  # positive control: the same rows proven
        self.assertEqual(status, 0)
        self.assertFalse(any("may NOT pass" in l for l in lines), lines)

    def test_every_binding_proof_row_and_any_other_device_gap_exits_1(self):
        for ident in ("D6", "D6b", "D6c", "D6d", "D6e", "D6f", "D7", "D7o", "D7o-c", "D2", "D13b", "D15"):
            status, lines = device([Result(ident, "t", GAP, "not proven (1): x")])
            self.assertEqual(status, 1, ident)
            self.assertIn("the release may NOT pass: Device check(s) %s are GAP" % ident, " ".join(lines))


ACCEPTED = [Result("V0", "Voice model for the device checks", GAP, "no model directory (set TAEN_VOICE_MODEL_DIR or run make fetch-voice-model): every voice check is unrun"),
            Result("D3r", "Data at rest (release)", GAP, "not run: the release build is not debuggable, so run-as cannot read its data directory without root"),
            Result("D1", "t", GAP, NEEDS_USB), Result("T-D1", "t", GAP, NEEDS_USB), Result("D1r", "t", GAP, NEEDS_USB), Result("D6e", "t", PASS, "ok")]


class AcceptedGaps(unittest.TestCase):
    def static_proof(self, out):
        Store(out).put("static", [Result(i, "t", PASS, "x") for i in ("S1", "S3", "S8")], {"sha256": "abc"})

    def test_the_accepted_gaps_alone_exit_0(self):
        out = tempfile.mkdtemp()
        self.static_proof(out)
        status, lines = device(ACCEPTED, out)
        self.assertEqual(status, 0, lines)
        self.assertIsNone(Store(out).gap_gate_line())
        self.assertTrue(Store(out).network_gap_line().endswith("so a release may pass with these GAPs."))  # positive control: the network GAPs were read

    def test_a_fail_beside_the_accepted_gaps_exits_1(self):
        out = tempfile.mkdtemp()
        self.static_proof(out)
        self.assertEqual(device(ACCEPTED + [Result("D6c", "t", FAIL, "leak")], out)[0], 1)

    def test_an_accepted_id_with_another_reason_is_not_accepted(self):
        out = tempfile.mkdtemp()
        self.static_proof(out)
        samples = Result("V0", "Voice samples for the device checks", GAP, "no sample directory (TAEN_VOICE_SAMPLES_DIR, tools/voice/prepare_samples.py): every voice check is unrun")
        crashed = Result("D3r", "t", GAP, "could not run: RuntimeError: x")
        for row in (samples, crashed):
            status, lines = device([r for r in ACCEPTED if r.ident != row.ident] + [row], out)
            self.assertEqual(status, 1, row.summary)
            self.assertIn("Device check(s) %s are GAP" % row.ident, " ".join(lines))

    def test_the_accepted_list_is_the_one_place(self):
        self.assertEqual(model.ACCEPTED_GAPS, (("V0", "no model directory"), ("D3r", "not run: the release build is not debuggable"),
                                               ("D1", NEEDS_USB), ("T-D1", NEEDS_USB), ("D1r", NEEDS_USB)))
        for r in ACCEPTED[:5]:
            self.assertTrue(model.gap_accepted(r.ident, r.summary), r.ident)
        self.assertFalse(model.gap_accepted("D6e", "no model directory"))  # an accepted reason under another id

    def test_the_gate_line_is_in_the_report_and_a_later_static_run_reads_it_too(self):
        out = tempfile.mkdtemp()
        self.static_proof(out)
        self.assertEqual(device(ACCEPTED[:5] + [Result("D7", "t", GAP, "not proven (1): x")], out)[0], 1)
        with open(os.path.join(out, "leak-audit-report.md")) as f:
            self.assertIn(Store(out).gap_gate_line(), f.read())
        with mock.patch("static_run.run_all", return_value=[Result(i, "t", PASS, "x") for i in ("S1", "S3", "S8")]), \
                mock.patch("static_run.sha256", return_value="abc"), mock.patch("os.path.exists", return_value=True), mock.patch("builtins.print"):
            self.assertEqual(load_main().main(["static", "--apk", "/x/release.apk", "--out", out, "--no-deps"]), 1)


class EvidenceClasses(unittest.TestCase):
    """Which problems of the *_problems rules are leak evidence (dc.Leak: FAIL even with a binding proof missing) and which a missing proof can explain (GAP)."""

    MISSING = ["field of x: no proof"]

    def status(self, problems):
        return dc.bound_verdict("T", "t", problems, self.MISSING, "ok").status

    def assert_classes(self, rule, good, leaks, others):
        self.assertEqual(rule(**good), [])  # positive control: the clean data
        self.assertEqual(self.status(rule(**good)), GAP)
        for name, change in leaks.items():
            self.assertEqual(self.status(rule(**dict(good, **change))), FAIL, name)
        for name, change in others.items():
            problems = rule(**dict(good, **change))
            self.assertTrue(problems, name)
            self.assertEqual(self.status(problems), GAP, name)

    def test_d6e_and_d6f(self):
        pw, ctl = ["pw0", "pw1"], ["ctl0", "ctl1"]
        self.assert_classes(dc.clipboard_race_problems, dict(history=["ctl0", "ctl1"], history_shown=True, password_canaries=pw, control_canaries=ctl),
                            {"a password copy in the history": dict(history=["ctl0", "ctl1", "x pw1"])},
                            {"a control copy missing": dict(history=["ctl0"]), "history not shown": dict(history_shown=False)})

    def test_d6c(self):
        c = dc.CANARIES["clip_secure"]
        closed = [dict(setting=s, focus=f, start=[], expand_found=True, after=[], after_up=True) for s in ("off", "on") for f in ("password", "webpassword")]
        good = dict(control_has_paste=True, off_has_paste=False, off_strip_up=True, on_keys={k: True for k in dc.NUMBER_PASSWORD_KEYS}, toolbars=closed,
                    control_toolbar=dict(start=[], expand_found=True, after=["Clipboard"]), pinned_copy_shown=True, copied=c, sensitive=True, history=["entry"], canary=c,
                    kept_control=True, never_kept=("pwqzxcanary",))
        self.assert_classes(dc.secure_clipboard_problems, good,
                            {"paste key with the setting off": dict(off_has_paste=True), "toolbar at the start": dict(toolbars=[dict(closed[0], start=["Undo"])]),
                             "toolbar after the expand key": dict(toolbars=[dict(closed[0], after=["Emoji"])]), "the copy not flagged sensitive": dict(sensitive=False),
                             "the copy's flag unreadable": dict(sensitive=None), "the copy in the history": dict(history=["entry", c]),
                             "a never-kept clip in the history": dict(history=["entry", "x pwqzxcanary"])},
                            {"no control paste key": dict(control_has_paste=False), "no strip": dict(off_strip_up=False), "no select all with the setting on":
                             dict(on_keys={"Paste": True, "Clear all text": True}), "another clip copied (its flag is not the copy's)": dict(copied="other", sensitive=False),
                             "history not shown": dict(kept_control=False), "no expand key": dict(toolbars=[dict(closed[0], expand_found=False)])})

    def test_d6d(self):
        c, n = dc.CANARIES["clip_secure_suggest"], dc.CANARIES["clip_suggest"]
        good = dict(control_chip=n, copied=c, sensitive=True, chip_next=None, strip_next=["More keys"], chip_after=None, strip_after=["More keys"], canary=c, control_canary=n)
        self.assert_classes(dc.secure_suggestion_problems, good,
                            {"chip in the next field": dict(chip_next="*" * len(c)), "chip in the later field": dict(chip_after=c), "stars on a strip": dict(strip_after=["More keys", "*" * len(c)]),
                             "the copy on a strip": dict(strip_next=["More keys", c]), "the copy not flagged sensitive": dict(sensitive=False)},
                            {"no control chip": dict(control_chip=None), "no strip in the next field": dict(strip_next=[]), "the copy not made": dict(copied=None, sensitive=None)})

    def test_d6(self):
        class Dev:
            listing = "ls: /data/user/0/p/no_backup: Permission denied"

            def sh(self, cmd):
                return self.listing
        run = types.SimpleNamespace(dev=Dev(), pkg="p")
        proofs = types.SimpleNamespace(missing=self.MISSING, lines=[])
        normal, password = dc.CANARIES["clip_normal"], dc.CANARIES["clip_password"]
        good = dict(found={"clip_normal": True, "clip_sensitive": False, "clip_password": False}, pasted=normal, system_clip="text=" + password)

        def status(**change):
            args = dict(good, **change)
            return device_audit.clip_results(run, args["found"], args["pasted"], args["system_clip"], None, proofs).status
        self.assertEqual(status(), GAP)  # positive control: clean, a proof missing
        self.assertEqual(status(found=dict(good["found"], clip_sensitive=True)), FAIL)
        self.assertEqual(status(found=dict(good["found"], clip_password=True)), FAIL)
        for change in (dict(found=dict(good["found"], clip_normal=False)), dict(pasted=None), dict(system_clip="text=other")):
            self.assertEqual(status(**change), GAP, change)
        run.dev.listing = "base.apk\nfiles"  # another UID could list the private directory
        self.assertEqual(status(), FAIL)

    def test_d7(self):
        self.assert_classes(dc.a11y_warning_problems, dict(needle="A11Y", seen=["toast"], again=[], status_some=["Services: helper"]),
                            {"no first warning": dict(seen=[]), "a repeated warning": dict(again=["toast"]), "no status line": dict(status_some=[])}, {})


class OrderSelftest(unittest.TestCase):
    def test_the_selftest_plants_each_order(self):
        import selftest
        rows = selftest.order_checks()
        self.assertEqual([(r.ident, r.status) for r in rows], [("T-order", "PASS")], [r.summary for r in rows])
        self.assertNotIn("=False", rows[0].summary)
        with mock.patch.object(dc, "bound_verdict", lambda ident, title, problems, missing, ok, details=(): Result(ident, title, GAP if missing else FAIL if problems else PASS, "")):
            self.assertEqual(selftest.order_checks()[0].status, "FAIL")  # the old order (a missing proof first) is caught


if __name__ == "__main__":
    unittest.main()
