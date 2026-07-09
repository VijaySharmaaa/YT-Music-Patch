package app.revanced.extension.music.patches;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.shared.Utils;

/**
 * Persists download state to a JSON file so downloads can resume after app kill or network loss.
 */
public class DownloadState {

    private static final String TAG = "ReVancedDownState";
    private static final String STATE_FILE = "download_state.json";

    public String playlistId;
    public String playlistName;
    public long sideloadedPlaylistDbId = -1;
    public List<String> videoIds = new ArrayList<>();
    public List<String> completedIds = new ArrayList<>();
    public String quality;
    public boolean isSingleSong = false;

    // Queue of pending downloads (songs and playlists waiting to start).
    public List<QueueItem> queuedItems = new ArrayList<>();

    public static class QueueItem {
        public String type; // "song" or "playlist"
        public String id;   // videoId or playlistId
        public String name; // title or playlist name

        public QueueItem() {}
        public QueueItem(String type, String id, String name) {
            this.type = type;
            this.id = id;
            this.name = name;
        }
    }

    public boolean isComplete() {
        return completedIds.containsAll(videoIds);
    }

    public List<String> getPendingIds() {
        List<String> pending = new ArrayList<>();
        for (String id : videoIds) {
            if (!completedIds.contains(id)) pending.add(id);
        }
        return pending;
    }

    public void markCompleted(String videoId) {
        if (!completedIds.contains(videoId)) {
            completedIds.add(videoId);
        }
        save();
    }

    public void save() {
        try {
            Context context = Utils.getContext();
            if (context == null) return;
            Log.d(TAG, "Saving state: " + videoIds.size() + " total, " + completedIds.size() + " completed, " + queuedItems.size() + " queued");

            JSONObject json = new JSONObject();
            json.put("playlistId", playlistId);
            json.put("playlistName", playlistName);
            json.put("sideloadedPlaylistDbId", sideloadedPlaylistDbId);
            json.put("isSingleSong", isSingleSong);
            json.put("quality", quality);

            JSONArray vids = new JSONArray();
            for (String id : videoIds) vids.put(id);
            json.put("videoIds", vids);

            JSONArray done = new JSONArray();
            for (String id : completedIds) done.put(id);
            json.put("completedIds", done);

            JSONArray queue = new JSONArray();
            for (QueueItem item : queuedItems) {
                JSONObject qi = new JSONObject();
                qi.put("type", item.type);
                qi.put("id", item.id);
                qi.put("name", item.name);
                queue.put(qi);
            }
            json.put("queuedItems", queue);

            File file = new File(context.getFilesDir(), STATE_FILE);
            FileOutputStream fos = new FileOutputStream(file);
            fos.write(json.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
            Log.d(TAG, "State saved to " + file.getAbsolutePath());
        } catch (Exception e) {
            Log.e(TAG, "save error", e);
        }
    }

    public static DownloadState load() {
        try {
            Context context = Utils.getContext();
            if (context == null) return null;

            File file = new File(context.getFilesDir(), STATE_FILE);
            if (!file.exists()) return null;

            FileInputStream fis = new FileInputStream(file);
            byte[] data = new byte[(int) file.length()];
            fis.read(data);
            fis.close();

            JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));

            DownloadState state = new DownloadState();
            state.playlistId = json.optString("playlistId", null);
            state.playlistName = json.optString("playlistName", null);
            state.sideloadedPlaylistDbId = json.optLong("sideloadedPlaylistDbId", -1);
            state.isSingleSong = json.optBoolean("isSingleSong", false);
            state.quality = json.optString("quality", "MEDIUM");

            JSONArray vids = json.optJSONArray("videoIds");
            if (vids != null) {
                for (int i = 0; i < vids.length(); i++) state.videoIds.add(vids.getString(i));
            }

            JSONArray done = json.optJSONArray("completedIds");
            if (done != null) {
                for (int i = 0; i < done.length(); i++) state.completedIds.add(done.getString(i));
            }

            JSONArray queue = json.optJSONArray("queuedItems");
            if (queue != null) {
                for (int i = 0; i < queue.length(); i++) {
                    JSONObject qi = queue.getJSONObject(i);
                    state.queuedItems.add(new QueueItem(
                            qi.optString("type"), qi.optString("id"), qi.optString("name", null)));
                }
            }

            if (state.isComplete() && state.queuedItems.isEmpty()) {
                clear();
                return null;
            }

            Log.d(TAG, "Loaded state: " + state.getPendingIds().size() + " pending of " + state.videoIds.size());
            return state;
        } catch (Exception e) {
            Log.e(TAG, "load error", e);
            return null;
        }
    }

    public static void clear() {
        try {
            Context context = Utils.getContext();
            if (context == null) return;
            File file = new File(context.getFilesDir(), STATE_FILE);
            if (file.exists()) {
                file.delete();
                Log.d(TAG, "State file cleared");
            }
        } catch (Exception ignored) {}
    }
}
