/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): only `removeFromParent`
 * is carried over from Fulguris's `ViewExtensions.kt` (the tab uses
 * it when its render process dies). `canScrollVertically` and
 * `reorderInParent` are not used by the fork (the toolbar hide/show
 * code that needed them is dropped).
 */

package com.dreamsofts.neodm.fulguris.extensions

import android.view.View
import android.view.ViewGroup

/**
 * Removes a view from its parent if it has one.
 * WARNING: This may not set this parent to null instantly if you are using animateLayoutChanges.
 */
fun View.removeFromParent() : ViewGroup? {
        val vg = (parent as? ViewGroup)
        vg?.removeView(this)
        return vg
}
