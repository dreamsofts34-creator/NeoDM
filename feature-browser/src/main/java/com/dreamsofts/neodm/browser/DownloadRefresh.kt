package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.DownloadEntity

/**
 * The expired-link refresh's info mapping (spec 025 Batch G1, §10 —
 * 1DM's refresh hand-off, re-implemented clean-room).
 *
 * Two directions:
 * - OUT: the referer tab opens with a `DownloadInfo` attached — the
 *   editor pre-fills the OLD folder + filename with the NEW URL
 *   ([buildRefreshInfo]);
 * - IN: the editor's confirm replaces the URL on the SAME row and
 *   resumes ([DownloadCommands.replaceUrlAndResume] — the command
 *   layer owns the write; this file only builds the info).
 *
 * The session itself is `BrowserLinkRefresher` (already built): the
 * engine parks the row at `REFRESHING_LINK` and awaits the next
 * forwarded listener event from the referrer tab; the coordinator in
 * `:app` supplies that flow. This file is the pure mapping between
 * the stored row + the captured download and the editor's input.
 */
object DownloadRefresh {

    /**
     * The editor's input for a refreshed link: the NEW url (the
     * capture) with the OLD row's file name, folder, MIME type and
     * referer — the user sees the same download, new link, and the
     * confirm replaces the URL on the same row instead of enqueuing
     * a second one. The `refreshDownloadId` is what tells the
     * editor's confirm to replace rather than enqueue.
     */
    fun buildRefreshInfo(
        download: DownloadEntity,
        captured: CapturedDownload,
    ): BrowserDownloadInfo {
        val newUrl = captured.url
        val name = download.fileName
        return DownloadInfoBuilder()
            .setUri(newUrl)
            .setFileName(name)
            .setContentType(captured.mimeType ?: download.mimeType)
            .setLength(captured.contentLength ?: download.totalBytes ?: -1L)
            .setUserAgent(captured.userAgent ?: download.userAgent)
            .setReferer(download.referrer)
            .setRefererOriginal(download.refererOriginal)
            .setContentDisposition(captured.contentDisposition)
            .setRefreshDownloadId(download.id)
            // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
            // capture's SW drain rides the editor info — the
            // confirm hands it to the engine, a dismiss closes it.
            .setServiceWorker(captured.swPrepared != null)
            .setPreparedId(captured.swPrepared?.id)
            .setSwPrepared(captured.swPrepared)
            .build()
    }

    /**
     * The editor's input for a refreshed link, from a refresh
     * ATTACHMENT (the session's old info — the host has no row
     * read, so the manual path builds from the attachment the
     * coordinator stored at open time): the NEW url (the capture)
     * with the OLD attachment's file name, folder, MIME type and
     * referer. The `refreshDownloadId` is what tells the editor's
     * confirm to replace rather than enqueue.
     */
    fun buildRefreshInfo(
        info: BrowserDownloadInfo,
        captured: CapturedDownload,
    ): BrowserDownloadInfo {
        return DownloadInfoBuilder()
            .setUri(captured.url)
            .setFileName(info.fileName)
            .setContentType(captured.mimeType ?: info.mimeType)
            .setLength(captured.contentLength ?: info.contentLength)
            .setUserAgent(captured.userAgent ?: info.userAgent)
            .setReferer(info.referer)
            .setRefererOriginal(info.refererOriginal)
            .setContentDisposition(captured.contentDisposition)
            .setRefreshDownloadId(info.refreshDownloadId)
            .setFolder(info.folder)
            // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
            // capture's SW drain rides the editor info — the
            // confirm hands it to the engine, a dismiss closes it.
            .setServiceWorker(captured.swPrepared != null)
            .setPreparedId(captured.swPrepared?.id)
            .setSwPrepared(captured.swPrepared)
            .build()
    }

    /**
     * The referer the refresh opens (§10 `refererAnyForRefresh`):
     * the row's `referrer` first, else its `refererOriginal`. Null
     * when the row carries neither — the refresh has nowhere to
     * open, and the coordinator reports that honestly instead of
     * opening a blank tab.
     */
    fun refererFor(download: DownloadEntity): String? =
        DownloadHandoff.refererAnyForRefresh(download.referrer, download.refererOriginal)

    /**
     * True when the row can be refreshed at all: it has a referer to
     * open AND a stored URL to replace. A row with no referer is a
     * dead end — the "Refresh link" action is hidden for it.
     */
    fun canRefresh(download: DownloadEntity): Boolean =
        refererFor(download) != null && download.url.isNotBlank()
}
