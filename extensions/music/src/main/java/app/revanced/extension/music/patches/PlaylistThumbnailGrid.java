package app.revanced.extension.music.patches;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.net.Uri;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

import app.revanced.extension.shared.Utils;

/**
 * Generates a 2x2 grid thumbnail from multiple song cover art images,
 * matching YouTube Music's playlist thumbnail style.
 */
public class PlaylistThumbnailGrid {

    private static final String TAG = "ReVancedPlaylist";
    private static final int GRID_SIZE = 1200; // Total grid size in pixels

    // Store the last generated grid URI for the thumbnail override hook.
    private static volatile String lastGridUri = null;

    /**
     * Called from bytecode hook. Replaces the playlist thumbnail with our grid if available.
     */
    @SuppressWarnings("unused")
    public static Object overrideThumbnail(Object original) {
        try {
            if (lastGridUri != null) {
                // Create a new thumbnailDetails pointing to our grid file.
                // Use reflection to call bbwv.j(Uri) which creates a thumbnailDetails from URI.
                Class<?> bbwvClass = Class.forName("defpackage.bbwv");
                java.lang.reflect.Method jMethod = null;
                for (java.lang.reflect.Method m : bbwvClass.getDeclaredMethods()) {
                    if (m.getReturnType().getName().contains("bytq") ||
                        (m.getParameterCount() == 1 && m.getParameterTypes()[0] == Uri.class)) {
                        jMethod = m;
                        break;
                    }
                }

                if (jMethod == null) {
                    // Try by finding static method that takes Uri and returns Object.
                    for (java.lang.reflect.Method m : bbwvClass.getDeclaredMethods()) {
                        if (java.lang.reflect.Modifier.isStatic(m.getModifiers()) &&
                            m.getParameterCount() == 1 &&
                            m.getParameterTypes()[0] == Uri.class) {
                            jMethod = m;
                            break;
                        }
                    }
                }

                if (jMethod != null) {
                    jMethod.setAccessible(true);
                    Object result = jMethod.invoke(null, Uri.parse(lastGridUri));
                    if (result != null) {
                        Log.d(TAG, "Overriding playlist thumbnail with grid: " + lastGridUri);
                        String used = lastGridUri;
                        lastGridUri = null; // Only use once.
                        return result;
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "overrideThumbnail error", e);
        }
        return original;
    }

    /**
     * Generates a 2x2 grid thumbnail from the first 4 video IDs.
     * Saves to app's files directory and returns the file URI.
     *
     * @param videoIds List of video IDs (uses first 4)
     * @param playlistName Used for the filename
     * @return File URI string, or null on failure
     */
    public static String generateGridThumbnail(List<String> videoIds, String playlistName) {
        try {
            Context context = Utils.getContext();
            if (context == null) return null;

            int count = Math.min(videoIds.size(), 4);
            if (count == 0) return null;

            Bitmap[] thumbnails = new Bitmap[count];
            for (int i = 0; i < count; i++) {
                thumbnails[i] = downloadAndCropThumbnail(videoIds.get(i));
            }

            Bitmap grid = createGrid(thumbnails, count);
            if (grid == null) return null;

            // Save to app's files directory.
            File dir = new File(context.getFilesDir(), "playlist_thumbnails");
            if (!dir.exists()) dir.mkdirs();

            String safeName = playlistName != null
                    ? playlistName.replaceAll("[^a-zA-Z0-9._\\- ]", "_")
                    : "playlist";
            File gridFile = new File(dir, safeName + "_grid.jpg");

            FileOutputStream fos = new FileOutputStream(gridFile);
            grid.compress(Bitmap.CompressFormat.JPEG, 95, fos);
            fos.close();
            grid.recycle();

            for (Bitmap b : thumbnails) {
                if (b != null) b.recycle();
            }

            String uri = Uri.fromFile(gridFile).toString();
            lastGridUri = uri;
            Log.d(TAG, "Generated grid thumbnail: " + uri);
            return uri;
        } catch (Exception e) {
            Log.e(TAG, "generateGridThumbnail error", e);
            return null;
        }
    }

    /**
     * Creates a 2x2 grid bitmap from up to 4 thumbnails.
     */
    private static Bitmap createGrid(Bitmap[] thumbnails, int count) {
        int gridSize = GRID_SIZE;
        int halfSize = gridSize / 2;

        Bitmap grid = Bitmap.createBitmap(gridSize, gridSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(grid);

        // Fill with dark background.
        canvas.drawColor(0xFF1A1A1A);

        if (count == 1 && thumbnails[0] != null) {
            // Single image — fill the whole grid.
            Bitmap scaled = Bitmap.createScaledBitmap(thumbnails[0], gridSize, gridSize, true);
            canvas.drawBitmap(scaled, 0, 0, null);
            scaled.recycle();
        } else if (count == 2) {
            // Two images — side by side.
            for (int i = 0; i < 2; i++) {
                if (thumbnails[i] != null) {
                    Bitmap scaled = Bitmap.createScaledBitmap(thumbnails[i], halfSize, gridSize, true);
                    canvas.drawBitmap(scaled, i * halfSize, 0, null);
                    scaled.recycle();
                }
            }
        } else if (count == 3) {
            // Three images — 2 on top, 1 on bottom left.
            for (int i = 0; i < 2; i++) {
                if (thumbnails[i] != null) {
                    Bitmap scaled = Bitmap.createScaledBitmap(thumbnails[i], halfSize, halfSize, true);
                    canvas.drawBitmap(scaled, i * halfSize, 0, null);
                    scaled.recycle();
                }
            }
            if (thumbnails[2] != null) {
                Bitmap scaled = Bitmap.createScaledBitmap(thumbnails[2], halfSize, halfSize, true);
                canvas.drawBitmap(scaled, 0, halfSize, null);
                scaled.recycle();
            }
        } else {
            // Four images — 2x2 grid.
            for (int i = 0; i < 4; i++) {
                if (thumbnails[i] != null) {
                    int x = (i % 2) * halfSize;
                    int y = (i / 2) * halfSize;
                    Bitmap scaled = Bitmap.createScaledBitmap(thumbnails[i], halfSize, halfSize, true);
                    canvas.drawBitmap(scaled, x, y, null);
                    scaled.recycle();
                }
            }
        }

        return grid;
    }

    /**
     * Downloads and center-crops a thumbnail to square.
     */
    private static Bitmap downloadAndCropThumbnail(String videoId) {
        String[] urls = {
            "https://i.ytimg.com/vi/" + videoId + "/maxresdefault.jpg",
            "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg",
        };

        for (String url : urls) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");

                if (conn.getResponseCode() == 200) {
                    Bitmap bmp = BitmapFactory.decodeStream(conn.getInputStream());
                    conn.disconnect();
                    if (bmp != null) {
                        // Center crop to square.
                        int w = bmp.getWidth();
                        int h = bmp.getHeight();
                        int size = Math.min(w, h);
                        int x = (w - size) / 2;
                        int y = (h - size) / 2;
                        Bitmap cropped = Bitmap.createBitmap(bmp, x, y, size, size);
                        if (cropped != bmp) bmp.recycle();
                        return cropped;
                    }
                }
                conn.disconnect();
            } catch (Exception e) {
                Log.d(TAG, "Thumbnail download failed: " + url);
            }
        }
        return null;
    }
}
