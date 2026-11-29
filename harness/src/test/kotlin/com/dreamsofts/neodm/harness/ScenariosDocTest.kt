package com.dreamsofts.neodm.harness

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Registry ↔ `SCENARIOS.md` consistency test (T024, FR-009, SC-006):
 * every scenario registered in [ScenarioRegistry] has a `SCENARIOS.md`
 * entry and vice versa — exactly 28 each, both ways.
 */
class ScenariosDocTest {

    /** Finds `harness/SCENARIOS.md` from the module dir or the repo root. */
    private fun findScenariosMd(): File {
        val candidates = listOf(File("SCENARIOS.md"), File("harness/SCENARIOS.md"))
        return candidates.firstOrNull { it.isFile }
            ?: error("SCENARIOS.md not found (looked in ${candidates.map { it.path }})")
    }

    /** Scenario names documented in SCENARIOS.md (`## <name>` headings). */
    private fun documentedNames(): Set<String> {
        val names = mutableSetOf<String>()
        for (line in findScenariosMd().readLines()) {
            if (line.startsWith("## ")) {
                val heading = line.removePrefix("## ").trim()
                if (heading.matches(Regex("[a-z0-9-]+"))) names.add(heading)
            }
        }
        return names
    }

    @Test
    fun `registry and SCENARIOS-md list exactly the same 28 scenarios`() {
        val registered = ScenarioRegistry.build().knownNames().toSet()
        val documented = documentedNames()
        assertEquals(ScenarioRegistry.EXPECTED_COUNT, registered.size)
        assertEquals(ScenarioRegistry.EXPECTED_COUNT, documented.size)
        assertEquals(
            "registered but not documented: ${registered - documented}",
            registered, documented,
        )
    }
}
