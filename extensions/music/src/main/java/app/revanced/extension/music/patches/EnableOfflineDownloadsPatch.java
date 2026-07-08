package app.revanced.extension.music.patches;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;

import app.revanced.extension.music.settings.Settings;
import app.revanced.extension.shared.Utils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("unused")
public class EnableOfflineDownloadsPatch {

    private static final String TAG = "ReVancedOffline";
    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("[?&]v=([A-Za-z0-9_-]{11})");
    private static final Pattern YOUTU_BE_PATTERN = Pattern.compile("youtu\\.be/([A-Za-z0-9_-]{11})");
    private static final Pattern PLAYLIST_ID_PATTERN = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)");

    // Dedup: prevent double downloads from both startActivity overloads.
    private static String lastDownloadedId = "";
    private static long lastDownloadTime = 0;

    /**
     * Injection point. Called from MusicActivity.onCreate().
     */
    public static void init(Activity activity) {
        Log.d(TAG, "init() called");
    }

    /**
     * Injection point. Called when startActivity is invoked.
     * Checks if the intent is a share action and triggers download.
     */
    public static void onStartActivity(Activity activity, Intent intent) {
        try {
            if (intent == null) return;
            if (!Settings.ENABLE_OFFLINE_DOWNLOADS.get()) return;

            String action = intent.getAction();
            if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_CHOOSER.equals(action)) return;

            // For ACTION_CHOOSER, the real intent is inside EXTRA_INTENT.
            Intent shareIntent = intent;
            if (Intent.ACTION_CHOOSER.equals(action)) {
                shareIntent = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (shareIntent == null) return;
            }

            String text = shareIntent.getStringExtra(Intent.EXTRA_TEXT);
            if (text == null || text.isEmpty()) return;

            // Check for playlist first.
            String playlistId = extractPlaylistId(text);
            String videoId = extractVideoId(text);

            // Dedup.
            String dedupKey = playlistId != null ? playlistId : videoId;
            if (dedupKey == null) return;

            long now = System.currentTimeMillis();
            if (dedupKey.equals(lastDownloadedId) && (now - lastDownloadTime) < 3000) {
                Log.d(TAG, "Skipping duplicate: " + dedupKey);
                return;
            }
            lastDownloadedId = dedupKey;
            lastDownloadTime = now;

            if (playlistId != null) {
                String playlistName = shareIntent.getStringExtra(Intent.EXTRA_SUBJECT);
                // Log all extras for debugging.
                if (shareIntent.getExtras() != null) {
                    Log.d(TAG, "Share intent extras: " + shareIntent.getExtras().keySet());
                    for (String key : shareIntent.getExtras().keySet()) {
                        Object val = shareIntent.getExtras().get(key);
                        Log.d(TAG, "  " + key + " = " + (val != null ? val.toString().substring(0, Math.min(200, val.toString().length())) : "null"));
                    }
                }
                // Also try EXTRA_TITLE.
                if (playlistName == null) {
                    playlistName = shareIntent.getStringExtra(Intent.EXTRA_TITLE);
                }
                Log.d(TAG, "Downloading playlist: " + playlistId + " name: " + playlistName);
                Utils.showToastShort("Downloading playlist: " + (playlistName != null ? playlistName : playlistId));
                MusicDownloadManager.downloadPlaylist(playlistId, playlistName);
            } else if (videoId != null) {
                String title = shareIntent.getStringExtra(Intent.EXTRA_SUBJECT);
                Log.d(TAG, "Downloading: " + videoId + " title: " + title);
                Utils.showToastShort("Downloading: " + (title != null ? title : videoId));
                MusicDownloadManager.downloadSong(videoId, title);
            }
        } catch (Exception e) {
            Log.e(TAG, "onStartActivity error", e);
        }
    }

    private static String extractVideoId(String url) {
        Matcher matcher = VIDEO_ID_PATTERN.matcher(url);
        if (matcher.find()) return matcher.group(1);

        matcher = YOUTU_BE_PATTERN.matcher(url);
        if (matcher.find()) return matcher.group(1);

        return null;
    }

    private static String extractPlaylistId(String url) {
        Matcher matcher = PLAYLIST_ID_PATTERN.matcher(url);
        if (matcher.find()) return matcher.group(1);
        return null;
    }
}
