package app.revanced.patches.music.misc.offline

import app.revanced.patcher.*
import app.revanced.patcher.patch.BytecodePatchContext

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

// Finds SpoofVideoStreamsPatch.fetchStreams to capture auth headers.
internal val BytecodePatchContext.spoofFetchStreamsMethod by gettingFirstMethodDeclaratively {
    name("fetchStreams")
    definingClass("SpoofVideoStreamsPatch;")
    returnType("V")
    parameterTypes("Ljava/lang/String;", "Ljava/util/Map;")
}
