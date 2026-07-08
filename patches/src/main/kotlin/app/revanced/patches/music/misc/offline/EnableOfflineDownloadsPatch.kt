package app.revanced.patches.music.misc.offline

import app.revanced.patcher.*
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.all.misc.resources.addResources
import app.revanced.patches.all.misc.resources.addResourcesPatch
import app.revanced.patches.music.misc.extension.sharedExtensionPatch
import app.revanced.patches.music.misc.settings.PreferenceScreen
import app.revanced.patches.music.misc.settings.settingsPatch
import app.revanced.patches.shared.misc.settings.preference.SwitchPreference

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

        // Hook fetchStreams to capture auth headers for playlist API calls.
        spoofFetchStreamsMethod.addInstruction(
            0,
            "invoke-static { p1 }, Lapp/revanced/extension/music/patches/AuthHeaderCapture;->onRequestHeaders(Ljava/util/Map;)V",
        )
    }
}
