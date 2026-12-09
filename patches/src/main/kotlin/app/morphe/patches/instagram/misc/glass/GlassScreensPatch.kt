/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.morphe.patches.instagram.misc.glass

import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patches.instagram.media.surface.videoSurfacePatch
import app.morphe.patches.instagram.misc.extension.enableStatus
import app.morphe.patches.instagram.misc.extension.instagramExtensionPatch
import app.morphe.patches.instagram.misc.extension.requireStatusMethod
import app.morphe.patches.instagram.misc.settings.settingsPatch
import app.morphe.patches.shared.compat.AppCompatibilities

/**
 * Liquid glass on the screens the other glass patches leave alone, one switch for each screen. The first is
 * the bottom sheets and menus (comments, share, a post's menu). See GlassSheets in the extension.
 *
 * The extension finds each screen by the ids Instagram's own code looks it up by, once an activity resumes,
 * and the application-start hook the settings patch already writes is what starts the watching. This patch
 * switches the status method on, so the settings screen offers the switches and the extension acts. Video
 * stays on a TextureView while a switch is on, through [videoSurfacePatch], so a video under the glass comes
 * through the blur. Its category is Fixes, since Interface is at the limit (PatchCategoriesTest); the switches sit on the
 * Layout settings page. Included in the default selection with its switches off.
 */
@Suppress("unused")
val glassScreensPatch = bytecodePatch(
    name = "Glass screens",
    description = "Draws the sheets that come up from the bottom of the screen, like comments, share and a " +
        "post's menu, as frosted glass that blurs the screen behind them (Android 12 and newer). Each screen " +
        "has its own switch, so more can be added. Starts off. Turn them on in HushGram settings > Layout.",
) {
    category("Fixes")
    dependsOn(settingsPatch, instagramExtensionPatch, videoSurfacePatch)
    compatibleWith(*AppCompatibilities.instagram())

    execute {
        requireStatusMethod("glassScreens")
        enableStatus("glassScreens")
    }
}
