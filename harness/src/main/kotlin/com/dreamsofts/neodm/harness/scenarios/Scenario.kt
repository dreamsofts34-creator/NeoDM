package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult

/**
 * One scenario handler: a pure decision function — given the run context
 * and a request, it returns a [ServeResult] plan. Handlers own any
 * documented per-run state (429/503 first-request counters, the
 * mid-download-change generation, the connection-limit counter); that
 * state lives in the handler instance, which is created fresh on every
 * harness start, so behavior is deterministic per run (FR-015).
 */
typealias ScenarioHandler = (ctx: ServeContext, req: HarnessRequest) -> ServeResult

/**
 * One named, documented server behavior (FR-004, data-model.md §2). The
 * `serverBehavior` / `expectedEngineBehavior` / `usedByPhase` metadata is
 * the source for the `harness/SCENARIOS.md` entry, so code and docs cannot
 * drift silently (enforced by `ScenariosDocTest`).
 */
data class Scenario(
    val name: String,
    val handler: ScenarioHandler,
    val serverBehavior: String,
    val expectedEngineBehavior: String,
    val usedByPhase: String,
)
