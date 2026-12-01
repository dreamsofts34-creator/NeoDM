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
 * com.dreamsofts.neodm.fulguris.extensions; unchanged apart from the package.
 */

package com.dreamsofts.neodm.fulguris.extensions

import android.Manifest
import android.annotation.TargetApi
import android.os.Build
import android.webkit.PermissionRequest

/**
 * Returns the permissions retrieved from [Manifest.permission] which are required by the requested
 * resources. If none of the resources require a permission, the list will be empty.
 */
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
fun PermissionRequest.requiredPermissions(): Set<String> {
    return resources.flatMap {
        when (it) {
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> listOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.MODIFY_AUDIO_SETTINGS
            )
            PermissionRequest.RESOURCE_MIDI_SYSEX -> emptyList()
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> emptyList()
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> listOf(
                Manifest.permission.CAMERA
            )
            else -> emptyList()
        }
    }.toHashSet()
}
