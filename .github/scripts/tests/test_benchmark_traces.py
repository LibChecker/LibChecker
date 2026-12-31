"""Keep macrobenchmark section names connected to production trace calls."""
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]


def trace_names(source, call):
    constants = dict(re.findall(r'const val (TRACE_\w+)\s*=\s*"([^"]+)"', source))
    for match in re.finditer(rf'\b(?:{call})\(\s*(?:(TRACE_\w+)\b|"([^"]+)")', source):
        constant, literal = match.groups()
        if literal or constant in constants:
            yield literal or constants[constant]


class BenchmarkTraceTest(unittest.TestCase):
    def test_each_metric_has_a_producer(self):
        metrics = set()
        for path in (ROOT / "macrobenchmark/src/main").rglob("*.kt"):
            source = path.read_text(encoding="utf-8")
            names = list(trace_names(source, "TraceSectionMetric"))
            self.assertEqual(len(names), source.count("TraceSectionMetric("), path)
            metrics.update(names)
        self.assertTrue(metrics)
        # The Android app consumes both source sets of the shared JVM variant.
        sources = ("app/src/main", "shared/src/commonMain", "shared/src/jvmMain", "compat/src/main")
        source = "\n".join(path.read_text(encoding="utf-8") for directory in sources
                           for path in (ROOT / directory).rglob("*.kt"))
        produced = set(trace_names(source, r"trace\w*|begin\w*Section"))
        # Reference kinds are chosen at runtime, not one constant per trace.
        template = re.search(r'return "(LC Reference [^"]*\$typeName)"', source)
        if template and "traceReferenceComputeTypeName(type)" in source:
            for kind in re.findall(r'\b[A-Z_]+ -> "([A-Z_]+)"', source):
                produced.add(template[1].replace("$typeName", kind))
        self.assertFalse(metrics - produced, f"Metrics without producers: {sorted(metrics - produced)}")
