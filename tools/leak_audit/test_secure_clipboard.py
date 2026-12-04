"""D6c and D6d since 2.0.10: a password field never shows the toolbar, so the copy that the audit makes there is made with the Copy key the user pinned to the strip.
The decision function, the reading of the keyboard's keys and the steps that drive the phone, with a fake phone.
Run: python3 -m unittest discover -s tools/leak_audit -p "test_*.py"  (make leak-audit-test)"""
import os
import sys
import types
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import device_checks as dc  # noqa: E402
import device_flow as fl  # noqa: E402
import device_run as dr  # noqa: E402
import selftest  # noqa: E402

CANARY = dc.CANARIES["clip_secure"]
PKG = "io.github.nazandrake.taen"


def toolbars(**change):
    rows = [dict(setting=s, focus=f, start=[], expand_found=True, after=[], after_up=True) for s in ("off", "on") for f in fl.PASSWORD_FOCUSES]
    return [dict(r, **change) if (r["setting"], r["focus"]) == ("on", "webpassword") else r for r in rows]


def good(**change):
    args = dict(control_has_paste=True, off_has_paste=False, off_strip_up=True, on_keys={k: True for k in dc.NUMBER_PASSWORD_KEYS}, toolbars=toolbars(),
                control_toolbar=dict(start=[], expand_found=True, after=["Clipboard"]), pinned_copy_shown=True, copied=CANARY, sensitive=True,
                history=["clip entry"], canary=CANARY, kept_control=True)
    args.update(change)
    return args


class SecureClipboardProblems(unittest.TestCase):
    def test_the_clean_data_have_no_problem(self):
        self.assertEqual(dc.secure_clipboard_problems(**good()), [])

    def test_the_four_password_variations_are_all_looked_at(self):
        self.assertEqual(fl.PASSWORD_FOCUSES, ("password", "numberpassword", "visiblepassword", "webpassword"))
        self.assertEqual({(t["setting"], t["focus"]) for t in toolbars()}, {(s, f) for s in ("off", "on") for f in fl.PASSWORD_FOCUSES})

    def test_toolbar_keys_at_the_start_of_a_password_field(self):
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(start=["Clipboard", "Undo"])))
        self.assertEqual(p, ["toolbar keys ['Clipboard', 'Undo'] shown in a webpassword field, clipboard keys on when the field started"])

    def test_toolbar_keys_after_the_expand_key_of_a_password_field(self):
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(after=["Emoji"])))
        self.assertEqual(p, ["toolbar keys ['Emoji'] shown in a webpassword field, clipboard keys on after a tap on its expand key"])

    def test_the_expand_key_missing_in_a_password_field_is_no_proof_that_the_keyboard_was_there(self):  # 2.0.10 measured: every password variation shows it; none means no strip
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(expand_found=False)))
        self.assertEqual(len(p), 1)
        self.assertIn("keyboard's strip was not on the screen in a webpassword field, clipboard keys on when the field started", p[0])

    def test_the_screen_after_the_tap_on_the_expand_key_has_to_show_the_keyboard(self):
        p = dc.secure_clipboard_problems(**good(toolbars=toolbars(after_up=False)))
        self.assertEqual(len(p), 1)
        self.assertIn("keyboard was not on the screen in a webpassword field, clipboard keys on after the tap on its expand key", p[0])

    def test_the_number_password_field_with_the_setting_off_has_to_show_the_keyboard(self):
        p = dc.secure_clipboard_problems(**good(off_strip_up=False))
        self.assertEqual(len(p), 1)
        self.assertIn("keyboard's strip was not on the screen in the number password field with the setting off", p[0])

    def test_no_control_when_the_plain_field_does_not_open_its_toolbar(self):
        for control in (dict(start=[], expand_found=True, after=[]), dict(start=[], expand_found=False, after=["Clipboard"])):
            p = dc.secure_clipboard_problems(**good(control_toolbar=control))
            self.assertEqual(len(p), 1)
            self.assertIn("the check has no positive control", p[0])

    def test_each_key_of_a_number_password_field_with_the_setting_on(self):
        for key in dc.NUMBER_PASSWORD_KEYS:
            keys = {k: k != key for k in dc.NUMBER_PASSWORD_KEYS}
            self.assertEqual(dc.secure_clipboard_problems(**good(on_keys=keys)), ["a number password field has no %r key with the setting on" % key])

    def test_the_pinned_copy_key_has_to_be_on_the_strip(self):
        p = dc.secure_clipboard_problems(**good(pinned_copy_shown=False, copied="old"))
        self.assertIn("the pinned Copy key is not on the strip of the password field with the setting on: the copy could not be made", p)

    def test_the_copy_is_flagged_sensitive_and_not_kept(self):
        self.assertEqual(dc.secure_clipboard_problems(**good(sensitive=False)), ["the copy made in a password field is not flagged sensitive (flag False)"])
        self.assertEqual(dc.secure_clipboard_problems(**good(sensitive=None)), ["the copy made in a password field is not flagged sensitive (flag None)"])
        p = dc.secure_clipboard_problems(**good(history=["clip entry", CANARY]))
        self.assertEqual(len(p), 1)
        self.assertIn("is in the history", p[0])

    def test_the_selftest_plants_each_failure(self):
        rows = selftest.secure_clipboard_checks()
        self.assertEqual(rows[0].status, "PASS", rows[0].summary)
        self.assertNotIn("=False", rows[0].summary)


def node(desc="", text="", cls="ImageButton", pkg=PKG, bounds=(0, 0, 100, 100), clickable=False):
    x1, y1, x2, y2 = bounds
    return {"desc": desc, "text": text, "class": cls, "pkg": pkg, "id": "", "bounds": bounds, "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2, "clickable": clickable, "checked": "",
            "password": False}


PROOF = "bound (fake)"


class FakePhone:
    """What the keyboard shows (`screen`, a list of nodes), the taps and the helper fields that were opened, in order. The keyboard is always bound to the field
    opened last (bound_proof, which Proofs.nodes reads); the binding itself, and readings without it, are tested in test_field_binding."""

    def __init__(self, screen=()):
        self.screen = list(screen)
        self.events = []
        self.dev = self
        self.pkg = PKG

    def nodes(self, windows=False):
        return list(self.screen)

    def bound_proof(self):
        return PROOF

    def tap(self, x, y):
        self.events.append(("tap", x, y))

    def sh(self, cmd, timeout=120):
        self.events.append(("sh", cmd))
        return ""

    def field(self, focus="normal", **extras):
        self.events.append(("field", focus, extras))

    def toolbar_open(self):
        self.events.append(("toolbar_open",))

    def read_system_clip_flag(self):
        return CANARY, True

    def type_keys(self, layout, text):
        self.events.append(("type", text))


class KeysOfTheKeyboard(unittest.TestCase):
    def test_the_paste_chip_is_no_key(self):  # found on 2.0.10: a fresh copy shows the chip in a password field, with the setting off too
        chip = node("Paste", "Paste", cls="TextView")
        self.assertIsNone(fl.keyboard_key(FakePhone([chip]), "Paste"))
        key = node("Paste", bounds=(10, 20, 30, 40))
        self.assertEqual(fl.keyboard_key(FakePhone([chip, key]), "Paste")["bounds"], (10, 20, 30, 40))  # positive control: the key is found beside the chip

    def test_a_key_of_the_helper_is_no_key_of_the_keyboard(self):
        self.assertIsNone(fl.keyboard_key(FakePhone([node("Copy", pkg="taen.audit.helper")]), "Copy"))

    def test_the_toolbar_only_keys_are_listed_in_one_order(self):
        phone = FakePhone([node("Undo"), node("Voice input"), node("Select all"), node("Clipboard"), node("Settings", pkg="taen.audit.helper")])
        self.assertEqual(fl.toolbar_keys_shown(phone), ["Clipboard", "Undo"])  # voice and select all are no toolbar-only keys; a helper node is not the keyboard's


class StepsOnThePhone(unittest.TestCase):
    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None

    def tearDown(self):
        fl.time.sleep = self._sleep

    def test_a_password_field_starts_after_a_field_that_left_the_toolbar_open_and_is_not_normalized(self):
        phone = FakePhone([node("More keys", bounds=(0, 0, 100, 100))])
        state = fl.expand_state(phone, "webpassword", "on", normalize=False)
        order = [e for e in phone.events if e[0] in ("field", "toolbar_open", "tap")]
        self.assertEqual(order, [("field", "normal", {}), ("toolbar_open",), ("field", "webpassword", {"normalize": False}), ("tap", 50, 50)])
        self.assertEqual(state, {"setting": "on", "focus": "webpassword", "start": [], "expand_found": True, "after": [], "after_up": True, "proof": PROOF})

    def test_toolbar_keys_on_the_screen_are_reported_at_both_moments(self):
        phone = FakePhone([node("More keys"), node("Clipboard")])
        self.assertEqual(fl.expand_state(phone, "password")["start"], ["Clipboard"])
        self.assertEqual(fl.expand_state(phone, "password")["after"], ["Clipboard"])

    def test_the_start_and_the_expand_key_are_read_from_one_screen(self):  # a keyboard that comes up after the first look must not give an empty start and a found key
        phone = FakePhone([])
        screens = [[], [node("More keys", bounds=(0, 0, 100, 100)), node("Undo")], [node("More keys")]]
        phone.nodes = lambda windows=False: screens.pop(0) if len(screens) > 1 else screens[0]
        state = fl.expand_state(phone, "password")
        self.assertEqual((state["start"], state["expand_found"]), ([], False))  # both from the empty first screen
        later = FakePhone([node("More keys", bounds=(0, 0, 100, 100)), node("Undo")])
        self.assertEqual((fl.expand_state(later, "password")["start"], fl.expand_state(later, "password")["expand_found"]), (["Undo"], True))  # control: one screen with both

    def test_the_screen_after_the_tap_is_checked_for_the_keyboard_strip(self):  # the strip with its expand key, not just any text of the keyboard window
        for after in ([], [node("Voice input")]):
            phone = FakePhone([node("More keys", bounds=(0, 0, 100, 100))])
            screens = [[node("More keys", bounds=(0, 0, 100, 100))], after]
            phone.nodes = lambda windows=False: screens.pop(0) if len(screens) > 1 else screens[0]
            self.assertFalse(fl.expand_state(phone, "password")["after_up"], after)
        self.assertTrue(fl.expand_state(FakePhone([node("More keys")]), "password")["after_up"])  # control

    def test_no_expand_key_is_reported_and_nothing_is_tapped(self):
        phone = FakePhone([])
        self.assertFalse(fl.expand_state(phone, "password")["expand_found"])
        self.assertEqual([e for e in phone.events if e[0] == "tap"], [])

    def test_the_pinned_copy_key_is_tapped_and_the_clip_read(self):
        phone = FakePhone([node("Copy", bounds=(900, 1100, 1000, 1200))])
        self.assertEqual(fl.copy_from_password_field(phone, CANARY), (True, CANARY, True))
        self.assertEqual([e for e in phone.events if e[0] in ("field", "type", "tap")], [("field", "password", {}), ("type", CANARY), ("tap", 950, 1150)])

    def test_the_chip_and_the_strip_are_read_from_one_screen(self):  # two dumps could show two moments, a chip and a strip that never were together
        chip = dict(node(text=SECURE_SUGGEST, cls="TextView"), id="clipboard_suggestion_text")
        phone = FakePhone()
        screens = [[chip, node("More keys")], [], []]
        phone.nodes = lambda windows=False: screens.pop(0)
        self.assertEqual(fl.keyboard_view(phone), (SECURE_SUGGEST, [SECURE_SUGGEST, "More keys"], PROOF))
        self.assertEqual(fl.keyboard_view(FakePhone([node("More keys")])), (None, ["More keys"], PROOF))  # control: no chip, strip as is

    def test_without_the_key_nothing_is_tapped_and_the_row_says_so(self):
        phone = FakePhone([])
        self.assertEqual(fl.copy_from_password_field(phone, CANARY)[0], False)
        self.assertEqual([e for e in phone.events if e[0] == "tap"], [])


SUGGEST = dc.CANARIES["clip_suggest"]
SECURE_SUGGEST = dc.CANARIES["clip_secure_suggest"]


class SuggestionPhone(FakePhone):
    """A phone for D6d. The keyboard offers the normal copy as a chip in every normal field of the control. After the password copy (a tap on the Copy key) it offers
    the sensitive text as a chip in the normal fields whose number after the copy is in `leaks` (1 = the field that comes next, 2 = the one after, and so on). In the
    fields whose number is in `down` the keyboard never comes up: the screen shows nothing of it."""

    def __init__(self, leaks=(), down=()):
        super().__init__([node("Copy", bounds=(900, 1100, 1000, 1200)), node("More keys", bounds=(0, 0, 50, 50))])
        self.leaks, self.down = set(leaks), set(down)
        self.copied = False
        self.normal_fields_after_copy = 0
        self.fake_chip = None
        self.up = True

    def tap(self, x, y):
        super().tap(x, y)
        self.copied = True  # the Copy key of the password field's strip is the only thing tapped
        self.normal_fields_after_copy = 0

    def field(self, focus="normal", **extras):
        super().field(focus, **extras)
        if focus != "normal":
            return
        if self.copied:
            self.normal_fields_after_copy += 1
            self.up = self.normal_fields_after_copy not in self.down
            self.fake_chip = SECURE_SUGGEST if self.up and self.normal_fields_after_copy in self.leaks else None
        else:
            self.fake_chip = SUGGEST

    def read_system_clip_flag(self):  # as the real one: it opens the next normal field itself
        self.field("normal", read=True)
        return SECURE_SUGGEST, True

    def nodes(self, windows=False):
        if not self.up:
            return []
        chip = [dict(node(text=self.fake_chip, cls="TextView"), id="clipboard_suggestion_text")] if self.fake_chip else []
        return list(self.screen) + chip


class SecureSuggestionSteps(unittest.TestCase):
    """D6d on a fake phone: the sensitive chip is looked for in the field that comes next after the password copy and in the one after it."""

    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None
        names = ("set_suggest_clipboard", "set_clipboard_secure_fields", "set_pinned_copy_key")
        self._patches = [mock.patch.object(fl, n, lambda *a, **k: None) for n in names]
        for p in self._patches:
            p.start()

    def tearDown(self):
        for p in self._patches:
            p.stop()
        fl.time.sleep = self._sleep

    def run_d6d(self, leaks, down=()):
        return fl.secure_suggestion_check(SuggestionPhone(leaks, down))

    def test_a_chip_only_in_the_first_field_after_the_copy_fails(self):  # the field that read_system_clip_flag opens is the next one
        r = self.run_d6d(leaks=(1,))
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("offered as a clipboard suggestion in the next field", r.summary + " ".join(r.details))

    def test_a_chip_only_in_the_later_field_fails(self):
        self.assertEqual(self.run_d6d(leaks=(2,)).status, "FAIL")

    def test_a_chip_in_both_fields_fails(self):
        self.assertEqual(self.run_d6d(leaks=(1, 2)).status, "FAIL")

    def test_a_keyboard_that_never_comes_up_in_the_fields_after_the_copy_is_no_pass(self):  # an empty reading proves nothing when the keyboard was not on the screen
        for down in ((1, 2), (1,), (2,)):
            r = self.run_d6d(leaks=(), down=down)
            self.assertEqual(r.status, "FAIL", (down, r.summary))
            self.assertIn("strip was not on the screen in the %s field" % ("next" if 1 in down else "later"), r.summary + " ".join(r.details))
            self.assertEqual(r.summary.count("strip was not on the screen"), len(down), down)

    def test_no_chip_in_either_field_passes_with_the_normal_copy_as_control(self):
        r = self.run_d6d(leaks=())
        self.assertEqual(r.status, "PASS", r.summary)
        self.assertIn("normal copy offered as %r" % SUGGEST, r.summary)

    def test_the_password_copy_reads_the_chip_of_the_next_field_before_another_field_opens(self):
        phone = SuggestionPhone(leaks=(1,))
        r = self.run_d6d(leaks=(1,))
        self.assertIn("offered as a clipboard suggestion in the next field (chip %r)" % SECURE_SUGGEST, r.summary)
        self.assertEqual(fl.copy_from_password_field(phone, SECURE_SUGGEST), (True, SECURE_SUGGEST, True))
        self.assertEqual([e[1] for e in phone.events if e[0] == "field"], ["password", "normal"])  # the field of the read and no other
        self.assertEqual(fl.keyboard_view(phone)[0], SECURE_SUGGEST)  # that field, still in front, offers the chip
        clean = SuggestionPhone(leaks=())
        fl.copy_from_password_field(clean, SECURE_SUGGEST)
        self.assertIsNone(fl.keyboard_view(clean)[0])  # positive control: the same reading sees no chip when none is shown


class SecureSuggestionProblems(unittest.TestCase):
    def args(self, **change):
        a = dict(control_chip=SUGGEST, copied=SECURE_SUGGEST, sensitive=True, chip_next=None, strip_next=["More keys"], chip_after=None, strip_after=["More keys"],
                 canary=SECURE_SUGGEST, control_canary=SUGGEST)
        a.update(change)
        return a

    def test_clean_data(self):
        self.assertEqual(dc.secure_suggestion_problems(**self.args()), [])

    def test_each_field_and_each_form_of_the_leak(self):
        stars = "*" * len(SECURE_SUGGEST)
        for change in (dict(chip_next=SECURE_SUGGEST), dict(chip_next=stars), dict(chip_after=SECURE_SUGGEST), dict(chip_after=stars)):
            p = dc.secure_suggestion_problems(**self.args(**change))
            self.assertEqual(len(p), 1, change)
            self.assertIn("offered as a clipboard suggestion in the %s field" % ("next" if "chip_next" in change else "later"), p[0])
        for change in (dict(strip_next=[SECURE_SUGGEST, "More keys"]), dict(strip_next=[stars, "More keys"]), dict(strip_after=[SECURE_SUGGEST, "More keys"]), dict(strip_after=[stars, "More keys"])):
            p = dc.secure_suggestion_problems(**self.args(**change))
            self.assertEqual(len(p), 1, change)
            self.assertIn("is on the strip of the %s field" % ("next" if "strip_next" in change else "later"), p[0])

    def test_the_keyboard_strip_has_to_be_on_the_screen_in_each_field(self):
        for change, where in ((dict(strip_next=[]), "next"), (dict(strip_after=["Clipboard"]), "later"), (dict(strip_next=["Clipboard"], strip_after=[]), "next")):
            p = dc.secure_suggestion_problems(**self.args(**change))
            self.assertIn("the keyboard's strip was not on the screen in the %s field" % where, " ".join(p), change)
        p = dc.secure_suggestion_problems(**self.args(strip_next=[], strip_after=[]))
        self.assertEqual(len(p), 2)

    def test_the_selftest_plants_each_failure(self):
        rows = selftest.secure_suggestion_checks()
        self.assertEqual(rows[0].status, "PASS", rows[0].summary)
        self.assertNotIn("=False", rows[0].summary)


class PasswordFieldKeysPhone(FakePhone):
    """A phone for D6c: the plain number field has a paste key, the number password field has the three keys once the setting is on. With `hide_strip_when_off`
    the keyboard never comes up in the number password field with the setting off."""

    def __init__(self, hide_strip_when_off=False):
        super().__init__()
        self.hide, self.secure_on, self.focus = hide_strip_when_off, False, "normal"

    def field(self, focus="normal", **extras):
        super().field(focus, **extras)
        self.focus = focus

    def nodes(self, windows=False):
        if self.focus == "numberpassword" and not self.secure_on and self.hide:
            return []
        keys = []
        if self.focus == "number" or (self.focus == "numberpassword" and self.secure_on):
            keys = ["Paste"] + (["Select all", "Clear all text"] if self.focus == "numberpassword" else [])
        return [node("More keys")] + [node(k) for k in keys]

    def find(self, text, windows=False, exact=False):
        return node("Close clipboard history") if text == "Close clipboard history" else None

    def clipboard_entries(self):
        return ["x " + dc.CANARIES["clip_normal"]]

    def close_clipboard(self):
        pass


class SecureClipboardSteps(unittest.TestCase):
    """D6c on a fake phone: a missing paste key of the number password field with the setting off counts only when the keyboard was on the screen there."""

    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None
        self.phone = None
        row = dict(start=[], expand_found=True, after=[], after_up=True, proof=PROOF)
        fakes = dict(set_clipboard_secure_fields=lambda run: setattr(self.phone, "secure_on", not self.phone.secure_on), set_pinned_copy_key=lambda *a, **k: None,
                     expand_state=lambda run, focus, setting="", normalize=True, proofs=None: dict(row, after=["Clipboard"]) if focus == "normal" else dict(row, setting=setting, focus=focus),
                     copy_from_password_field=lambda run, text: (True, text, True))
        self._patches = [mock.patch.object(fl, n, f) for n, f in fakes.items()]
        for p in self._patches:
            p.start()

    def tearDown(self):
        for p in self._patches:
            p.stop()
        fl.time.sleep = self._sleep

    def run_d6c(self, hide):
        self.phone = PasswordFieldKeysPhone(hide)
        return fl.secure_clipboard_check(self.phone)

    def test_a_number_password_field_without_the_keyboard_is_no_pass(self):
        r = self.run_d6c(hide=True)
        self.assertEqual(r.status, "FAIL", r.summary)
        self.assertIn("keyboard's strip was not on the screen in the number password field with the setting off", r.summary + " ".join(r.details))

    def test_the_same_steps_with_the_keyboard_up_pass(self):  # positive control
        r = self.run_d6c(hide=False)
        self.assertEqual(r.status, "PASS", r.summary)


class A11yPhone(FakePhone):
    """A phone for D7: the strip is on the screen; the keyboard is bound to the field opened last only when `bound`."""

    def __init__(self, bound=True):
        super().__init__([node("More keys")])
        self.bound = bound

    def bound_proof(self):
        if not self.bound:
            raise dr.UnboundField("no proof that the keyboard bound to the normal field just opened (fake)")
        return PROOF


class WarningSteps(unittest.TestCase):
    """D7 and D7o with the helper's log and the keyboard's screen replaced: a missing warning proves something only when the keyboard was up in the field."""

    NEEDLE = "A11Y"
    STRINGS = {"privacy_a11y_warning": "A11Y: can read", "privacy_overlay_warning": "Overlay warning text of over thirty characters", "privacy_status_a11y_some": "Services: %s",
               "privacy_status_a11y_none": "No services"}

    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None
        self.toasts = []
        self.log_calls = []
        self.status = iter(())
        fakes = dict(strings_value=lambda root, name: self.STRINGS[name], privacy_status_texts=lambda run, needles: next(self.status), helper_mark=lambda run: 0,
                     wait_service_connected=lambda run, mark: None, toasts_since=lambda run, mark, needle: self.toasts.pop(0), helper_log=lambda run: "",
                     lines_since=self.lines_since, overlay_warning_checks=lambda run, needle: [])
        self._patches = [mock.patch.object(fl, n, f) for n, f in fakes.items()]
        for p in self._patches:
            p.start()
        self.phone = None
        self.typed = True

    def tearDown(self):
        for p in self._patches:
            p.stop()
        fl.time.sleep = self._sleep

    def lines_since(self, lines, mark):
        self.log_calls.append(mark)
        return []

    def d7(self, bound):
        self.toasts = [["toast text=A11Y warning"], []]  # the first start warns (control), the second does not
        self.status = iter([["No services"], ["Services: helper"]])
        self.phone = A11yPhone(bound)
        phone = self.phone
        phone.root = "/nowhere"
        return next(r for r in fl.a11y_and_overlay(phone) if r.ident == "D7")

    def test_no_repeat_of_the_warning_counts_only_with_the_keyboard_bound_to_the_second_field(self):
        r = self.d7(bound=False)
        self.assertEqual(r.status, "GAP", r.summary)
        self.assertIn("no proof that the keyboard bound to the normal field just opened", r.summary)
        r = self.d7(bound=True)  # positive control
        self.assertEqual(r.status, "PASS")
        self.assertIn("binding of the second field: " + PROOF, r.details)

    def test_no_pass_without_the_proof_and_what_was_seen_decides_first(self):  # a11y_warning_problems lists what was seen; the missing proof is bound_verdict's
        clean = dc.a11y_warning_problems("A11Y", ["toast"], [], ["Services: helper"])
        self.assertEqual(clean, [])
        self.assertEqual(dc.bound_verdict("D7", "t", clean, ["second field: no proof"], "ok").status, "GAP")
        self.assertEqual(dc.bound_verdict("D7", "t", clean, [], "ok").status, "PASS")  # positive control: the same reading with the proof
        repeat = dc.a11y_warning_problems("A11Y", ["toast"], ["toast again"], ["Services: helper"])
        self.assertEqual(repeat, ["the warning repeated on the second start of input in a normal field (control)"])
        self.assertEqual(dc.bound_verdict("D7", "t", repeat, ["second field: no proof"], "ok").status, "FAIL")
        for seen, status in (([], []), (["toast"], [])):  # no first warning, no status line: seen in readings that need no proof of the second field
            self.assertEqual(dc.bound_verdict("D7", "t", dc.a11y_warning_problems("A11Y", seen, [], status), ["second field: no proof"], "ok").status, "FAIL", (seen, status))

    def test_a_repeat_of_the_warning_still_fails(self):
        self.toasts = [["toast text=A11Y warning"], ["toast text=A11Y warning"]]
        self.status = iter([["No services"], ["Services: helper"]])
        phone = A11yPhone(True)
        phone.root = "/nowhere"
        r = next(r for r in fl.a11y_and_overlay(phone) if r.ident == "D7")
        self.assertEqual(r.status, "FAIL")
        self.assertIn("the warning repeated", r.summary)

    def overlay(self, toasts, typed):
        self.toasts = list(toasts)
        calls = []

        def lines(lines_, mark):
            calls.append(mark)
            if len(calls) == 1:
                return ["a11y type=16 class=android.widget.EditText text=x"] if typed else []
            return ["overlay added"]
        with mock.patch.object(fl, "lines_since", lines), mock.patch.object(fl, "add_untrusted_overlay", lambda run: 1), mock.patch.object(fl, "overlay_warning_checks", self._real_overlay):
            phone = A11yPhone(True)
            return fl.overlay_warning_checks(phone, "overlay needle")

    _real_overlay = staticmethod(fl.overlay_warning_checks)

    def test_a_tap_control_without_an_overlay_counts_only_when_the_taps_reached_the_keyboard(self):
        out = self.overlay([[], ["toast text=overlay needle"]], typed=False)
        self.assertEqual([(r.ident, r.status) for r in out], [("D7o", "GAP")])
        self.assertIn("did not reach the keyboard", out[0].summary)
        out = self.overlay([[], ["toast text=overlay needle"]], typed=True)  # positive control
        self.assertEqual([(r.ident, r.status) for r in out], [("D7o", "PASS")])

    def test_a_warning_without_an_overlay_or_none_with_it_still_fails(self):
        self.assertEqual(self.overlay([["toast text=overlay needle"], ["toast text=overlay needle"]], typed=False)[0].status, "FAIL")
        self.assertEqual(self.overlay([[], []], typed=False)[0].status, "FAIL")  # a real failure is not hidden by the missing control


class PinnedKeysDialog(unittest.TestCase):
    """set_pinned_copy_key on the dialog as it was measured on the reference phone (1080 x 1920): the Copy row is the last one, its switch is the clickable view of the row."""

    def setUp(self):
        self._sleep = fl.time.sleep
        fl.time.sleep = lambda s: None
        self.screen = [node("", "Copy", cls="TextView", bounds=(318, 1686, 816, 1734)),
                       node("", "Select word", cls="TextView", bounds=(318, 1530, 816, 1590)),
                       node("", "", cls="View", bounds=(816, 1644, 972, 1758), clickable=True),  # the switch of the Copy row
                       node("", "", cls="View", bounds=(816, 1488, 972, 1632), clickable=True),  # the switch of the Select word row
                       node("", "OK", cls="TextView", bounds=(856, 1800, 914, 1860)),
                       node("", "Default", cls="TextView", bounds=(630, 1800, 762, 1860))]
        run = types.SimpleNamespace()
        self.dev = FakePhone()
        self.dev.screen = self.screen  # the same list: a swipe changes what the phone shows
        self.dev.texts = lambda: [n["text"] for n in self.screen if n["text"]]
        self.dev.tap_text = lambda text, exact=False, **k: self.dev.events.append(("tap_text", text))
        real_sh = self.dev.sh

        def sh(cmd, timeout=120):  # a swipe in the dialog moves the list rows up by 500 px (the buttons stay)
            real_sh(cmd, timeout)
            if cmd.startswith("input swipe"):
                for i, n in enumerate(self.screen):
                    if n["text"] not in ("OK", "Default"):
                        x1, y1, x2, y2 = n["bounds"]
                        self.screen[i] = dict(n, bounds=(x1, y1 - 500, x2, y2 - 500), cy=n["cy"] - 500)
            return ""
        self.dev.sh = sh
        self.dev.key = lambda k: None
        run.dev = self.dev
        run.settings_home = lambda: self.dev.events.append(("settings_home",))
        run.open_section = lambda name: self.dev.events.append(("open_section", name))
        run.scroll_to = lambda text, **k: self.dev.events.append(("scroll_to", text))
        self.run = run

    def tearDown(self):
        fl.time.sleep = self._sleep

    def test_pinning_taps_the_switch_of_the_copy_row_and_ok(self):
        fl.set_pinned_copy_key(self.run, True)
        taps = [e for e in self.dev.events if e[0] in ("tap", "tap_text")]
        # the Copy row (y 1686-1734 on the first screen) is moved into view by one swipe; its switch, not the neighbour's (cy 1560 - 500), is tapped
        self.assertEqual(taps, [("tap_text", "Select pinned toolbar keys"), ("tap", 894, 1201), ("tap_text", "OK")])
        self.assertIn(("open_section", "Toolbar"), self.dev.events)

    def test_unpinning_takes_the_default_button(self):
        fl.set_pinned_copy_key(self.run, False)
        self.assertEqual([e for e in self.dev.events if e[0] == "tap_text"], [("tap_text", "Select pinned toolbar keys"), ("tap_text", "Default")])
        self.assertEqual([e for e in self.dev.events if e[0] == "tap"], [])

    def test_a_dialog_without_the_copy_row_raises_after_a_bounded_search(self):
        self.screen[:] = [n for n in self.screen if n["text"] != "Copy"]
        with self.assertRaisesRegex(RuntimeError, "Copy key is not in the pinned toolbar keys dialog"):
            fl.set_pinned_copy_key(self.run, True)
        self.assertEqual(len([e for e in self.dev.events if e[0] == "sh"]), 6)  # six swipes, no more


if __name__ == "__main__":
    unittest.main()
