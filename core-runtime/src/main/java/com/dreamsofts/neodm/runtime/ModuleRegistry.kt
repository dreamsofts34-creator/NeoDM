package com.dreamsofts.neodm.runtime

import java.util.concurrent.ConcurrentHashMap

/** Registry of module descriptors (contracts/health.md, FR-039). */
interface ModuleRegistry {
    fun register(descriptor: ModuleDescriptor)
    fun all(): List<ModuleDescriptor>
    fun get(id: String): ModuleDescriptor?

    /**
     * Phase 2.12 (T089, contracts §8.6): the modules that may start
     * under [safeMode] — all of them normally, only the
     * `safeModeEligible` ones in Safe Mode. The Supervisor enforces
     * this list when starting modules; an ineligible module is skipped
     * by design, never started and never counted as a failure.
     */
    fun eligible(safeMode: Boolean): List<ModuleDescriptor> =
        all().filter { !safeMode || it.safeModeEligible }
}

/** In-memory registry; registration happens at app start. */
class InMemoryModuleRegistry : ModuleRegistry {
    private val descriptors = ConcurrentHashMap<String, ModuleDescriptor>()

    override fun register(descriptor: ModuleDescriptor) {
        descriptors[descriptor.id] = descriptor
    }

    override fun all(): List<ModuleDescriptor> = descriptors.values.sortedBy { it.id }

    override fun get(id: String): ModuleDescriptor? = descriptors[id]
}
