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
        if (!Settings.ENABLE_OFFLINE_DOWNLOADS.get()) return;

        // Resume any incomplete downloads from previous session.
        MusicDownloadManager.resumePendingDownloads();

        // Listen for network recovery to auto-resume downloads.
        registerNetworkListener(activity);
    }

    private static boolean networkListenerRegistered = false;

    private static void registerNetworkListener(Activity activity) {
        if (networkListenerRegistered) return;
        networkListenerRegistered = true;

        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    activity.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;

            //noinspection MissingPermission — YouTube Music already has ACCESS_NETWORK_STATE.
            cm.getClass().getMethod("registerDefaultNetworkCallback",
                    android.net.ConnectivityManager.NetworkCallback.class)
                    .invoke(cm, new android.net.ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(android.net.Network network) {
                    // Delay 5 seconds — DNS may not be ready immediately after network reconnect.
                    Log.d(TAG, "Network available — waiting 5s for DNS...");
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                        Log.d(TAG, "Resuming pending downloads");
                        MusicDownloadManager.resumePendingDownloads();
                    }, 5000);
                }
            });
            Log.d(TAG, "Network listener registered");
        } catch (NoSuchMethodException e) {
            Log.w(TAG, "registerDefaultNetworkCallback not available");
        } catch (Exception e) {
            Log.e(TAG, "registerNetworkListener error", e);
        }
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
                if (playlistName == null) {
                    playlistName = shareIntent.getStringExtra(Intent.EXTRA_TITLE);
                }
                Log.d(TAG, "Downloading playlist: " + playlistId + " name: " + playlistName);
                Utils.showToastShort("Downloading playlist" + (playlistName != null ? ": " + playlistName : "..."));
                MusicDownloadManager.downloadPlaylist(playlistId, playlistName);
            } else if (videoId != null) {
                String title = shareIntent.getStringExtra(Intent.EXTRA_SUBJECT);
                Log.d(TAG, "Downloading: " + videoId + " title: " + title);
                Utils.showToastShort("Downloading" + (title != null ? ": " + title : "..."));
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
