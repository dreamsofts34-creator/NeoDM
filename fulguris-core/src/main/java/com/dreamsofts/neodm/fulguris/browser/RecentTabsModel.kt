package com.dreamsofts.neodm.fulguris.browser

import android.os.Bundle
import java.util.Stack

/**
 * A model that saves [Bundle] and returns the last returned one.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.browser; the `popIfNotEmpty` stack
 * helper is inlined (the original lived in Fulguris's extensions).
 */
class RecentTabsModel {

    val bundleStack: Stack<Bundle> = Stack()

    /**
     * Return the last closed tab as a [Bundle] or null if there is no previously opened tab.
     * Removes the [Bundle] from the queue after returning it.
     */
    fun popLast(): Bundle? = if (bundleStack.isNotEmpty()) bundleStack.pop() else null

    /**
     * Add the [savedBundle] to the queue. The next call to [popLast] will return this [Bundle].
     */
    fun add(savedBundle: Bundle) = bundleStack.add(savedBundle)
}
