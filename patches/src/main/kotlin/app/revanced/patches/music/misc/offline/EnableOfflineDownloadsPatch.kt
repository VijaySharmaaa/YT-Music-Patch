package app.revanced.patches.music.misc.offline

import app.revanced.patcher.*
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.all.misc.resources.addResources
import app.revanced.patches.all.misc.resources.addResourcesPatch
import app.revanced.patches.music.misc.extension.sharedExtensionPatch
import app.revanced.patches.music.misc.settings.PreferenceScreen
import app.revanced.patches.music.misc.settings.settingsPatch
import app.revanced.patches.shared.misc.settings.preference.SwitchPreference
import app.revanced.patches.shared.misc.settings.preference.ListPreference

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/music/patches/EnableOfflineDownloadsPatch;"

@Suppress("unused")
val enableOfflineDownloadsPatch = bytecodePatch(
    name = "Enable offline downloads",
    description = "Downloads music when sharing a song.",
) {
    dependsOn(
        sharedExtensionPatch,
        settingsPatch,
        addResourcesPatch,
    )

    compatibleWith(
        "com.google.android.apps.youtube.music"(
            "7.29.52",
            "8.10.52",
            "8.37.56",
            "8.40.54",
        ),
    )

    apply {
        addResources("music", "misc.offline.enableOfflineDownloadsPatch")

        PreferenceScreen.MISC.addPreferences(
            SwitchPreference("revanced_music_enable_offline_downloads"),
            ListPreference("revanced_music_download_quality"),
        )

        // Hook MusicActivity.onCreate to init the extension.
        musicActivityOnCreateMethod.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->init(Landroid/app/Activity;)V",
        )

        // Hook both startActivity overloads to intercept share intents.
        musicActivityStartActivityMethod.addInstruction(
            0,
            "invoke-static { p0, p1 }, $EXTENSION_CLASS_DESCRIPTOR->onStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V",
        )

        musicActivityStartActivityBundleMethod.addInstruction(
            0,
            "invoke-static { p0, p1 }, $EXTENSION_CLASS_DESCRIPTOR->onStartActivity(Landroid/app/Activity;Landroid/content/Intent;)V",
        )

        // Hook sideloaded playlist thumbnail to use grid image.
        // phl.I() builds the playlist entity — we intercept the thumbnail assignment.
        // The method calls getThumbnailDetails() on the first track.
        // We replace it with our grid thumbnail if available.
        try {
            val thumbnailMethod = sideloadedPlaylistThumbnailMethodMatch.method
            // After the method gets thumbnailDetails (INVOKE_VIRTUAL getThumbnailDetails),
            // inject our override.
            val instructions = thumbnailMethod.implementation!!.instructions.toList()
            for ((idx, insn) in instructions.withIndex()) {
                if (insn.opcode == com.android.tools.smali.dexlib2.Opcode.INVOKE_VIRTUAL &&
                    insn is com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction &&
                    insn.reference.toString().contains("getThumbnailDetails")
                ) {
                    // After getThumbnailDetails, the result is in a register via MOVE_RESULT_OBJECT.
                    val moveIdx = idx + 1
                    if (instructions[moveIdx].opcode == com.android.tools.smali.dexlib2.Opcode.MOVE_RESULT_OBJECT) {
                        val reg = thumbnailMethod.getInstruction<com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction>(moveIdx).registerA
                        thumbnailMethod.addInstructions(
                            moveIdx + 1,
                            """
                                invoke-static { v$reg }, Lapp/revanced/extension/music/patches/PlaylistThumbnailGrid;->overrideThumbnail(Ljava/lang/Object;)Ljava/lang/Object;
                                move-result-object v$reg
                            """,
                        )
                    }
                    break
                }
            }
        } catch (e: Exception) {
            // Non-fatal — grid thumbnails just won't work.
        }

        // Hook fetchStreams to capture auth headers for playlist API calls.
        spoofFetchStreamsMethod.addInstruction(
            0,
            "invoke-static { p1 }, Lapp/revanced/extension/music/patches/AuthHeaderCapture;->onRequestHeaders(Ljava/util/Map;)V",
        )
    }
}
