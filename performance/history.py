"""Immutable runs, per-scenario approvals and conservative comparison."""
from datetime import datetime, timezone
import json
from pathlib import Path
import sqlite3

from collectors import digest, parse


def encode(value):
    return json.dumps(value, sort_keys=True, allow_nan=False, ensure_ascii=False)


def missing(kind, context):
    required = ["device", "os", "variant", "dataset", "version", "compilation"]
    if kind in ("macro", "instrumentation"):
        required.append("art")
    return [key for key in required if not str(context.get(key) or "").strip()]


def differences(left, right):
    return sorted(key for key in left.keys() | right.keys() if left.get(key) != right.get(key))


def table(before, after):
    yield "| Metric | Baseline | Current | Change |"
    yield "|---|---:|---:|---:|"
    for key, old in sorted(before.items()):
        new = after[key]
        delta = new - old
        if key.endswith("framesOverBudget percent"):
            change = f"{delta:+.2f} pp"
        elif old == 0 or "frameOverrunMs" in key:
            change = f"{delta:+.4g} absolute"
        else:
            change = f"{delta / abs(old):+.2%}"
        label = key.replace("|", "&#124;")
        yield f"| {label} | {old:.6g} | {new:.6g} | {change} |"


class History:
    def __init__(self, home):
        self.home = Path(home)
        self.home.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.db = sqlite3.connect(self.home / "performance.db", timeout=15)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS runs(
                id TEXT PRIMARY KEY, measured TEXT, kind TEXT, context TEXT, metadata TEXT,
                facts TEXT, output TEXT, artifact TEXT);
            CREATE TABLE IF NOT EXISTS results(
                run TEXT, scenario TEXT, metrics TEXT, PRIMARY KEY(run, scenario));
            CREATE INDEX IF NOT EXISTS by_scenario ON results(scenario);
            CREATE TABLE IF NOT EXISTS approvals(
                scenario TEXT, kind TEXT, context TEXT, run TEXT,
                PRIMARY KEY(scenario, kind, context));
        """)

    def rows(self, name=None, run=None, kind=None, context=None):
        filters = {"r.scenario": name, "id": run, "runs.kind": kind, "runs.context": context}
        values = {key: value for key, value in filters.items() if value is not None}
        where = " AND ".join(f"{key}=?" for key in values) or "1"
        order = "approved DESC, " if kind else ""
        limit = "LIMIT 1" if kind else ""
        return self.db.execute(f"""
            SELECT runs.*, scenario, metrics, a.run IS NOT NULL AS approved
            FROM runs JOIN results r ON id = r.run
            LEFT JOIN approvals a USING(scenario, kind, context, run)
            WHERE {where}
            ORDER BY {order} measured DESC, runs.rowid DESC {limit}
        """, tuple(values.values())).fetchall()

    def baseline(self, name, kind, context):
        gaps = missing(kind, context)
        if gaps:
            return None, "history only, missing " + ", ".join(gaps)
        rows = self.rows(name, kind=kind, context=encode(context))
        if rows:
            row = rows[0]
            return row, "approved" if row["approved"] else "recent experiment (unapproved)"
        rows = self.rows(name, kind=kind)
        if rows:
            return None, "incompatible " + ", ".join(differences(json.loads(rows[0]["context"]), context))
        return None, "no matching history"

    def promote(self, run, name=None):
        rows = self.rows(name, run)
        if not rows:
            raise ValueError("Unknown run or scenario")
        with self.db:
            for row in rows:
                gaps = missing(row["kind"], json.loads(row["context"]))
                if gaps:
                    raise ValueError("Incomplete context: " + ", ".join(gaps))
                self.db.execute("INSERT OR REPLACE INTO approvals VALUES(?,?,?,?)",
                                (row["scenario"], row["kind"], row["context"], run))
        return [row["scenario"] for row in rows]

    def record(self, kind, source, context, metadata, attachments=(), expected=None):
        raw = source.read_bytes()
        cases, facts, output = parse(kind, raw)
        if expected and set(cases) != set(expected):
            raise ValueError("Measured scenarios differ from requested selection")
        context = dict(context)
        for key in ("os", "art"):
            if key in facts:
                if key in context and context[key] != facts[key]:
                    raise ValueError(f"Report conflicts with context: {key}")
                context[key] = facts[key]
        measured = datetime.fromtimestamp(source.stat().st_mtime, timezone.utc).isoformat()
        files = {path.name.casefold(): path for path in attachments}
        reserved = {"comparison.md", "source" + source.suffix.casefold()}
        if len(files) != len(attachments) or reserved & files.keys():
            raise ValueError("Duplicate or reserved attachment name")
        identity = [kind, digest(raw), context, metadata, measured,
                    {path.name: digest(path.read_bytes()) for path in attachments}]
        run = digest(encode(identity).encode())[:20]
        directory = self.home / "artifacts" / run
        if self.rows(run=run):
            return run, (directory / "comparison.md").read_text(encoding="utf-8")
        directory.mkdir(parents=True, exist_ok=True)
        artifact = directory / ("source" + source.suffix)
        artifact.write_bytes(raw)
        for path in attachments:
            (directory / path.name).write_bytes(path.read_bytes())
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            if self.rows(run=run):
                return run, (directory / "comparison.md").read_text(encoding="utf-8")
            self.db.execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?)",
                            (run, measured, kind, encode(context), encode(metadata), encode(facts),
                             encode(output), str(artifact.relative_to(self.home))))
            lines = [f"# Run {run}", measured, f"Source: {kind}", f"Context: {encode(context)}", f"Metadata: {encode(metadata)}"]
            for name, metrics in cases.items():
                lines.extend(["", f"## {name}", ""])
                previous, reason = self.baseline(name, kind, context)
                if previous is None:
                    lines.extend([reason, "", "Current metrics: " + encode(metrics)])
                else:
                    lines.extend(self.compare(previous, reason, measured, metadata, facts, output, metrics))
                self.db.execute("INSERT INTO results VALUES(?,?,?)", (run, name, encode(metrics)))
            report = "\n".join(lines) + "\n"
            (directory / "comparison.md").write_text(report, encoding="utf-8")
        return run, report

    @staticmethod
    def compare(previous, reason, measured, metadata, facts, output, metrics):
        old = json.loads(previous["metrics"])
        prior = json.loads(previous["metadata"])
        yield f"Baseline {previous['id']} ({reason}), {previous['measured']}, {prior.get('git', 'unknown revision')}"
        if previous["facts"] != encode(facts):
            yield "Incompatible report fields: " + ", ".join(differences(json.loads(previous["facts"]), facts))
        elif previous["output"] != encode(output):
            yield "OUTPUT MISMATCH: verify correctness before comparing."
        elif old.keys() != metrics.keys():
            yield "Metric set changed: " + ", ".join(sorted(old.keys() ^ metrics.keys()))
        else:
            age = datetime.fromisoformat(measured) - datetime.fromisoformat(previous["measured"])
            if abs(age.total_seconds()) > 30 * 86400:
                yield "Warning: measurements more than 30 days apart."
            if "temperature" in prior and "temperature" in metadata:
                if abs(float(prior["temperature"]) - float(metadata["temperature"])) >= 3:
                    yield "Warning: temperature differs by at least 3 C."
            yield ""
            yield from table(old, metrics)
