package com.dreamsofts.neodm.fulguris.view

/**
 * What the user picked from the long-press menu on a link or image.
 *
 * The forked core reports the press to the host
 * ([com.dreamsofts.neodm.fulguris.FulgurisHost.showLongPressMenu]) and
 * the host applies the chosen action (open / copy / download / share).
 *
 * NeoDM code; not forked from Fulguris.
 */
enum class LongPressAction {
    /** Open the link in a new tab (and switch to it). */
    OPEN_NEW_TAB,
    /** Open the link in a new background tab. */
    OPEN_BACKGROUND_TAB,
    /** Copy the link URL to the clipboard. */
    COPY_LINK,
    /** Download the link target. */
    DOWNLOAD_LINK,
    /** Download the image. */
    DOWNLOAD_IMAGE,
    /** Open the image in a new tab. */
    OPEN_IMAGE,
    /** Copy the image URL to the clipboard. */
    COPY_IMAGE_URL,
    /** Share the link URL. */
    SHARE_LINK
}
