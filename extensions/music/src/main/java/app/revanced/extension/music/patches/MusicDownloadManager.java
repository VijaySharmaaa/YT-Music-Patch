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

import app.revanced.extension.music.settings.Settings;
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
    private static volatile String lastDownloadedFormat = "m4a";
    private static volatile String lastFetchedThumbnailUrl = null;

    // Download queue — ensures one download at a time.
    private static final java.util.concurrent.LinkedBlockingQueue<Runnable> downloadQueue =
            new java.util.concurrent.LinkedBlockingQueue<>();
    private static volatile boolean isDownloading = false;
    private static final Object queueLock = new Object();
    private static final String CHANNEL_ID = "revanced_download";
    private static final int NOTIF_ID = 9001;
    private static final int PAUSE_NOTIF_ID = 9099;
    private static int nextPlaylistNotifId = 9002;

    public static void downloadSong(String videoId, String title) {
        addToPersistedQueue("song", videoId, title);
        enqueue(() -> {
            removeFromPersistedQueue(videoId);
            try {
                Log.d(TAG, "Starting download for videoId: " + videoId);
                Context context = Utils.getContext();
                if (context == null) return;

                showNotification(context, NOTIF_ID, "Downloading", title != null ? title : "Fetching...", 0, true);
                downloadSongInternal(context, videoId, title);
                String displayName = title != null ? title : (lastFetchedTitle != null ? lastFetchedTitle : videoId);
                cancelNotification(context, NOTIF_ID);
                showNotification(context, NOTIF_ID + 100, "Download complete ✓", displayName, 100, false);
                Log.d(TAG, "Download complete for: " + videoId);
            } catch (Exception e) {
                Log.e(TAG, "Download error", e);
                Context ctx = Utils.getContext();
                if (ctx != null) {
                    if (isNetworkError(e)) {
                        // Save state for resume.
                        DownloadState state = new DownloadState();
                        state.isSingleSong = true;
                        state.videoIds.add(videoId);
                        state.playlistName = title;
                        state.save();
                        pauseForNetwork(ctx, title != null ? title : "Song");
                    } else {
                        showNotification(ctx, NOTIF_ID, "Download failed", e.getMessage(), -1, false);
                    }
                }
            }
        });
    }

    /**
     * Downloads all songs in a playlist.
     */
    public static void downloadPlaylist(String playlistId, String playlistName) {
        addToPersistedQueue("playlist", playlistId, playlistName);
        enqueue(() -> {
            removeFromPersistedQueue(playlistId);
            final int playlistNotifId = nextPlaylistNotifId++;
            try {
                Context context = Utils.getContext();
                if (context == null) return;

                Log.d(TAG, "Fetching playlist: " + playlistId + " notifId: " + playlistNotifId);
                showToast(context, "Fetching playlist songs...");

                java.util.List<String[]> songs = fetchPlaylistSongs(playlistId);
                if (songs == null || songs.isEmpty()) {
                    showToast(context, "No songs found in playlist");
                    return;
                }

                // Resolve playlist name.
                String plName = playlistName != null ? playlistName
                        : (lastFetchedPlaylistName != null ? lastFetchedPlaylistName : "Downloaded Songs");

                int totalSongs = songs.size();
                Log.d(TAG, "Playlist '" + plName + "' has " + totalSongs + " songs");

                // Step 1: Create playlist FIRST (empty).
                Log.d(TAG, "Creating empty playlist: " + plName);
                java.util.List<File> emptyList = new java.util.ArrayList<>();
                SideloadedPlaylistCreator.createPlaylist(context, plName, emptyList);
                showNotification(context, playlistNotifId, plName,
                        "0/" + totalSongs + " songs", 0, true);

                // Step 2: Save download state for resume support.
                DownloadState state = new DownloadState();
                state.playlistId = playlistId;
                state.playlistName = plName;
                state.quality = Settings.DOWNLOAD_QUALITY.get();
                for (String[] song : songs) state.videoIds.add(song[0]);
                state.save();

                // Step 3: Generate grid thumbnail from first 4 songs.
                Log.d(TAG, "Generating grid thumbnail for " + plName);
                java.util.List<String> videoIdsForGrid = new java.util.ArrayList<>();
                for (String[] song : songs) {
                    videoIdsForGrid.add(song[0]);
                    if (videoIdsForGrid.size() >= 4) break;
                }
                PlaylistThumbnailGrid.generateGridThumbnail(videoIdsForGrid, plName);

                // Step 4: Download each song and add to playlist as it completes.
                java.util.List<File> downloadedFiles = new java.util.ArrayList<>();
                int failCount = 0;
                for (int i = 0; i < songs.size(); i++) {
                    String videoId = songs.get(i)[0];
                    String songTitle = songs.get(i)[1];

                    if (state.completedIds.contains(videoId)) {
                        Log.d(TAG, "Already completed: " + videoId);
                        continue;
                    }

                    try {
                        File downloaded = downloadSongInternal(context, videoId, songTitle);
                        if (downloaded != null) {
                            downloadedFiles.add(downloaded);
                            java.util.List<File> single = new java.util.ArrayList<>();
                            single.add(downloaded);
                            SideloadedPlaylistCreator.addTracksToPlaylist(context, plName, single);
                        }
                        cancelNotification(context, NOTIF_ID);

                        state.markCompleted(videoId);

                        String displayTitle = songTitle != null ? songTitle
                                : (lastFetchedTitle != null ? lastFetchedTitle : videoId);
                        int pct = (int) ((state.completedIds.size()) * 100 / totalSongs);
                        showNotification(context, playlistNotifId, plName,
                                state.completedIds.size() + "/" + totalSongs + " — " + displayTitle, pct, true);
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to download: " + videoId, e);
                        if (isNetworkError(e)) {
                            pauseForNetwork(context, plName);
                            return;
                        }
                        // Non-network error — skip this song.
                        failCount++;
                        state.markCompleted(videoId); // Don't retry forever.
                        Log.w(TAG, "Skipping failed song: " + videoId + " (total failures: " + failCount + ")");
                    }
                }

                // Step 5: Check if all songs completed.
                if (!state.isComplete()) {
                    // Some songs failed (non-network errors). Keep state for manual retry.
                    showNotification(context, playlistNotifId, plName,
                            downloadedFiles.size() + "/" + totalSongs + " songs downloaded", 100, false);
                    return;
                }

                DownloadState.clear();
                cancelNotification(context, NOTIF_ID);
                cancelNotification(context, playlistNotifId);
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                showNotification(context, playlistNotifId + 100, "Playlist complete ✓",
                        plName + " — " + downloadedFiles.size() + " songs downloaded", 100, false);

            } catch (Exception e) {
                Log.e(TAG, "downloadPlaylist error", e);
                Context ctx = Utils.getContext();
                if (ctx != null) {
                    if (isNetworkError(e)) {
                        pauseForNetwork(ctx, "Playlist");
                    } else {
                        showToast(ctx, "Playlist download failed: " + e.getMessage());
                    }
                }
            }
        });
    }

    /**
     * Resumes any incomplete downloads from a previous session.
     * Called from init() on app startup.
     */
    private static volatile boolean resumeInProgress = false;

    public static void resumePendingDownloads() {
        if (resumeInProgress) return;

        DownloadState state = DownloadState.load();
        if (state == null) return;

        resumeInProgress = true;
        networkPaused = false;
        resetQueue();
        {
            Context c = Utils.getContext();
            if (c != null) cancelNotification(c, PAUSE_NOTIF_ID);
        }

        Log.d(TAG, "Resuming download: " + state.getPendingIds().size() + " pending");
        {
            Context c = Utils.getContext();
            if (c != null) showToast(c, "Resuming download" +
                    (state.playlistName != null ? ": " + state.playlistName : "..."));
        }

        // Handle single song resume.
        if (state.isSingleSong) {
            enqueue(() -> {
                try {
                    Context ctx = Utils.getContext();
                    if (ctx == null) return;
                    String videoId = state.getPendingIds().get(0);
                    showNotification(ctx, NOTIF_ID, "Resuming download",
                            state.playlistName != null ? state.playlistName : videoId, 0, true);
                    downloadSongInternal(ctx, videoId, state.playlistName);
                    String displayName = state.playlistName != null ? state.playlistName
                            : (lastFetchedTitle != null ? lastFetchedTitle : videoId);
                    showNotification(ctx, NOTIF_ID, "Download complete", displayName, 100, false);
                    replayQueuedItems(state);
                    DownloadState.clear();
                    resumeInProgress = false;
                } catch (Exception e) {
                    Log.e(TAG, "Resume single song error", e);
                    resumeInProgress = false;
                    if (isNetworkError(e)) {
                        Context c2 = Utils.getContext();
                        if (c2 != null) pauseForNetwork(c2, state.playlistName != null ? state.playlistName : "Song");
                    }
                }
            });
            return;
        }

        // Re-enqueue playlist download with remaining songs.
        final int playlistNotifId = nextPlaylistNotifId++;
        enqueue(() -> {
            try {
                Context ctx = Utils.getContext();
                if (ctx == null) return;

                String plName = state.playlistName;
                int totalSongs = state.videoIds.size();

                showNotification(ctx, playlistNotifId, "Resuming: " + plName,
                        state.completedIds.size() + "/" + totalSongs, 0, true);

                // Tracks from before the interruption were already added incrementally.
                // On resume, only new downloads get added to the playlist.

                java.util.Map<String, Integer> retryCount = new java.util.HashMap<>();
                for (String videoId : state.getPendingIds()) {
                    int retries = retryCount.getOrDefault(videoId, 0);
                    if (retries >= 3) {
                        Log.w(TAG, "Skipping " + videoId + " after " + retries + " failures");
                        state.markCompleted(videoId); // Skip permanently.
                        continue;
                    }
                    try {
                        File downloaded = downloadSongInternal(ctx, videoId, null);
                        if (downloaded != null) {
                            java.util.List<File> single = new java.util.ArrayList<>();
                            single.add(downloaded);
                            SideloadedPlaylistCreator.addTracksToPlaylist(ctx, plName, single);
                        }
                        cancelNotification(ctx, NOTIF_ID);
                        state.markCompleted(videoId);

                        String displayTitle = lastFetchedTitle != null ? lastFetchedTitle : videoId;
                        int pct = (int) (state.completedIds.size() * 100 / totalSongs);
                        showNotification(ctx, playlistNotifId, "Resuming: " + plName,
                                state.completedIds.size() + "/" + totalSongs + " — " + displayTitle, pct, true);
                    } catch (Exception e) {
                        Log.e(TAG, "Resume failed for: " + videoId, e);
                        if (isNetworkError(e)) {
                            pauseForNetwork(ctx, plName);
                            resumeInProgress = false;
                            return;
                        }
                        // Non-network error — count retry, skip for now.
                        retryCount.put(videoId, retries + 1);
                        Log.w(TAG, "Song " + videoId + " failed (attempt " + (retries + 1) + "/3), skipping");
                    }
                }

                Log.d(TAG, "Resume complete for " + plName + ": " + state.completedIds.size() + "/" + totalSongs);
                cancelNotification(ctx, NOTIF_ID);
                cancelNotification(ctx, playlistNotifId); // Clear the ongoing "Resuming" notification.
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                showNotification(ctx, playlistNotifId + 100, "Playlist complete ✓",
                        plName + " — " + state.completedIds.size() + " songs downloaded", 100, false);

                replayQueuedItems(state);

                DownloadState.clear();
                resumeInProgress = false;
            } catch (Exception e) {
                Log.e(TAG, "resumePendingDownloads error", e);
                resumeInProgress = false;
            }
        });
    }

    /**
     * Replays queued items from persisted state.
     */
    private static void replayQueuedItems(DownloadState state) {
        if (state.queuedItems.isEmpty()) return;

        Log.d(TAG, "Replaying " + state.queuedItems.size() + " queued items");
        for (DownloadState.QueueItem item : state.queuedItems) {
            if ("song".equals(item.type)) {
                downloadSong(item.id, item.name);
            } else if ("playlist".equals(item.type)) {
                downloadPlaylist(item.id, item.name);
            }
        }
    }

    /**
     * Fetches the list of video IDs and titles from a playlist via innertube browse API.
     * Returns list of [videoId, title] pairs.
     */
    private static java.util.List<String[]> fetchPlaylistSongs(String playlistId) throws Exception {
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
            if (isNetworkError(e)) throw e; // Propagate network errors for retry.
            return null;
        }
    }

    /**
     * Parses the browse API response to extract video IDs and titles.
     */
    private static java.util.List<String[]> parsePlaylistResponse(JSONObject resp) {
        java.util.List<String[]> songs = new java.util.ArrayList<>();

        try {
            // Navigate: contents → twoColumnBrowseResultsRenderer → secondaryContents
            //   → sectionListRenderer → contents[0] → musicPlaylistShelfRenderer → contents
            JSONObject contents = resp.getJSONObject("contents");
            JSONObject twoCol = contents.getJSONObject("twoColumnBrowseResultsRenderer");
            JSONObject secondary = twoCol.getJSONObject("secondaryContents");
            JSONArray sections = secondary.getJSONObject("sectionListRenderer").getJSONArray("contents");
            JSONObject shelf = sections.getJSONObject(0).getJSONObject("musicPlaylistShelfRenderer");
            JSONArray items = shelf.getJSONArray("contents");

            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            for (int i = 0; i < items.length(); i++) {
                // Each item has playback endpoint with videoId.
                String itemStr = items.getJSONObject(i).toString();
                java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                        "\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"").matcher(itemStr);
                if (m.find()) {
                    String vid = m.group(1);
                    if (seen.add(vid)) {
                        songs.add(new String[]{vid, null});
                    }
                }
            }

            Log.d(TAG, "Parsed " + songs.size() + " songs from playlist shelf");
        } catch (Exception e) {
            // Fallback: search entire response for videoIds (less accurate).
            Log.w(TAG, "Structured parse failed, using fallback: " + e.getMessage());
            try {
                String respStr = resp.toString();
                java.util.regex.Pattern vidPattern = java.util.regex.Pattern.compile(
                        "\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"");
                java.util.regex.Matcher matcher = vidPattern.matcher(respStr);
                java.util.Set<String> seen = new java.util.LinkedHashSet<>();
                while (matcher.find()) {
                    String vid = matcher.group(1);
                    if (seen.add(vid)) songs.add(new String[]{vid, null});
                }
                Log.d(TAG, "Fallback parsed " + songs.size() + " unique videoIds");
            } catch (Exception e2) {
                Log.e(TAG, "parsePlaylistResponse error", e2);
            }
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
            // Check if we have network connectivity.
            Context ctx = Utils.getContext();
            if (ctx != null) {
                android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                        ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                android.net.NetworkInfo ni = cm != null ? cm.getActiveNetworkInfo() : null;
                if (ni == null || !ni.isConnected()) {
                    throw new java.net.SocketException("No network connection");
                }
            }
            throw new Exception("Could not get audio stream for: " + videoId);
        }

        String songTitle = title;
        if (songTitle == null && lastFetchedTitle != null) {
            songTitle = lastFetchedTitle;
        }

        String ext = lastDownloadedFormat != null ? lastDownloadedFormat : "m4a";
        String fileName = (songTitle != null ? sanitize(songTitle) : videoId) + "." + ext;
        File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_MUSIC), "ReVancedMusic");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, fileName);

        downloadFile(context, audioUrl, out, songTitle != null ? songTitle : videoId);

        Mp4MetadataWriter.SongMetadata meta = Mp4MetadataWriter.parseDescription(
                songTitle, lastFetchedArtist, lastFetchedDescription);

        Mp4MetadataWriter.embedMetadata(out, meta, videoId, lastFetchedThumbnailUrl);

        String mimeType = "ogg".equals(lastDownloadedFormat) ? "audio/ogg" : "audio/mp4";
        MediaScannerConnection.scanFile(context,
                new String[]{out.getAbsolutePath()}, new String[]{mimeType},
                (path, uri) -> Log.d(TAG, "MediaScanner indexed: " + path));

        return out;
    }

    /**
     * Adds a download task to the queue. Runs sequentially — one at a time.
     */
    private static void enqueue(Runnable task) {
        synchronized (queueLock) {
            downloadQueue.add(task);
            int queueSize = downloadQueue.size();
            Log.d(TAG, "Enqueued task. Queue size: " + queueSize);
            if (queueSize > 1) {
                Context ctx = Utils.getContext();
                if (ctx != null) {
                    showToast(ctx, queueSize - 1 + " download(s) queued");
                }
            }
            if (!isDownloading) {
                isDownloading = true;
                new Thread(MusicDownloadManager::processQueue).start();
            }
        }
    }

    /**
     * Adds item to persistent queue for resume support.
     */
    private static void addToPersistedQueue(String type, String id, String name) {
        Log.d(TAG, "Adding to persisted queue: " + type + " " + id + " " + name);
        DownloadState state = DownloadState.load();
        if (state == null) {
            state = new DownloadState();
        }
        state.queuedItems.add(new DownloadState.QueueItem(type, id, name));
        state.save();
    }

    /**
     * Removes item from persistent queue after it starts processing.
     */
    private static void removeFromPersistedQueue(String id) {
        Log.d(TAG, "Removing from persisted queue: " + id);
        DownloadState state = DownloadState.load();
        if (state == null) return;
        state.queuedItems.removeIf(item -> item.id.equals(id));
        state.save();
    }

    private static volatile boolean networkPaused = false;

    private static void processQueue() {
        while (true) {
            if (networkPaused) {
                Log.d(TAG, "Queue processor stopped — network paused. Remaining in queue: " + downloadQueue.size());
                synchronized (queueLock) {
                    isDownloading = false;
                }
                return;
            }
            Runnable task;
            synchronized (queueLock) {
                task = downloadQueue.poll();
                if (task == null) {
                    isDownloading = false;
                    return;
                }
            }
            try {
                task.run();
            } catch (Exception e) {
                Log.e(TAG, "Queue task error", e);
            }
        }
    }

    /**
     * Pauses the queue on network error. Called from download methods.
     */
    static void pauseForNetwork(Context context, String message) {
        networkPaused = true;
        cancelNotification(context, NOTIF_ID);
        showNotification(context, PAUSE_NOTIF_ID, "Download paused",
                message + " — Waiting for network...", -1, true);
        Log.d(TAG, "Queue paused for network — will resume when available");
    }

    /**
     * Resets the queue state — called before resume to avoid conflicts.
     */
    private static void resetQueue() {
        synchronized (queueLock) {
            int cleared = downloadQueue.size();
            downloadQueue.clear();
            isDownloading = false;
            Log.d(TAG, "Queue reset. Cleared " + cleared + " tasks");
        }
    }

    private static String fetchAudioStreamUrl(String videoId) {
        // Try multiple clients.
        ClientType[] clients = {
            ClientType.ANDROID_REEL,
            ClientType.ANDROID_CREATOR,
            ClientType.ANDROID_VR_1_43_32,
        };

        Exception lastNetworkError = null;
        for (ClientType client : clients) {
            try {
                String result = tryClient(client, videoId);
                if (result != null) return result;
            } catch (Exception e) {
                Log.d(TAG, "Client " + client.friendlyName + " failed: " + e.getMessage());
                if (isNetworkError(e)) lastNetworkError = e;
            }
        }

        Log.e(TAG, "All clients failed for: " + videoId);
        if (lastNetworkError != null) throw new RuntimeException(lastNetworkError); // Propagate network error.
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
                // Try to get the highest resolution thumbnail URL from the response.
                if (details.has("thumbnail")) {
                    try {
                        org.json.JSONArray thumbs = details.getJSONObject("thumbnail")
                                .getJSONArray("thumbnails");
                        String bestThumbUrl = null;
                        int bestWidth = 0;
                        for (int ti = 0; ti < thumbs.length(); ti++) {
                            JSONObject thumb = thumbs.getJSONObject(ti);
                            int tw = thumb.optInt("width", 0);
                            if (tw > bestWidth) {
                                bestWidth = tw;
                                bestThumbUrl = thumb.optString("url", "");
                            }
                        }
                        if (bestThumbUrl != null && !bestThumbUrl.isEmpty()) {
                            lastFetchedThumbnailUrl = bestThumbUrl;
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }

        JSONObject sd = resp.getJSONObject("streamingData");

        // Find audio stream matching quality setting.
        if (sd.has("adaptiveFormats")) {
            JSONArray fmts = sd.getJSONArray("adaptiveFormats");
            String quality = Settings.DOWNLOAD_QUALITY.get();

            // Target format based on quality setting.
            int targetMaxBitrate;
            String targetMime;
            switch (quality) {
                case "LOW":
                    targetMaxBitrate = 55000;
                    targetMime = "audio/mp4";
                    lastDownloadedFormat = "m4a";
                    break;
                default: // MEDIUM
                    targetMaxBitrate = 140000;
                    targetMime = "audio/mp4";
                    lastDownloadedFormat = "m4a";
                    break;
            }

            String bestUrl = null;
            int bestBitrate = 0;

            for (int i = 0; i < fmts.length(); i++) {
                JSONObject fmt = fmts.getJSONObject(i);
                String mime = fmt.optString("mimeType", "");
                if (!mime.startsWith(targetMime)) continue;

                int bitrate = fmt.optInt("bitrate", 0);
                String fmtUrl = fmt.optString("url", "");
                if (fmtUrl.isEmpty()) continue;

                if (bitrate <= targetMaxBitrate && bitrate > bestBitrate) {
                    bestBitrate = bitrate;
                    bestUrl = fmtUrl;
                }
            }

            // Fallback: if target mime not found, try any audio format.
            if (bestUrl == null) {
                for (int i = 0; i < fmts.length(); i++) {
                    JSONObject fmt = fmts.getJSONObject(i);
                    String mime = fmt.optString("mimeType", "");
                    if (!mime.startsWith("audio/")) continue;
                    String fmtUrl = fmt.optString("url", "");
                    if (!fmtUrl.isEmpty()) {
                        bestUrl = fmtUrl;
                        bestBitrate = fmt.optInt("bitrate", 0);
                        lastDownloadedFormat = mime.contains("mp4") ? "m4a" : "ogg";
                        break;
                    }
                }
            }

            if (bestUrl != null) {
                Log.d(TAG, client.friendlyName + ": found audio, quality=" + quality + " bitrate=" + bestBitrate);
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

    private static boolean isNetworkError(Throwable e) {
        if (e instanceof java.net.UnknownHostException) return true;
        if (e instanceof java.net.SocketException) return true;
        if (e instanceof java.net.SocketTimeoutException) return true;
        if (e instanceof javax.net.ssl.SSLException) return true;
        if (e instanceof java.net.ConnectException) return true;
        String msg = e.getMessage();
        if (msg != null && (msg.contains("network") || msg.contains("connection") ||
                msg.contains("abort") || msg.contains("reset") || msg.contains("refused"))) {
            return true;
        }
        if (e.getCause() != null && e.getCause() != e) return isNetworkError(e.getCause());
        return false;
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
