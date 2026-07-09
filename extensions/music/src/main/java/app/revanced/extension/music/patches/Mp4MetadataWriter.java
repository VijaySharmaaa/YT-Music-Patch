package app.revanced.extension.music.patches;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Writes iTunes-style metadata into M4A files and parses YouTube Music description for metadata.
 */
public class Mp4MetadataWriter {

    private static final String TAG = "ReVancedMeta";

    /**
     * Parsed metadata from YouTube's shortDescription.
     */
    public static class SongMetadata {
        public String title;
        public String artists;    // "Adnan Dhool, Momina Mustehsan, Rabi Ahmed"
        public String album;      // "Ek Villain"
        public String year;       // "2014"
        public String composers;  // "Adnan Dhool, Rabi Ahmed"

        @Override
        public String toString() {
            return "SongMetadata{title=" + title + ", artists=" + artists +
                    ", album=" + album + ", year=" + year + ", composers=" + composers + "}";
        }
    }

    /**
     * Parses the YouTube shortDescription to extract music metadata.
     * Format:
     *   Provided to YouTube by {label}
     *   (empty)
     *   Title · Artist1 · Artist2
     *   (empty)
     *   Album Name
     *   (empty)
     *   ℗ Label
     *   (empty)
     *   Released on: YYYY-MM-DD
     *   (empty)
     *   Credits...
     */
    public static SongMetadata parseDescription(String title, String author, String shortDescription) {
        SongMetadata meta = new SongMetadata();
        meta.title = title;
        // Default artist from author field (strip "- Topic").
        meta.artists = author != null ? author.replaceAll("\\s*-\\s*Topic$", "").trim() : null;

        if (shortDescription == null || shortDescription.isEmpty()) return meta;

        try {
            String[] lines = shortDescription.split("\n");

            // Find the "Title · Artist1 · Artist2" line (contains " · ").
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.contains(" · ") && !line.startsWith("Provided to")) {
                    // Extract artists from "Title · Artist1 · Artist2 · Artist3"
                    String[] parts = line.split(" · ");
                    if (parts.length > 1) {
                        StringBuilder artists = new StringBuilder();
                        for (int j = 1; j < parts.length; j++) {
                            if (artists.length() > 0) artists.append(", ");
                            artists.append(parts[j].trim());
                        }
                        meta.artists = artists.toString();
                    }

                    // Album is typically 2 lines after (skip empty line).
                    for (int j = i + 1; j < lines.length && j <= i + 3; j++) {
                        String albumLine = lines[j].trim();
                        if (!albumLine.isEmpty() && !albumLine.startsWith("℗") &&
                                !albumLine.startsWith("Released on")) {
                            meta.album = albumLine;
                            break;
                        }
                    }
                    break;
                }
            }

            // Find "Released on: YYYY-MM-DD".
            for (String line : lines) {
                line = line.trim();
                if (line.startsWith("Released on:")) {
                    String date = line.substring("Released on:".length()).trim();
                    if (date.length() >= 4) {
                        meta.year = date.substring(0, 4); // Just the year
                    }
                    break;
                }
            }

            // Extract composers from "Composer" or "Lyricist" credits.
            StringBuilder composers = new StringBuilder();
            for (String line : lines) {
                line = line.trim();
                if (line.startsWith("Composer") || line.startsWith("Lyricist")) {
                    // Format: "Composer, Lyricist: Name"
                    int colonIdx = line.indexOf(":");
                    if (colonIdx >= 0) {
                        String name = line.substring(colonIdx + 1).trim();
                        if (!name.isEmpty() && !composers.toString().contains(name)) {
                            if (composers.length() > 0) composers.append(", ");
                            composers.append(name);
                        }
                    }
                }
            }
            if (composers.length() > 0) {
                meta.composers = composers.toString();
            }
        } catch (Exception e) {
            Log.e(TAG, "parseDescription error", e);
        }

        Log.d(TAG, "Parsed: " + meta);
        return meta;
    }

    /**
     * Embeds metadata into an M4A file.
     */
    public static void embedMetadata(File file, SongMetadata meta, String videoId) {
        embedMetadata(file, meta, videoId, null);
    }

    public static void embedMetadata(File file, SongMetadata meta, String videoId, String extraThumbnailUrl) {
        try {
            Log.d(TAG, "Embedding metadata for: " + meta);

            byte[] coverArt = downloadThumbnail(videoId, extraThumbnailUrl);
            byte[] ilstData = buildIlstAtom(meta, coverArt);
            if (ilstData == null || ilstData.length == 0) return;

            byte[] original = readFile(file);
            if (original == null) return;

            byte[] patched = injectMetadata(original, ilstData);
            if (patched == null) {
                Log.w(TAG, "Could not inject metadata — moov atom not found");
                return;
            }

            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(patched);
            }

            Log.d(TAG, "Metadata embedded successfully");
        } catch (Exception e) {
            Log.e(TAG, "embedMetadata error (file still valid)", e);
        }
    }

    public static byte[] downloadThumbnailPublic(String videoId) {
        return downloadThumbnail(videoId, null);
    }

    private static byte[] downloadThumbnail(String videoId, String extraUrl) {
        // Build URL list — try extra URL first (may be higher res from API),
        // then standard YouTube thumbnails in descending quality.
        java.util.List<String> urls = new java.util.ArrayList<>();
        if (extraUrl != null && !extraUrl.isEmpty()) {
            // If the API thumbnail URL supports size params, request max resolution.
            if (extraUrl.contains("=w") || extraUrl.contains("=s")) {
                urls.add(extraUrl.replaceAll("=w\\d+-h\\d+.*", "=w1200-h1200-l90-rj"));
                urls.add(extraUrl.replaceAll("=s\\d+.*", "=s1200-rj"));
            }
            urls.add(extraUrl);
        }
        urls.add("https://i.ytimg.com/vi/" + videoId + "/maxresdefault.jpg");
        urls.add("https://i.ytimg.com/vi/" + videoId + "/sddefault.jpg");
        urls.add("https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg");

        for (String url : urls) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");

                if (conn.getResponseCode() == 200) {
                    byte[] data = readStream(conn.getInputStream());
                    conn.disconnect();
                    if (data.length > 1000) {
                        Log.d(TAG, "Downloaded thumbnail: " + data.length + " bytes from " + url);
                        return cropToSquare(data);
                    }
                }
                conn.disconnect();
            } catch (Exception e) {
                Log.d(TAG, "Thumbnail URL failed: " + url);
            }
        }
        return null;
    }

    private static byte[] buildIlstAtom(SongMetadata meta, byte[] coverArt) {
        ByteArrayOutputStream ilst = new ByteArrayOutputStream();

        try {
            // ©nam = title
            if (meta.title != null && !meta.title.isEmpty()) {
                ilst.write(buildTextAtom(new byte[]{(byte) 0xA9, 'n', 'a', 'm'}, meta.title));
            }
            // ©ART = artists
            if (meta.artists != null && !meta.artists.isEmpty()) {
                ilst.write(buildTextAtom(new byte[]{(byte) 0xA9, 'A', 'R', 'T'}, meta.artists));
            }
            // ©alb = album
            if (meta.album != null && !meta.album.isEmpty()) {
                ilst.write(buildTextAtom(new byte[]{(byte) 0xA9, 'a', 'l', 'b'}, meta.album));
            }
            // ©day = year
            if (meta.year != null && !meta.year.isEmpty()) {
                ilst.write(buildTextAtom(new byte[]{(byte) 0xA9, 'd', 'a', 'y'}, meta.year));
            }
            // ©wrt = composer
            if (meta.composers != null && !meta.composers.isEmpty()) {
                ilst.write(buildTextAtom(new byte[]{(byte) 0xA9, 'w', 'r', 't'}, meta.composers));
            }
            // covr = cover art
            if (coverArt != null && coverArt.length > 0) {
                ilst.write(buildCoverAtom(coverArt));
            }
        } catch (Exception e) {
            Log.e(TAG, "buildIlstAtom error", e);
            return null;
        }

        byte[] ilstContent = ilst.toByteArray();
        if (ilstContent.length == 0) return null;
        return wrapAtom("ilst", ilstContent);
    }

    private static byte[] buildTextAtom(byte[] atomType, String text) {
        byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
        int dataSize = 16 + textBytes.length;
        ByteBuffer dataBuf = ByteBuffer.allocate(dataSize);
        dataBuf.putInt(dataSize);
        dataBuf.put("data".getBytes(StandardCharsets.US_ASCII));
        dataBuf.putInt(1); // UTF-8 text
        dataBuf.putInt(0); // locale
        dataBuf.put(textBytes);

        int outerSize = 8 + dataSize;
        ByteBuffer outer = ByteBuffer.allocate(outerSize);
        outer.putInt(outerSize);
        outer.put(atomType);
        outer.put(dataBuf.array());
        return outer.array();
    }

    private static byte[] buildCoverAtom(byte[] imageData) {
        int dataSize = 16 + imageData.length;
        ByteBuffer dataBuf = ByteBuffer.allocate(dataSize);
        dataBuf.putInt(dataSize);
        dataBuf.put("data".getBytes(StandardCharsets.US_ASCII));
        dataBuf.putInt(13); // JPEG
        dataBuf.putInt(0);
        dataBuf.put(imageData);

        int outerSize = 8 + dataSize;
        ByteBuffer outer = ByteBuffer.allocate(outerSize);
        outer.putInt(outerSize);
        outer.put("covr".getBytes(StandardCharsets.US_ASCII));
        outer.put(dataBuf.array());
        return outer.array();
    }

    private static byte[] wrapAtom(String name, byte[] content) {
        int size = 8 + content.length;
        ByteBuffer buf = ByteBuffer.allocate(size);
        buf.putInt(size);
        buf.put(name.getBytes(StandardCharsets.US_ASCII));
        buf.put(content);
        return buf.array();
    }

    private static byte[] injectMetadata(byte[] fileData, byte[] ilstAtom) {
        int moovPos = findAtom(fileData, "moov", 0);
        if (moovPos < 0) return null;

        int moovSize = readInt(fileData, moovPos);
        int mdatPos = findAtom(fileData, "mdat", 0);

        byte[] hdlr = buildHdlrAtom();
        byte[] metaContent = new byte[4 + hdlr.length + ilstAtom.length];
        System.arraycopy(hdlr, 0, metaContent, 4, hdlr.length);
        System.arraycopy(ilstAtom, 0, metaContent, 4 + hdlr.length, ilstAtom.length);
        byte[] metaAtom = wrapAtom("meta", metaContent);
        byte[] udtaAtom = wrapAtom("udta", metaAtom);

        int insertPos = moovPos + moovSize;
        int newMoovSize = moovSize + udtaAtom.length;
        int shift = udtaAtom.length;

        byte[] result = new byte[fileData.length + shift];
        System.arraycopy(fileData, 0, result, 0, insertPos);
        System.arraycopy(udtaAtom, 0, result, insertPos, shift);
        System.arraycopy(fileData, insertPos, result, insertPos + shift,
                fileData.length - insertPos);

        // Update moov size.
        ByteBuffer.wrap(result, moovPos, 4).putInt(newMoovSize);

        // If moov is before mdat, our insert shifted all audio data offsets.
        // Fix stco (32-bit) and co64 (64-bit) chunk offset tables inside moov.
        if (mdatPos > moovPos) {
            fixChunkOffsets(result, moovPos, newMoovSize, shift);
        }

        return result;
    }

    /**
     * Fixes stco and co64 atom offsets after data insertion shifts the mdat position.
     */
    private static void fixChunkOffsets(byte[] data, int moovPos, int moovSize, int shift) {
        int searchEnd = moovPos + moovSize;

        // Fix all stco atoms (32-bit offsets).
        int pos = moovPos + 8;
        while (pos < searchEnd - 8) {
            int atomSize = readInt(data, pos);
            if (atomSize < 8 || pos + atomSize > searchEnd) break;

            if (data[pos + 4] == 's' && data[pos + 5] == 't' &&
                data[pos + 6] == 'c' && data[pos + 7] == 'o') {
                // stco: 8 header + 4 version/flags + 4 entry count + 4*N offsets
                int entryCount = readInt(data, pos + 12);
                for (int i = 0; i < entryCount; i++) {
                    int offsetPos = pos + 16 + (i * 4);
                    if (offsetPos + 4 > searchEnd) break;
                    int oldOffset = readInt(data, offsetPos);
                    ByteBuffer.wrap(data, offsetPos, 4).putInt(oldOffset + shift);
                }
                Log.d(TAG, "Fixed stco: " + entryCount + " entries shifted by " + shift);
            }

            if (data[pos + 4] == 'c' && data[pos + 5] == 'o' &&
                data[pos + 6] == '6' && data[pos + 7] == '4') {
                // co64: 8 header + 4 version/flags + 4 entry count + 8*N offsets
                int entryCount = readInt(data, pos + 12);
                for (int i = 0; i < entryCount; i++) {
                    int offsetPos = pos + 16 + (i * 8);
                    if (offsetPos + 8 > searchEnd) break;
                    long oldOffset = readLong(data, offsetPos);
                    ByteBuffer.wrap(data, offsetPos, 8).putLong(oldOffset + shift);
                }
                Log.d(TAG, "Fixed co64: " + entryCount + " entries shifted by " + shift);
            }

            // Navigate into container atoms to find nested stco/co64.
            if (isContainerAtom(data, pos)) {
                pos += 8; // Enter container
            } else {
                pos += atomSize; // Skip leaf atom
            }
        }
    }

    private static boolean isContainerAtom(byte[] data, int pos) {
        // Common container atoms that contain other atoms.
        String[] containers = {"moov", "trak", "mdia", "minf", "stbl", "udta", "meta", "dinf"};
        for (String name : containers) {
            byte[] b = name.getBytes(StandardCharsets.US_ASCII);
            if (data[pos + 4] == b[0] && data[pos + 5] == b[1] &&
                data[pos + 6] == b[2] && data[pos + 7] == b[3]) {
                return true;
            }
        }
        return false;
    }

    private static long readLong(byte[] data, int offset) {
        return ((long)(data[offset] & 0xFF) << 56) | ((long)(data[offset+1] & 0xFF) << 48) |
               ((long)(data[offset+2] & 0xFF) << 40) | ((long)(data[offset+3] & 0xFF) << 32) |
               ((long)(data[offset+4] & 0xFF) << 24) | ((long)(data[offset+5] & 0xFF) << 16) |
               ((long)(data[offset+6] & 0xFF) << 8)  | ((long)(data[offset+7] & 0xFF));
    }

    private static byte[] buildHdlrAtom() {
        ByteBuffer buf = ByteBuffer.allocate(33);
        buf.putInt(33);
        buf.put("hdlr".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(0);
        buf.putInt(0);
        buf.put("mdir".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(0);
        buf.putInt(0);
        buf.putInt(0);
        buf.put((byte) 0);
        return buf.array();
    }

    private static int findAtom(byte[] data, String name, int start) {
        byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
        int pos = start;
        while (pos < data.length - 8) {
            int size = readInt(data, pos);
            if (size < 8 || pos + size > data.length) break;
            if (data[pos + 4] == nameBytes[0] && data[pos + 5] == nameBytes[1] &&
                data[pos + 6] == nameBytes[2] && data[pos + 7] == nameBytes[3]) {
                return pos;
            }
            pos += size;
        }
        return -1;
    }

    private static int readInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) |
               ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private static byte[] cropToSquare(byte[] imageData) {
        try {
            Bitmap bmp = BitmapFactory.decodeByteArray(imageData, 0, imageData.length);
            if (bmp == null) return imageData;

            int w = bmp.getWidth();
            int h = bmp.getHeight();

            int size = Math.min(w, h);
            int x = (w - size) / 2;
            int y = (h - size) / 2;
            Bitmap cropped = Bitmap.createBitmap(bmp, x, y, size, size);
            if (cropped != bmp) bmp.recycle();

            // Keep high resolution for multi-screen support (now playing, lock screen, notification).
            // Cap at 1200x1200 to balance quality vs file size.
            if (size > 1200) {
                Bitmap scaled = Bitmap.createScaledBitmap(cropped, 1200, 1200, true);
                cropped.recycle();
                cropped = scaled;
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            cropped.compress(Bitmap.CompressFormat.JPEG, 95, out);
            cropped.recycle();
            return out.toByteArray();
        } catch (Exception e) {
            Log.d(TAG, "cropToSquare failed, using original");
            return imageData;
        }
    }

    private static byte[] readFile(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            return readStream(fis);
        } catch (Exception e) {
            Log.e(TAG, "readFile error", e);
            return null;
        }
    }

    private static byte[] readStream(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
        return baos.toByteArray();
    }
}
