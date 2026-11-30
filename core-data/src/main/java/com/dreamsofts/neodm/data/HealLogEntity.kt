package com.dreamsofts.neodm.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Ring-buffer health log (data-model.md `heal_log`, `:core-runtime`).
 * Bounded to the newest 500 rows by [HealLogDao] on insert. No URLs,
 * tokens, or cookies in any column — redaction is a write-path rule.
 */
@Entity(tableName = "heal_log")
data class HealLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** Epoch ms. */
    val ts: Long,
    /** e.g. `core-engine`. */
    val module: String,
    /** e.g. `PART_OPEN_FAILED`, `HEALTH_FAILED`. */
    val event: String,
    /** What was observed/done — Phase 1: observation only, e.g. `REPORTED`. */
    val action: String? = null,
    /** e.g. `APP_ALIVE`. */
    val outcome: String? = null,
)
