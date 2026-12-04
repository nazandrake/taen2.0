"""Result model and the one report of the leak audit (static and device checks, planted-failure proofs)."""
import json
import os
import time

PASS, FAIL, GAP, INFO = "PASS", "FAIL", "GAP", "INFO"
NEEDS_USB = "needs USB: switches Wi-Fi off"  # summary of a network check that was not run over adb on Wi-Fi

# The only device GAPs a release may pass with (BUILDING.md section 9): (id, start of the summary). Any other device GAP, such as a privacy check without its
# binding proof (D6, D6b-D6f, D7, D7o), makes the run exit 1 (Store.gap_gate_line).
ACCEPTED_GAPS = (
    ("V0", "no model directory"),  # the voice checks on a machine without the voice model
    ("D3r", "not run: the release build is not debuggable"),  # run-as cannot read a non-debuggable app's data; the audit twin's D3 and D13b cover the same code
    ("D1", NEEDS_USB), ("T-D1", NEEDS_USB), ("D1r", NEEDS_USB),  # network over adb on Wi-Fi: only with the static proof on the same APK (Store.network_proof)
)
NETWORK_IDS = ("D1", "T-D1", "D1r")  # the rows above that need that proof; gap_accepted takes the proof's verdict from Store.network_proof, the one owner
ACCEPTED_GAPS_TEXT = "V0 without the voice model, D3r, D1/T-D1/D1r over Wi-Fi with the static proof"


def gap_accepted(ident, summary, network_proof=False):
    """Whether this device GAP is an accepted one. A network row (NETWORK_IDS) is accepted only when network_proof is True (Store.network_proof)."""
    if not any(ident == i and summary.startswith(s) for i, s in ACCEPTED_GAPS):
        return False
    return network_proof if ident in NETWORK_IDS else True


class Result:
    """One check. status: PASS, FAIL (a leak or a broken invariant), GAP (could not be verified here, named) or INFO (a list, no verdict)."""

    def __init__(self, ident, title, status, summary, details=()):
        self.ident, self.title, self.status, self.summary, self.details = ident, title, status, summary, list(details)

    def as_dict(self):
        return {"id": self.ident, "title": self.title, "status": self.status, "summary": self.summary, "details": self.details}

    def __repr__(self):
        return "%s %s: %s" % (self.ident, self.status, self.summary)


def verdict(ident, title, problems, ok_summary, details=()):
    """PASS when there are no problems, else FAIL listing them."""
    if problems:
        return Result(ident, title, FAIL, "%d problem(s): %s" % (len(problems), "; ".join(problems[:3]) + (" ..." if len(problems) > 3 else "")), list(problems) + list(details))
    return Result(ident, title, PASS, ok_summary, details)


class Store:
    """results.json in the output directory holds the sections (static, device, selftest); report() renders all of them as one markdown file."""

    def __init__(self, out_dir):
        self.out_dir = out_dir
        os.makedirs(out_dir, exist_ok=True)
        self.path = os.path.join(out_dir, "results.json")
        try:
            with open(self.path) as f:
                self.data = json.load(f)
        except (OSError, ValueError):
            self.data = {}

    def put(self, section, results, meta=None):
        self.data[section] = {"time": time.strftime("%Y-%m-%d %H:%M:%S"), "meta": meta or {}, "results": [r.as_dict() for r in results]}
        with open(self.path, "w") as f:
            json.dump(self.data, f, indent=1, ensure_ascii=False)
        self.report()

    def release_may_pass(self):
        """None when no network check is a GAP over Wi-Fi; else whether the static proof holds (see network_proof)."""
        line = self.network_gap_line()
        return None if line is None else "may pass" in line and "may NOT pass" not in line

    def network_gap_ids(self):
        """The ids of D1, T-D1 and D1r that are a Wi-Fi GAP (needs USB) in the device section, in NETWORK_IDS order."""
        gaps = {r["id"] for r in self.data.get("device", {}).get("results", []) if r["status"] == GAP and r["summary"] == NEEDS_USB}
        return [i for i in NETWORK_IDS if i in gaps]

    def network_proof(self):
        """(met, why, sha): a Wi-Fi GAP of D1, T-D1 or D1r is acceptable only when the static checks S1 (no INTERNET permission), S3 and S8 (no network code)
        PASS on the same APK (same sha256) as the device session's release APK. The one owner of that decision (network_gap_line and gap_gate_line use it)."""
        static = self.data.get("static", {})
        status = {r["id"]: r["status"] for r in static.get("results", [])}
        sha = static.get("meta", {}).get("sha256")
        same = bool(sha) and sha == self.data.get("device", {}).get("meta", {}).get("release apk sha256")
        why = ["%s %s" % (i, status.get(i, "missing")) for i in ("S1", "S3", "S8")] + ([] if same else ["static run not on the same APK as the device session"])
        return all(status.get(i) == PASS for i in ("S1", "S3", "S8")) and same, why, sha

    def network_gap_line(self):
        """One line for the report when any of D1, T-D1, D1r is a GAP over adb on Wi-Fi (the ids that are), else None: a release may pass with them only
        with the proof of network_proof."""
        gaps = self.network_gap_ids()
        if not gaps:
            return None
        ids = ", ".join(gaps)
        met, why, sha = self.network_proof()
        if met:
            return ("Network (%s) is GAP over Wi-Fi (%s): static S1, S3 and S8 PASS on the same APK (sha256 %s): "
                    "no INTERNET permission and no network code, so a release may pass with these GAPs." % (ids, "needs USB", sha))
        return "Network (%s) is GAP over Wi-Fi (needs USB) and the static proof is NOT met (%s): a release may NOT pass with these GAPs." % (ids, "; ".join(why))

    def gap_gate_line(self):
        """One line when the device section has a GAP that is not an accepted one (ACCEPTED_GAPS): then a release may not pass. None otherwise."""
        proof = self.network_proof()[0]
        ids = [r["id"] for r in self.data.get("device", {}).get("results", []) if r["status"] == GAP and not gap_accepted(r["id"], r["summary"], proof)]
        if not ids:
            return None
        return "Device check(s) %s are GAP and not among the accepted GAPs (%s): a release may NOT pass." % (", ".join(ids), ACCEPTED_GAPS_TEXT)

    def report(self):
        lines = ["# Taen leak audit report", ""]
        counts = {}
        for section in ("static", "device", "selftest"):
            for r in self.data.get(section, {}).get("results", []):
                counts[(section, r["status"])] = counts.get((section, r["status"]), 0) + 1
        for section, label in (("static", "Static (APK)"), ("device", "Device"), ("selftest", "Planted failures (every check can fail)")):
            sec = self.data.get(section)
            if not sec:
                lines += ["## %s" % label, "", "not run", ""]
                continue
            lines += ["## %s" % label, "", "run %s" % sec["time"], ""]
            for k, v in sec["meta"].items():
                lines.append("- %s: %s" % (k, v))
            lines += ["", "| id | status | check | result |", "|---|---|---|---|"]
            for r in sec["results"]:
                lines.append("| %s | %s | %s | %s |" % (r["id"], r["status"], r["title"], r["summary"].replace("|", "/")))
            lines.append("")
            for r in sec["results"]:
                if r["details"]:
                    lines.append("### %s %s (%s)" % (r["id"], r["title"], r["status"]))
                    lines += ["    " + d for d in r["details"][:80]]
                    if len(r["details"]) > 80:
                        lines.append("    ... %d more lines in results.json" % (len(r["details"]) - 80))
                    lines.append("")
        total = {s: sum(v for (sec, st), v in counts.items() if st == s and sec != "selftest") for s in (PASS, FAIL, GAP, INFO)}
        lines.insert(2, "Totals (static + device): PASS %(PASS)d, FAIL %(FAIL)d, GAP %(GAP)d, INFO %(INFO)d" % total)
        lines.insert(3, "")
        for gap_line in (self.gap_gate_line(), self.network_gap_line()):
            if gap_line:
                lines[4:4] = [gap_line, ""]
        with open(os.path.join(self.out_dir, "leak-audit-report.md"), "w") as f:
            f.write("\n".join(lines) + "\n")
        return total
