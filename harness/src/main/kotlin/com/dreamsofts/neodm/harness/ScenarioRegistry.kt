package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.ChangeScenarios
import com.dreamsofts.neodm.harness.scenarios.ErrorScenarios
import com.dreamsofts.neodm.harness.scenarios.FaultScenarios
import com.dreamsofts.neodm.harness.scenarios.RangeScenarios
import com.dreamsofts.neodm.harness.scenarios.RedirectChain
import com.dreamsofts.neodm.harness.scenarios.RedirectLoop
import com.dreamsofts.neodm.harness.scenarios.Scenario
import com.dreamsofts.neodm.harness.scenarios.SignedUrl
import com.dreamsofts.neodm.harness.scenarios.NetworkScenarios
import com.dreamsofts.neodm.harness.scenarios.VerifyScenarios

/**
 * Scenario dispatch (research.md Decision 9, FR-007/FR-018): a
 * `Map<String, Scenario>` built from [Scenario] definitions. The router is
 * one lookup — adding a scenario is one `Scenario` entry plus one
 * `SCENARIOS.md` entry (FR-010); the router, server startup, logging and
 * file serving do not change.
 *
 * Names starting with `__harness` are rejected at build time (fail fast),
 * and an unknown name answers `404 {"error":"unknown_scenario",...}` —
 * never a silent fallback to clean behavior.
 */
class ScenarioRegistry private constructor(
    private val byName: Map<String, Scenario>,
) {
    /** All registered scenarios, in registration order. */
    val scenarios: List<Scenario> get() = byName.values.toList()

    fun lookup(name: String): Scenario? = byName[name]

    fun knownNames(): List<String> = byName.keys.toList()

    companion object {
        const val EXPECTED_COUNT = 28

        /**
         * Builds a fresh registry: new handler instances, so per-run state
         * (429/503 counters, generation, connection counter) starts clean
         * on every harness start. [extra] scenarios are appended after the
         * 28 first-list ones (the documented extension pattern, FR-010).
         */
        fun build(extra: List<Scenario> = emptyList()): ScenarioRegistry {
            val all = FIRST_LIST + extra
            val seen = mutableSetOf<String>()
            for (scenario in all) {
                require(!scenario.name.startsWith("__harness")) {
                    "scenario name '${scenario.name}' must not start with __harness (reserved prefix)"
                }
                require(seen.add(scenario.name)) {
                    "duplicate scenario name '${scenario.name}'"
                }
            }
            return ScenarioRegistry(all.associateBy { it.name })
        }

        /** The 28 first-list scenarios (FR-004), in spec order. */
        private val FIRST_LIST: List<Scenario>
            get() = listOf(
                RangeScenarios.rangeOk(),
                RangeScenarios.noRange(),
                FaultScenarios.slow(),
                FaultScenarios.slowRange(),
                FaultScenarios.droppedConnection(),
                FaultScenarios.resetConnection(),
                FaultScenarios.resetOnConnect(),
                ChangeScenarios.midDownloadChange(),
                RangeScenarios.weakEtag(),
                RangeScenarios.http2Only(),
                ChangeScenarios.gzipRange(),
                ChangeScenarios.chunked(),
                RangeScenarios.head405(),
                RangeScenarios.range200(),
                RangeScenarios.outOfRange416(),
                FaultScenarios.truncatedBody(),
                ErrorScenarios.rateLimited429(),
                ErrorScenarios.unavailable503(),
                ErrorScenarios.connectionLimit(),
                ErrorScenarios.forbiddenFirstRequest(),
                ErrorScenarios.forbiddenAllConnections(),
                SignedUrl.signedUrlExpiry(),
                RedirectChain.redirectChain(),
                RedirectLoop.redirectLoop(),
                ErrorScenarios.diskFull(),
                RangeScenarios.wifiMobileSwitch(),
                VerifyScenarios.corruptedByte(),
                NetworkScenarios.captivePortal(),
            )
    }
}
