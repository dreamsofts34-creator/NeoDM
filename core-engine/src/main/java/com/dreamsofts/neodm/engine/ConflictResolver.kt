package com.dreamsofts.neodm.engine

/**
 * Destination-conflict policy (Phase 3.14, T095, FR-3.14-03).
 *
 * When the publish destination already holds a file with the same
 * name, the policy decides what happens — at publish time, never at
 * enqueue (the file may appear while the download is running).
 *
 * - RENAME (default): publish as `name (1).ext` (the existing
 *   `Publisher.resolveCollision` rule).
 * - OVERWRITE: delete the existing file first, then publish under the
 *   original name.
 * - SKIP: fail the row with `FILE_EXISTS` and leave the existing file
 *   untouched — nothing is published, nothing is deleted.
 *
 * Pure: the engine's publish site applies the decision; the decision
 * itself is testable without MediaStore.
 */
object ConflictResolver {

    const val POLICY_RENAME = "RENAME"
    const val POLICY_OVERWRITE = "OVERWRITE"
    const val POLICY_SKIP = "SKIP"

    /** The outcome of applying [policy] to a colliding destination. */
    sealed interface Decision {
        /** Publish under [fileName] (no collision, or rename resolved it). */
        data class PublishAs(val fileName: String) : Decision

        /** Delete the existing file, then publish under [fileName]. */
        data class Overwrite(val fileName: String) : Decision

        /** Fail the row; the existing file is untouched. */
        data class Skip(val reason: String = "FILE_EXISTS") : Decision
    }

    /**
     * Decides what to do when [fileName] collides.
     *
     * @param policy the effective policy (row override, else the global
     *   `conflictPolicy` setting; unknown values behave as RENAME).
     * @param fileName the name the download would publish as.
     * @param resolvedName the name [Publisher.resolveCollision] returns
     *   for [fileName] — equal to [fileName] when there is no collision.
     */
    fun decide(policy: String?, fileName: String, resolvedName: String): Decision {
        if (resolvedName == fileName) return Decision.PublishAs(fileName)
        return when (policy?.uppercase()) {
            POLICY_OVERWRITE -> Decision.Overwrite(fileName)
            POLICY_SKIP -> Decision.Skip()
            else -> Decision.PublishAs(resolvedName)
        }
    }

    /** True when [policy] is a known policy value. */
    fun isKnown(policy: String?): Boolean =
        policy?.uppercase() in setOf(POLICY_RENAME, POLICY_OVERWRITE, POLICY_SKIP)
}
