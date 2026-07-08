package app.revanced.extension.music.patches;

import android.util.Log;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Captures auth headers from the app's network requests for reuse in playlist API calls.
 */
@SuppressWarnings("unused")
public class AuthHeaderCapture {

    private static final String TAG = "ReVancedAuth";
    private static volatile Map<String, String> capturedHeaders = Collections.emptyMap();

    /**
     * Injection point. Called when the app makes innertube requests.
     * Captures Authorization and other headers for later use.
     */
    public static void onRequestHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return;

        String auth = headers.get("Authorization");
        if (auth != null && !auth.isEmpty()) {
            capturedHeaders = new HashMap<>(headers);
            Log.d(TAG, "Auth headers captured. Keys: " + headers.keySet());
        }
    }

    /**
     * Returns captured auth headers, or empty map if none captured.
     */
    public static Map<String, String> getHeaders() {
        return capturedHeaders;
    }

    /**
     * Returns the Authorization header value, or null.
     */
    public static String getAuthToken() {
        return capturedHeaders.get("Authorization");
    }

    public static boolean hasAuth() {
        return !capturedHeaders.isEmpty() && capturedHeaders.containsKey("Authorization");
    }
}
