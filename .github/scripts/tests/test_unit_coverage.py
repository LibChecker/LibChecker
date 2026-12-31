import contextlib
import io
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from unit_coverage import changed_lines, require_architecture_tests, summarize_sources


class UnitCoverageTest(unittest.TestCase):
    def test_missing_or_skipped_architecture_gate_fails(self):
        with self.assertRaisesRegex(SystemExit, "productionBoundaries"):
            require_architecture_tests([])
        suite = ET.fromstring("""<testsuite>
            <testcase classname="com.absinthe.libchecker.architecture.ArchitectureTest" name="productionBoundaries">
                <skipped/>
            </testcase>
        </testsuite>""")
        with self.assertRaisesRegex(SystemExit, "productionBoundaries"):
            require_architecture_tests([suite])

    def test_shared_production_changes_use_the_package_relative_path(self):
        diff = """diff --git a/A b/A
+++ b/shared/src/commonMain/kotlin/example/State.kt
@@ -3 +3,2 @@
diff --git a/B b/B
+++ b/shared/src/commonTest/kotlin/example/StateTest.kt
@@ -0,0 +1 @@
diff --git a/C b/C
+++ b/shared/src/jvmMain/kotlin/example/Rows.kt
@@ -0,0 +5 @@
diff --git a/D b/D
+++ b/shared/src/nativeMain/kotlin/example/Rows.kt
@@ -0,0 +9 @@
"""
        self.assertEqual({"example/State.kt": {3, 4}, "example/Rows.kt": {5}}, changed_lines(diff))

    def test_only_added_executable_production_lines_contribute(self):
        changed = changed_lines("""diff --git a/A b/A
+++ b/app/src/main/kotlin/example/A.kt
@@ -1,0 +2,2 @@
@@ -10 +11 @@
@@ -20 +20,0 @@
diff --git a/B b/B
+++ b/app/src/test/kotlin/example/B.kt
@@ -0,0 +1 @@
""")
        self.assertEqual({"example/A.kt": {2, 3, 11}}, changed)
        report = ET.fromstring("""<report><package name="example"><sourcefile name="A.kt">
            <line nr="1" ci="1"/>
            <line nr="2" ci="1" cb="1" mb="1"/>
            <line nr="11" ci="0"/>
        </sourcefile></package></report>""")
        with contextlib.redirect_stdout(io.StringIO()) as output:
            summarize_sources(report, changed)
        self.assertIn("Changed lines | 1/2 (50.0%) | 1/2 (50.0%)", output.getvalue())
        self.assertIn("example | 2/3 (66.7%)", output.getvalue())
