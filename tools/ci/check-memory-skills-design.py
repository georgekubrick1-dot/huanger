#!/usr/bin/env python3
"""Static regression guard for the two locally themed pages; no Gradle/device required."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
UI = ROOT / 'app/src/main/java/ai/xianhuang/agent/ui'


class MemorySkillsDesign(unittest.TestCase):
    def test_both_entries_locally_themed(self):
        for name in ('MemoryScreen.kt', 'SkillsScreen.kt'):
            source = (UI / name).read_text()
            self.assertIn('= ai.xianhuang.agent.ui.xh.XhPage {', source)
            self.assertIn('import ai.xianhuang.agent.ui.xh.XhTabs as SegmentedControl', source)
            self.assertNotIn('import ai.xianhuang.agent.ui.components.SegmentedControl', source)

    def test_destructive_flow_preserved(self):
        source = (UI / 'MemoryScreen.kt').read_text()
        for contract in ('vm::requestClear', 'vm::confirmClear', 'vm::cancelClear',
                         'ui.clearStage == 1', 'MemoryActionIcon(destructive = true)'):
            self.assertIn(contract, source)

    def test_import_flow_and_explanation_preserved(self):
        source = (UI / 'SkillsSection.kt').read_text()
        for contract in ('vm.importSkill(text)', 'skills_import_sub', 'XhType.Title14',
                         'XhType.Body11', 'MemorySkillsGlyph.Chevron'):
            self.assertIn(contract, source)
        self.assertNotIn('RowChevron()', source)

    def test_no_backend_or_color_literals_in_pages(self):
        for name in ('MemoryScreen.kt', 'SkillsScreen.kt', 'SkillsSection.kt'):
            source = (UI / name).read_text()
            self.assertNotIn('Color(0x', source)
            self.assertNotIn('https://', source)


if __name__ == '__main__':
    unittest.main()
