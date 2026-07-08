package app.revanced.extension.music.patches;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Creates playlists and adds songs via YouTube Music innertube API.
 */
public class PlaylistManager {

    private static final String TAG = "ReVancedPlaylist";
    private static final String YT_API_URL = "https://youtubei.googleapis.com/youtubei/v1/";

    /**
     * Creates a new playlist with the given name and returns the playlist ID.
     * Returns null on failure.
     */
    public static String createPlaylist(String name, java.util.List<String> videoIds) {
        try {
            if (!AuthHeaderCapture.hasAuth()) {
                Log.e(TAG, "No auth headers — user not logged in");
                return null;
            }

            // Step 1: Create empty playlist.
            JSONObject body = buildRequestBody();
            body.put("title", name);
            body.put("privacyStatus", "PRIVATE");

            // Add first batch of video IDs (max ~50 per request).
            if (videoIds != null && !videoIds.isEmpty()) {
                JSONArray ids = new JSONArray();
                int limit = Math.min(videoIds.size(), 50);
                for (int i = 0; i < limit; i++) ids.put(videoIds.get(i));
                body.put("videoIds", ids);
            }

            Log.d(TAG, "Creating playlist: " + name + " with " +
                    (videoIds != null ? videoIds.size() : 0) + " songs");
            Log.d(TAG, "Request body: " + body.toString().substring(0, Math.min(500, body.toString().length())));
            Log.d(TAG, "Auth headers available: " + AuthHeaderCapture.getHeaders().keySet());
            String response = postApi("playlist/create", body);
            if (response == null) return null;

            JSONObject resp = new JSONObject(response);
            String playlistId = resp.optString("playlistId", null);
            if (playlistId == null) {
                Log.e(TAG, "No playlistId in response: " + response.substring(0, Math.min(200, response.length())));
                return null;
            }

            Log.d(TAG, "Created playlist: " + name + " id: " + playlistId);

            // Step 2: Add remaining songs (if more than 50).
            if (videoIds != null && videoIds.size() > 50) {
                for (int i = 50; i < videoIds.size(); i++) {
                    addToPlaylist(playlistId, videoIds.get(i));
                }
            }

            return playlistId;
        } catch (Exception e) {
            Log.e(TAG, "createPlaylist error", e);
            return null;
        }
    }

    public static boolean addToPlaylist(String playlistId, String videoId) {
        try {
            if (!AuthHeaderCapture.hasAuth()) return false;

            JSONObject body = buildRequestBody();
            body.put("playlistId", playlistId);

            JSONArray actions = new JSONArray();
            JSONObject action = new JSONObject();
            action.put("action", "ACTION_ADD_VIDEO");
            action.put("addedVideoId", videoId);
            actions.put(action);
            body.put("actions", actions);

            String response = postApi("browse/edit_playlist", body);
            return response != null;
        } catch (Exception e) {
            Log.e(TAG, "addToPlaylist error", e);
            return false;
        }
    }

    private static JSONObject buildRequestBody() throws Exception {
        JSONObject body = new JSONObject();
        JSONObject context = new JSONObject();
        JSONObject client = new JSONObject();
        // Use ANDROID_MUSIC client to match the app's auth context.
        client.put("clientName", "ANDROID_MUSIC");
        client.put("clientVersion", "8.40.54");
        client.put("androidSdkVersion", 33);
        client.put("hl", "en");
        client.put("gl", "US");
        context.put("client", client);
        body.put("context", context);
        return body;
    }

    private static String postApi(String endpoint, JSONObject body) {
        try {
            String url = YT_API_URL + endpoint;
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Content-Type", "application/json");

            // Apply only essential auth headers (not Content-Encoding or session hashes).
            Map<String, String> headers = AuthHeaderCapture.getHeaders();
            String[] safeHeaders = {"Authorization", "X-Goog-Visitor-Id", "X-GOOG-API-FORMAT-VERSION"};
            for (String key : safeHeaders) {
                String value = headers.get(key);
                if (value != null) {
                    conn.setRequestProperty(key, value);
                }
            }

            byte[] reqBody = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(reqBody.length);
            conn.getOutputStream().write(reqBody);

            int code = conn.getResponseCode();
            if (code != 200) {
                // Log error response body for debugging.
                try {
                    InputStream errStream = conn.getErrorStream();
                    if (errStream != null) {
                        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
                        byte[] errBuf = new byte[4096];
                        int errN;
                        while ((errN = errStream.read(errBuf)) != -1) errBaos.write(errBuf, 0, errN);
                        String errBody = errBaos.toString("UTF-8");
                        Log.e(TAG, endpoint + " HTTP " + code + " error: " + errBody.substring(0, Math.min(500, errBody.length())));
                    }
                } catch (Exception ignored) {}
                conn.disconnect();
                return null;
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            InputStream is = conn.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            conn.disconnect();

            return baos.toString("UTF-8");
        } catch (Exception e) {
            Log.e(TAG, "postApi error for " + endpoint, e);
            return null;
        }
    }
}
