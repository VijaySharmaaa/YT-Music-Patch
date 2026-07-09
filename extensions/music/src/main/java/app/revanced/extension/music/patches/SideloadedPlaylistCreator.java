package app.revanced.extension.music.patches;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.util.List;

/**
 * Creates playlists in YouTube Music's Device files section.
 * Uses the app's internal sideloaded playlist database directly.
 */
public class SideloadedPlaylistCreator {

    private static final String TAG = "ReVancedPlaylist";
    private static final String DB_NAME = "music_sideloaded_playlist_database";

    /**
     * Creates a playlist in Device files and adds the given audio files to it.
     *
     * @param context App context
     * @param playlistName Name for the new playlist
     * @param audioFiles List of downloaded audio files
     * @return true if successful
     */
    public static boolean createPlaylist(Context context, String playlistName, List<File> audioFiles) {
        try {
            if (audioFiles == null || audioFiles.isEmpty()) {
                Log.w(TAG, "No audio files to add to playlist");
                return false;
            }

            // Open the app's sideloaded playlist database.
            File dbFile = context.getDatabasePath(DB_NAME);
            if (!dbFile.exists()) {
                Log.d(TAG, "Database doesn't exist yet, creating: " + dbFile.getPath());
                // Ensure parent dir exists.
                dbFile.getParentFile().mkdirs();
            }

            SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(dbFile, null);
            db.enableWriteAheadLogging(); // Match the app's WAL mode.

            // Ensure tables exist.
            db.execSQL("CREATE TABLE IF NOT EXISTS music_sideloaded_playlist (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "title TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS music_sideloaded_playlist_track (" +
                    "playlist_track_pair_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "playlist_id INTEGER NOT NULL, " +
                    "audio_media_id INTEGER NOT NULL, " +
                    "position INTEGER, " +
                    "FOREIGN KEY(playlist_id) REFERENCES music_sideloaded_playlist(id) ON DELETE CASCADE)");

            // Create the playlist.
            ContentValues playlistValues = new ContentValues();
            playlistValues.put("title", playlistName);
            long playlistId = db.insert("music_sideloaded_playlist", null, playlistValues);

            if (playlistId < 0) {
                Log.e(TAG, "Failed to insert playlist");
                db.close();
                return false;
            }

            Log.d(TAG, "Created playlist '" + playlistName + "' with id: " + playlistId);

            // Add each audio file as a track.
            int position = 0;
            for (File file : audioFiles) {
                long mediaId = getMediaStoreId(context, file);
                if (mediaId < 0) {
                    Log.w(TAG, "No MediaStore entry for: " + file.getName());
                    continue;
                }

                ContentValues trackValues = new ContentValues();
                trackValues.put("playlist_id", playlistId);
                trackValues.put("audio_media_id", mediaId);
                trackValues.put("position", position++);

                long trackId = db.insert("music_sideloaded_playlist_track", null, trackValues);
                Log.d(TAG, "Added track: " + file.getName() + " mediaId=" + mediaId + " pos=" + (position - 1));
            }

            db.close();
            Log.d(TAG, "Playlist '" + playlistName + "' created with " + position + " tracks");
            return position > 0;
        } catch (Exception e) {
            Log.e(TAG, "createPlaylist error", e);
            return false;
        }
    }

    /**
     * Adds tracks to an existing playlist by name.
     */
    public static boolean addTracksToPlaylist(Context context, String playlistName, List<File> audioFiles) {
        try {
            File dbFile = context.getDatabasePath(DB_NAME);
            if (!dbFile.exists()) return false;

            SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(dbFile, null);
            db.enableWriteAheadLogging();

            // Ensure tables exist (in case DB was just created).
            db.execSQL("CREATE TABLE IF NOT EXISTS music_sideloaded_playlist (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS music_sideloaded_playlist_track (" +
                    "playlist_track_pair_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "playlist_id INTEGER NOT NULL, audio_media_id INTEGER NOT NULL, " +
                    "position INTEGER, FOREIGN KEY(playlist_id) REFERENCES music_sideloaded_playlist(id) ON DELETE CASCADE)");

            // Find playlist by name.
            Cursor cursor = db.rawQuery(
                    "SELECT id FROM music_sideloaded_playlist WHERE title = ? ORDER BY id DESC LIMIT 1",
                    new String[]{playlistName});

            long playlistId = -1;
            if (cursor != null && cursor.moveToFirst()) {
                playlistId = cursor.getLong(0);
                cursor.close();
            }
            if (cursor != null) cursor.close();

            if (playlistId < 0) {
                // Playlist doesn't exist (e.g. after reinstall) — create it.
                Log.d(TAG, "Playlist not found, creating: " + playlistName);
                ContentValues playlistValues = new ContentValues();
                playlistValues.put("title", playlistName);
                playlistId = db.insert("music_sideloaded_playlist", null, playlistValues);
                if (playlistId < 0) {
                    Log.e(TAG, "Failed to create playlist: " + playlistName);
                    db.close();
                    return false;
                }
            }

            // Get current max position.
            Cursor posCursor = db.rawQuery(
                    "SELECT MAX(position) FROM music_sideloaded_playlist_track WHERE playlist_id = ?",
                    new String[]{String.valueOf(playlistId)});
            int position = 0;
            if (posCursor != null && posCursor.moveToFirst()) {
                position = posCursor.getInt(0) + 1;
            }
            if (posCursor != null) posCursor.close();

            for (File file : audioFiles) {
                long mediaId = getMediaStoreId(context, file);
                if (mediaId < 0) continue;

                ContentValues trackValues = new ContentValues();
                trackValues.put("playlist_id", playlistId);
                trackValues.put("audio_media_id", mediaId);
                trackValues.put("position", position++);
                db.insert("music_sideloaded_playlist_track", null, trackValues);
            }

            db.close();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "addTracksToPlaylist error", e);
            return false;
        }
    }

    /**
     * Gets the MediaStore audio ID for a file.
     */
    private static long getMediaStoreId(Context context, File file) {
        try {
            String[] projection = {MediaStore.Audio.Media._ID};
            String selection = MediaStore.Audio.Media.DATA + "=?";
            String[] selectionArgs = {file.getAbsolutePath()};

            Cursor cursor = context.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection, selection, selectionArgs, null);

            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                cursor.close();
                return id;
            }
            if (cursor != null) cursor.close();

            // Try with display name if absolute path didn't work.
            selection = MediaStore.Audio.Media.DISPLAY_NAME + "=?";
            selectionArgs = new String[]{file.getName()};
            cursor = context.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection, selection, selectionArgs, null);

            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                cursor.close();
                return id;
            }
            if (cursor != null) cursor.close();
        } catch (Exception e) {
            Log.e(TAG, "getMediaStoreId error for " + file.getName(), e);
        }
        return -1;
    }
}
