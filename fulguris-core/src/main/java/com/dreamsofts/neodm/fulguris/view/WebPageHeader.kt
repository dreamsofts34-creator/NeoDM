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
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.view; unchanged apart from the package
 * and the R import.
 */

package com.dreamsofts.neodm.fulguris.view

import android.content.Context
import android.graphics.Bitmap
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.extensions.createDefaultFavicon
import com.dreamsofts.neodm.fulguris.extensions.pad

/**
 * [WebPageHeader] acts as a container class
 * for the favicon and page title, the information used
 * by the tab adapters to show the tabs to the user.
 * TODO: Add HTML meta theme color?
 *
 * @param newTabTitle the title a fresh tab shows. Normally the
 * `action_new_tab` string resource; a host or a test may supply it
 * directly to avoid a resource lookup.
 */
class WebPageHeader(context: Context, newTabTitle: String? = null) {

    init {
        // TODO: find a way to update default favicon when the theme changed
        if (defaultFavicon == null) {
            defaultFavicon = context.createDefaultFavicon()
        }
    }

    /**
     * Audit A6 (2026-12-03): the default title resolves lazily —
     * the old eager `context.getString(R.string.action_new_tab)`
     * ran at construction, so a missing string (or a
     * resource-less environment) killed tab creation before the
     * WebView even existed, and the tab-creation failure path
     * could never be exercised for the real failure class (a
     * throwing WebView constructor). The first [getTitle] resolves
     * the same string and caches it; a supplied or set title still
     * wins. Behaviour on device is unchanged.
     */
    private val appContext = context.applicationContext
    private var title: String? = newTabTitle

    private var favicon: Bitmap = defaultFavicon!!

    /**
     * True once the page sent a real favicon (spec 021 B-08 — the
     * home-screen shortcut uses the tab's favicon when one arrived,
     * the launcher icon otherwise). Cleared by [resetFavicon].
     */
    var hasCustomFavicon: Boolean = false
        private set

    /**
     * Set the current favicon to a new Bitmap.
     * May be null, if null, the default will be used.
     *
     * @param favicon the potentially null favicon to set.
     */
    fun setFavicon(favicon: Bitmap) {
        this.favicon = favicon.pad()
        hasCustomFavicon = true
    }

    /**
     *
     */
    fun resetFavicon() {
        favicon = defaultFavicon!!
        hasCustomFavicon = false
    }

    /**
     * Gets the current title, which is not null. Can be an empty string.
     *
     * @return the non-null title.
     */
    fun getTitle(): String =
        title ?: appContext.getString(R.string.action_new_tab).also { title = it }

    /**
     * Set the current title to a new title. If the title is null, an empty title will be used.
     *
     * @param title the title to set.
     */
    fun setTitle(title: String) {
        this.title = title
    }

    /**
     * Gets the favicon of the page, which is not null.
     * Either the favicon, or a default icon.
     *
     * @return the favicon or a default if that is not null.
     */
    fun getFavicon(): Bitmap = favicon

    companion object {
        var defaultFavicon: Bitmap? = null
    }

}
