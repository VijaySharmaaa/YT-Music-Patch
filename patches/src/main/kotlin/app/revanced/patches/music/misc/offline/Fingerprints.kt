package app.revanced.patches.music.misc.offline

import app.revanced.patcher.*
import app.revanced.patcher.patch.BytecodePatchContext
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode

// Finds MusicActivity.onCreate for initialization.
internal val BytecodePatchContext.musicActivityOnCreateMethod by gettingFirstMethodDeclaratively {
    name("onCreate")
    definingClass("MusicActivity;")
    returnType("V")
    parameterTypes("Landroid/os/Bundle;")
}

// Finds MusicActivity.startActivity(Intent) for intercepting share intents.
internal val BytecodePatchContext.musicActivityStartActivityMethod by gettingFirstMethodDeclaratively {
    name("startActivity")
    definingClass("MusicActivity;")
    returnType("V")
    parameterTypes("Landroid/content/Intent;")
}

// Finds MusicActivity.startActivity(Intent, Bundle) overload.
internal val BytecodePatchContext.musicActivityStartActivityBundleMethod by gettingFirstMethodDeclaratively {
    name("startActivity")
    definingClass("MusicActivity;")
    returnType("V")
    parameterTypes("Landroid/content/Intent;", "Landroid/os/Bundle;")
}

// Finds the sideloaded playlist thumbnail method (phl class).
// Located via the string "DefaultSideloadedStore" in the class.
// The method I() takes (pim, budt) and returns btvn — builds the playlist entity.
internal val BytecodePatchContext.sideloadedPlaylistThumbnailMethodMatch by composingFirstMethod(
    "com/google/android/apps/youtube/music/sideloaded/store/DefaultSideloadedStore",
) {
    accessFlags(AccessFlags.PUBLIC, AccessFlags.FINAL)
    returnType("L")
    parameterTypes("L", "L")
    opcodes(
        Opcode.INVOKE_STATIC,
        Opcode.MOVE_RESULT_OBJECT,
        Opcode.IF_EQZ,
        Opcode.INVOKE_VIRTUAL,
        Opcode.MOVE_RESULT_OBJECT,
    )
}

// Finds SpoofVideoStreamsPatch.fetchStreams to capture auth headers.
internal val BytecodePatchContext.spoofFetchStreamsMethod by gettingFirstMethodDeclaratively {
    name("fetchStreams")
    definingClass("SpoofVideoStreamsPatch;")
    returnType("V")
    parameterTypes("Ljava/lang/String;", "Ljava/util/Map;")
}
