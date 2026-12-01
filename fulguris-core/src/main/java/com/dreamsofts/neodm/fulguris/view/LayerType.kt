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
 * com.dreamsofts.neodm.fulguris.view; the IntEnum base (Fulguris's
 * preferences framework) is dropped — the fork maps the enum to
 * View.LAYER_TYPE_* directly.
 */

package com.dreamsofts.neodm.fulguris.view

import android.view.View

/**
 * View layer type as an enum so that we can conveniently use it as a preference.
 */
enum class LayerType(val value: Int) {
    /**
     * The view is rendered normally and is not backed by an off-screen buffer. This is the default behavior.
     * Though in my experience this uses hardware acceleration too.
     */
    None(View.LAYER_TYPE_NONE),
    /**
     * The view is rendered in software into a bitmap.
     */
    Software(View.LAYER_TYPE_SOFTWARE),
    /**
     * The view is rendered in hardware into a hardware texture if the application is hardware accelerated.
     */
    Hardware(View.LAYER_TYPE_HARDWARE)
}
