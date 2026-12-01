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
 * com.dreamsofts.neodm.fulguris.view.webrtc; unchanged apart from the package.
 */

package com.dreamsofts.neodm.fulguris.view.webrtc

/**
 * A view which specializes in requesting device permissions and resources from the user.
 */
interface WebRtcPermissionsView {
    /**
     * Request the provided permissions from the user, and call back to [onGrant] with true when all
     * the permissions have been granted, or false if one or more was denied.
     *
     * @param permissions the permissions to request.
     * @param onGrant the callback to invoke when the user indicates their intent to grant or deny.
     */
    fun requestPermissions(permissions: Set<String>, onGrant: (Boolean) -> Unit)

    /**
     * Request the provided device resources from the user, and call back to [onGrant] with true
     * when all the permissions have been granted, or false if one or more was denied.
     *
     * @param source the domain from which the request originated.
     * @param resources the device resources being requested.
     * @param onGrant the callback to invoke when the user indicates their intent to grant or deny.
     */
    fun requestResources(source: String, resources: Array<String>, onGrant: (Boolean) -> Unit)
}
