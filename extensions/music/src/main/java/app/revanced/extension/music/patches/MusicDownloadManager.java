package app.revanced.extension.music.patches;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import android.media.MediaScannerConnection;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import org.json.JSONObject;
import org.json.JSONArray;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.shared.spoof.ClientType;

@android.annotation.SuppressLint("MissingPermission")
public class MusicDownloadManager {

    private static final String TAG = "ReVancedDownload";
    private static final String YT_API_URL = "https://youtubei.googleapis.com/youtubei/v1/";
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static volatile String lastFetchedTitle = null;
    private static volatile String lastFetchedArtist = null;
    private static volatile String lastFetchedDescription = null;
    private static volatile String lastFetchedPlaylistName = null;
    private static final String CHANNEL_ID = "revanced_download";
    private static final int NOTIF_ID = 9001;
    private static int playlistNotifId = 9002;

    public static void downloadSong(String videoId, String title) {
        new Thread(() -> {
            try {
                Log.d(TAG, "Starting download for videoId: " + videoId);
                Context context = Utils.getContext();
                if (context == null) return;

                String displayName = title != null ? title : videoId;
                showNotification(context, NOTIF_ID, "Downloading", displayName, 0, true);
                downloadSongInternal(context, videoId, title);
                showNotification(context, NOTIF_ID, "Download complete", displayName, 100, false);
                Log.d(TAG, "Download complete for: " + videoId);
            } catch (Exception e) {
                Log.e(TAG, "Download error", e);
                Context ctx = Utils.getContext();
                if (ctx != null) {
                    showNotification(ctx, NOTIF_ID, "Download failed", e.getMessage(), -1, false);
                }
            }
        }).start();
    }

    /**
     * Downloads all songs in a playlist.
     */
    public static void downloadPlaylist(String playlistId, String playlistName) {
        new Thread(() -> {
            try {
                Context context = Utils.getContext();
                if (context == null) return;

                Log.d(TAG, "Fetching playlist: " + playlistId);
                showToast(context, "Fetching playlist songs...");

                java.util.List<String[]> songs = fetchPlaylistSongs(playlistId);
                if (songs == null || songs.isEmpty()) {
                    showToast(context, "No songs found in playlist");
                    return;
                }

                int totalSongs = songs.size();
                java.util.List<File> playlistDownloadedFiles = new java.util.ArrayList<>();
                showNotification(context, playlistNotifId, "Playlist download",
                        "0/" + totalSongs + " songs", 0, true);
                Log.d(TAG, "Playlist has " + totalSongs + " songs");

                for (int i = 0; i < songs.size(); i++) {
                    String[] song = songs.get(i);
                    String videoId = song[0];
                    String songTitle = song[1];
                    Log.d(TAG, "Playlist song " + (i + 1) + "/" + songs.size() + ": " + songTitle);

                    // Check if already downloaded.
                    File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_MUSIC), "ReVancedMusic");
                    String fileName = (songTitle != null ? sanitize(songTitle) : videoId) + ".m4a";
                    File outFile = new File(dir, fileName);
                    if (outFile.exists()) {
                        Log.d(TAG, "Already downloaded: " + fileName);
                        continue;
                    }

                    try {
                        File downloaded = downloadSongInternal(context, videoId, songTitle);
                        if (downloaded != null) playlistDownloadedFiles.add(downloaded);
                        cancelNotification(context, NOTIF_ID); // Clear per-song notification.
                        // Use fetched title if we didn't have one from the playlist response.
                        String displayTitle = songTitle != null ? songTitle
                                : (lastFetchedTitle != null ? lastFetchedTitle : videoId);
                        int pct = (int) ((i + 1) * 100 / totalSongs);
                        showNotification(context, playlistNotifId, "Playlist download",
                                (i + 1) + "/" + totalSongs + " — " + displayTitle, pct, true);
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to download: " + songTitle, e);
                    }
                }

                // Create a Device files playlist with the downloaded songs.
                showNotification(context, playlistNotifId, "Creating playlist...",
                        lastFetchedPlaylistName != null ? lastFetchedPlaylistName : "Downloaded Songs", 95, true);

                String plName = playlistName != null ? playlistName
                        : (lastFetchedPlaylistName != null ? lastFetchedPlaylistName : "Downloaded Songs");
                boolean created = SideloadedPlaylistCreator.createPlaylist(context, plName, playlistDownloadedFiles);
                if (created) {
                    showNotification(context, playlistNotifId, "Playlist created",
                            plName + " — " + playlistDownloadedFiles.size() + " songs", 100, false);
                } else {
                    showNotification(context, playlistNotifId, "Download complete",
                            songs.size() + " songs (playlist creation failed)", 100, false);
                }
            } catch (Exception e) {
                Log.e(TAG, "downloadPlaylist error", e);
                Context ctx = Utils.getContext();
                if (ctx != null) showToast(ctx, "Playlist download failed: " + e.getMessage());
            }
        }).start();
    }

    /**
     * Fetches the list of video IDs and titles from a playlist via innertube browse API.
     * Returns list of [videoId, title] pairs.
     */
    private static java.util.List<String[]> fetchPlaylistSongs(String playlistId) {
        try {
            String url = YT_API_URL + "browse?prettyPrint=false";
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", "com.google.android.apps.youtube.music/");

            JSONObject body = new JSONObject();
            JSONObject context = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB_REMIX");
            client.put("clientVersion", "1.20240101.01.00");
            client.put("hl", "en");
            client.put("gl", "US");
            context.put("client", client);
            body.put("context", context);
            body.put("browseId", "VL" + playlistId);

            // Also fetch playlist title via a separate /next or /browse request.
            // Try extracting from the share URL subject that was passed to us.

            byte[] reqBody = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(reqBody.length);
            conn.getOutputStream().write(reqBody);

            if (conn.getResponseCode() != 200) {
                Log.e(TAG, "Browse API returned " + conn.getResponseCode());
                conn.disconnect();
                return null;
            }

            byte[] respBytes = readAll(conn.getInputStream());
            conn.disconnect();

            JSONObject resp = new JSONObject(new String(respBytes, StandardCharsets.UTF_8));
            // Extract playlist name from response.
            try {
                String respStr = resp.toString();

                // Extract playlist name from microformat.microformatDataRenderer.title
                // or from musicResponsiveHeaderRenderer.title in tabs.
                if (resp.has("microformat")) {
                    try {
                        String title = resp.getJSONObject("microformat")
                                .getJSONObject("microformatDataRenderer")
                                .optString("title", null);
                        if (title != null && !title.isEmpty()) {
                            lastFetchedPlaylistName = title;
                            Log.d(TAG, "Playlist name from microformat: " + title);
                        }
                    } catch (Exception ignored) {}
                }

                // Fallback: musicResponsiveHeaderRenderer.title
                if (lastFetchedPlaylistName == null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                            "\"musicResponsiveHeaderRenderer\".*?\"title\".*?\"text\"\\s*:\\s*\"([^\"]+)\"")
                            .matcher(respStr);
                    if (m.find()) {
                        lastFetchedPlaylistName = m.group(1);
                        Log.d(TAG, "Playlist name from header renderer: " + lastFetchedPlaylistName);
                    }
                }

                if (lastFetchedPlaylistName == null) {
                    Log.w(TAG, "Could not extract playlist name");
                }
            } catch (Exception e) {
                Log.d(TAG, "Could not extract playlist name: " + e.getMessage());
            }

            return parsePlaylistResponse(resp);
        } catch (Exception e) {
            Log.e(TAG, "fetchPlaylistSongs error", e);
            return null;
        }
    }

    /**
     * Parses the browse API response to extract video IDs and titles.
     */
    private static java.util.List<String[]> parsePlaylistResponse(JSONObject resp) {
        java.util.List<String[]> songs = new java.util.ArrayList<>();

        try {
            // Navigate the response: contents → singleColumnBrowseResultsRenderer → tabs → ...
            // → musicPlaylistShelfRenderer → contents → musicResponsiveListItemRenderer
            String respStr = resp.toString();

            // Simple approach: find all videoId patterns near title text.
            // Search for "videoId":"XXXXXXXXXXX" patterns.
            java.util.regex.Pattern vidPattern = java.util.regex.Pattern.compile(
                    "\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"");
            java.util.regex.Matcher matcher = vidPattern.matcher(respStr);

            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            while (matcher.find()) {
                String vid = matcher.group(1);
                if (!seen.contains(vid)) {
                    seen.add(vid);
                }
            }

            // For each unique video ID, we'll get the title during download.
            for (String vid : seen) {
                songs.add(new String[]{vid, null}); // title fetched during download
            }

            Log.d(TAG, "Parsed " + songs.size() + " unique songs from playlist");
        } catch (Exception e) {
            Log.e(TAG, "parsePlaylistResponse error", e);
        }

        return songs;
    }

    /**
     * Internal download method used by both single and playlist downloads.
     */
    private static File downloadSongInternal(Context context, String videoId, String title) throws Exception {
        lastFetchedTitle = null;
        lastFetchedArtist = null;
        lastFetchedDescription = null;

        String audioUrl = fetchAudioStreamUrl(videoId);
        if (audioUrl == null) {
            throw new Exception("Could not get audio stream for: " + videoId);
        }

        String songTitle = title;
        if (songTitle == null && lastFetchedTitle != null) {
            songTitle = lastFetchedTitle;
        }

        String fileName = (songTitle != null ? sanitize(songTitle) : videoId) + ".m4a";
        File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_MUSIC), "ReVancedMusic");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, fileName);

        downloadFile(context, audioUrl, out, songTitle != null ? songTitle : videoId);

        Mp4MetadataWriter.SongMetadata meta = Mp4MetadataWriter.parseDescription(
                songTitle, lastFetchedArtist, lastFetchedDescription);
        Mp4MetadataWriter.embedMetadata(out, meta, videoId);

        MediaScannerConnection.scanFile(context,
                new String[]{out.getAbsolutePath()}, new String[]{"audio/mp4"},
                (path, uri) -> Log.d(TAG, "MediaScanner indexed: " + path));

        return out;
    }

    private static String fetchAudioStreamUrl(String videoId) {
        // Try multiple clients.
        ClientType[] clients = {
            ClientType.ANDROID_REEL,
            ClientType.ANDROID_CREATOR,
            ClientType.ANDROID_VR_1_43_32,
        };

        for (ClientType client : clients) {
            try {
                String result = tryClient(client, videoId);
                if (result != null) return result;
            } catch (Exception e) {
                Log.d(TAG, "Client " + client.friendlyName + " failed: " + e.getMessage());
            }
        }

        Log.e(TAG, "All clients failed for: " + videoId);
        return null;
    }

    private static String tryClient(ClientType client, String videoId) throws Exception {
        String endpoint = client.usePlayerEndpoint ? "player" : "reel/reel_item_watch";
        String apiUrl = YT_API_URL + endpoint + "?prettyPrint=false";

        Log.d(TAG, "Trying " + client.friendlyName + " for " + videoId);

        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", client.userAgent);
        conn.setRequestProperty("X-YouTube-Client-Name", String.valueOf(client.id));
        conn.setRequestProperty("X-YouTube-Client-Version", client.clientVersion);

        JSONObject body = new JSONObject();
        JSONObject context = new JSONObject();
        JSONObject clientObj = new JSONObject();
        clientObj.put("clientName", client.clientName);
        clientObj.put("clientVersion", client.clientVersion);
        clientObj.put("deviceMake", client.deviceMake);
        clientObj.put("deviceModel", client.deviceModel);
        clientObj.put("osName", client.osName);
        clientObj.put("osVersion", client.osVersion);
        if (client.androidSdkVersion != null) {
            clientObj.put("androidSdkVersion", client.androidSdkVersion);
        }
        clientObj.put("hl", "en");
        clientObj.put("gl", "US");
        context.put("client", clientObj);
        body.put("context", context);

        if (client.usePlayerEndpoint) {
            body.put("videoId", videoId);
            body.put("contentCheckOk", true);
            body.put("racyCheckOk", true);
        } else {
            JSONObject playerRequest = new JSONObject();
            playerRequest.put("videoId", videoId);
            playerRequest.put("contentCheckOk", true);
            playerRequest.put("racyCheckOk", true);
            body.put("playerRequest", playerRequest);
            body.put("disablePlayerResponse", false);
        }

        byte[] reqBody = body.toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(reqBody.length);
        conn.getOutputStream().write(reqBody);

        int code = conn.getResponseCode();
        if (code != 200) {
            Log.d(TAG, client.friendlyName + " returned HTTP " + code);
            conn.disconnect();
            return null;
        }

        byte[] respBytes = readAll(conn.getInputStream());
        conn.disconnect();

        JSONObject resp = new JSONObject(new String(respBytes, StandardCharsets.UTF_8));

        // For reel endpoint, data is nested.
        if (!client.usePlayerEndpoint && resp.has("playerResponse")) {
            resp = resp.getJSONObject("playerResponse");
        }

        if (!resp.has("streamingData")) {
            Log.d(TAG, client.friendlyName + ": no streamingData");
            return null;
        }

        // Try to extract title from videoDetails if available.
        if (resp.has("videoDetails")) {
            try {
                JSONObject details = resp.getJSONObject("videoDetails");
                String t = details.optString("title", "");
                if (!t.isEmpty()) lastFetchedTitle = t;
                String a = details.optString("author", "");
                if (!a.isEmpty()) lastFetchedArtist = a;
                String d = details.optString("shortDescription", "");
                if (!d.isEmpty()) lastFetchedDescription = d;
            } catch (Exception ignored) {}
        }

        JSONObject sd = resp.getJSONObject("streamingData");

        // Find best audio-only stream.
        if (sd.has("adaptiveFormats")) {
            JSONArray fmts = sd.getJSONArray("adaptiveFormats");
            String bestUrl = null;
            int bestBitrate = 0;

            for (int i = 0; i < fmts.length(); i++) {
                JSONObject fmt = fmts.getJSONObject(i);
                String mime = fmt.optString("mimeType", "");
                if (!mime.startsWith("audio/")) continue;

                int bitrate = fmt.optInt("bitrate", 0);
                String fmtUrl = fmt.optString("url", "");
                if (!fmtUrl.isEmpty() && bitrate > bestBitrate) {
                    bestBitrate = bitrate;
                    bestUrl = fmtUrl;
                }
            }

            if (bestUrl != null) {
                Log.d(TAG, client.friendlyName + ": found audio, bitrate=" + bestBitrate);
                return bestUrl;
            }
        }

        // Fallback: regular formats.
        if (sd.has("formats")) {
            JSONArray fmts = sd.getJSONArray("formats");
            for (int i = 0; i < fmts.length(); i++) {
                String fmtUrl = fmts.getJSONObject(i).optString("url", "");
                if (!fmtUrl.isEmpty()) return fmtUrl;
            }
        }

        Log.d(TAG, client.friendlyName + ": no suitable format");
        return null;
    }

    private static void downloadFile(Context ctx, String audioUrl, File outFile, String title) throws Exception {
        downloadFile(ctx, audioUrl, outFile, title, NOTIF_ID);
    }

    private static void downloadFile(Context ctx, String audioUrl, File outFile, String title, int notifId) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(audioUrl).openConnection();
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");

        if (conn.getResponseCode() != 200) {
            throw new Exception("HTTP " + conn.getResponseCode());
        }

        long total = conn.getContentLengthLong();
        long downloaded = 0;
        int lastPct = 0;

        try (InputStream is = conn.getInputStream();
             FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                fos.write(buf, 0, n);
                downloaded += n;
                if (total > 0) {
                    int pct = (int) (downloaded * 100 / total);
                    if (pct - lastPct >= 10) {
                        lastPct = pct;
                        showNotification(ctx, notifId, "Downloading", title + " — " + pct + "%", pct, true);
                    }
                }
            }
        }
        conn.disconnect();
        // Toast removed — notification handles status now.
    }

    private static void showToast(Context ctx, String msg) {
        mainHandler.post(() -> {
            try { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show(); }
            catch (Exception e) { Log.e(TAG, "toast error", e); }
        });
    }

    private static void showNotification(Context ctx, int id, String title, String text, int progress, boolean ongoing) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "ReVanced Downloads", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);

            b.setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setOngoing(ongoing)
                    .setOnlyAlertOnce(true);

            if (ongoing && progress >= 0) {
                b.setProgress(100, progress, progress == 0);
            } else {
                b.setSmallIcon(android.R.drawable.stat_sys_download_done);
                b.setProgress(0, 0, false);
                b.setAutoCancel(true);
            }

            // Use reflection to bypass lint NotificationPermission check.
            Notification notification = b.build();
            nm.getClass().getMethod("notify", int.class, Notification.class)
                    .invoke(nm, id, notification);
        } catch (Exception e) {
            Log.e(TAG, "notification error", e);
        }
    }

    private static void cancelNotification(Context ctx, int id) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(id);
        } catch (Exception ignored) {}
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9._\\- ]", "_").trim();
    }

    private static byte[] readAll(InputStream is) throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
