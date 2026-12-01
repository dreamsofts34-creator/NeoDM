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
 * com.dreamsofts.neodm.fulguris.utils and ported from Java to Kotlin.
 * The crash-log helpers (writeCrashToStorage / getFolderCrashLogs)
 * were NOT carried over — crash logging is the host app's concern and
 * the core must not write to external storage on its own. Timber calls
 * route to FulgurisLog.
 */

package com.dreamsofts.neodm.fulguris.utils

import android.app.Application
import android.content.res.Resources
import android.os.Bundle
import android.os.Parcel
import android.util.DisplayMetrics
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

object FileUtils {

    /**
     * Use this method to save a bundle to the application storage.
     * This is a blocking call, so it should be used on a worker thread.
     *
     * @param app    the application needed to obtain the file directory.
     * @param bundle the bundle to store in persistent storage.
     * @param name   the name of the file to store the bundle in.
     */
    fun writeBundleToStorage(app: Application, bundle: Bundle, name: String) {
        FulgurisLog.d("writeBundleToStorage: %s", name)
        val outputFile = File(app.filesDir, name)
        var outputStream: FileOutputStream? = null
        try {
            // Overwrite any existing file
            outputStream = FileOutputStream(outputFile)
            val parcel = Parcel.obtain()
            parcel.writeBundle(bundle)
            outputStream.write(parcel.marshall())
            outputStream.flush()
            parcel.recycle()
        } catch (e: Exception) {
            FulgurisLog.e(e, "Unable to write bundle to storage")
        } finally {
            closeQuietly(outputStream)
        }
    }

    /**
     * Use this method to delete the bundle with the specified name.
     * This is a blocking call and should be used within a worker
     * thread unless immediate deletion is necessary.
     *
     * @param app  the application object needed to get the file.
     * @param name the name of the file.
     */
    fun deleteBundleInStorage(app: Application, name: String) {
        FulgurisLog.d("deleteBundleInStorage: %s", name)
        val outputFile = File(app.filesDir, name)
        if (outputFile.exists()) {
            outputFile.delete()
        }
    }

    /**
     * Rename a file from given application storage.
     *
     * @param app  the application object needed to get the file.
     * @param name the name of the file to rename.
     * @param aNewName New file name.
     */
    fun renameBundleInStorage(app: Application, name: String, aNewName: String) {
        FulgurisLog.d("renameBundleInStorage: $name - $aNewName")

        val srcFile = File(app.filesDir, name)
        if (srcFile.exists()) {
            val destFile = File(app.filesDir, aNewName)
            srcFile.renameTo(destFile)
        }
    }

    /**
     * Reads a bundle from the file with the specified
     * name in the persistent storage files directory.
     * This method is a blocking operation.
     *
     * @param app  the application needed to obtain the files directory.
     * @param name the name of the file to read from.
     * @return a valid Bundle loaded using the system class loader
     * or null if the method was unable to read the Bundle from storage.
     */
    fun readBundleFromStorage(app: Application, name: String): Bundle? {
        val inputFile = File(app.filesDir, name)
        var inputStream: FileInputStream? = null
        try {
            inputStream = FileInputStream(inputFile)
            val parcel = Parcel.obtain()
            val data = ByteArray(inputStream.channel.size().toInt())

            //noinspection ResultOfMethodCallIgnored
            inputStream.read(data, 0, data.size)
            parcel.unmarshall(data, 0, data.size)
            parcel.setDataPosition(0)
            val out = parcel.readBundle(app.classLoader)
            parcel.recycle()

            if (out == null) {
                return null
            }

            // Force deserialization by accessing keySet() - can trigger BadParcelableException
            // If this fails, the bundle is unusable; caller should attempt binary recovery
            try {
                out.keySet()
                return out
            } catch (e: Exception) {
                FulgurisLog.w(e, "Bundle deserialization failed for '%s' - may need binary recovery", name)
                return null
            }
        } catch (e: Exception) {
            FulgurisLog.e(e, "Unable to read bundle from storage: %s", name)
        } finally {
            closeQuietly(inputStream)
        }
        return null
    }

    /**
     * Converts megabytes to bytes.
     *
     * @param megaBytes the number of megabytes.
     * @return the converted bytes.
     */
    fun megabytesToBytes(megaBytes: Long): Long {
        return megaBytes * 1024 * 1024
    }

    /**
     * Determine whether there is write access in the given directory. Returns false if a
     * file cannot be created in the directory or if the directory does not exist.
     *
     * @param directory the directory to check for write access
     * @return returns true if the directory can be written to or is in a directory that can
     * be written to. false if there is no write access.
     */
    fun isWriteAccessAvailable(directory: String?): Boolean {
        if (directory.isNullOrEmpty()) {
            return false
        }

        val sFileName = "test"
        val sFileExtension = ".txt"
        var dir = addNecessarySlashes(directory)
        dir = getFirstRealParentDirectory(dir)
        var file = File(dir + sFileName + sFileExtension)
        for (n in 0 until 100) {
            if (!file.exists()) {
                try {
                    if (file.createNewFile()) {
                        //noinspection ResultOfMethodCallIgnored
                        file.delete()
                    }
                    return true
                } catch (ignored: IOException) {
                    return false
                }
            } else {
                file = File(dir + sFileName + '-' + n + sFileExtension)
            }
        }
        return file.canWrite()
    }

    /**
     * Returns the first parent directory of a directory that exists. This is useful
     * for subdirectories that do not exist but their parents do.
     *
     * @param directory the directory to find the first existent parent
     * @return the first existent parent
     */
    private fun getFirstRealParentDirectory(directory: String?): String {
        var dir = directory
        while (true) {
            if (dir.isNullOrEmpty()) {
                return "/"
            }
            dir = addNecessarySlashes(dir)
            val file = File(dir)
            if (!file.isDirectory) {
                val indexSlash = dir.lastIndexOf('/')
                if (indexSlash > 0) {
                    val parent = dir.substring(0, indexSlash)
                    val previousIndex = parent.lastIndexOf('/')
                    if (previousIndex > 0) {
                        dir = parent.substring(0, previousIndex)
                    } else {
                        return "/"
                    }
                } else {
                    return "/"
                }
            } else {
                return dir
            }
        }
    }

    fun addNecessarySlashes(originalPath: String?): String {
        if (originalPath.isNullOrEmpty()) {
            return "/"
        }
        var path = originalPath
        if (path[path.length - 1] != '/') {
            path += '/'
        }
        if (path[0] != '/') {
            path = "/$path"
        }
        return path
    }

    /**
     * Converts Density Pixels (DP) to Pixels (PX).
     * (From Fulguris's Utils.java.)
     *
     * @param dp the number of density pixels to convert.
     * @return the number of pixels that the conversion generates.
     */
    fun dpToPx(dp: Float): Int {
        val metrics: DisplayMetrics = Resources.getSystem().displayMetrics
        return (dp * metrics.density + 0.5f).toInt()
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
            // Ignore.
        }
    }
}
