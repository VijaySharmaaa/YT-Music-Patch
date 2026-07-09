package app.revanced.extension.music.patches;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * Writes Matroska/WebM metadata tags and cover art by appending to the file.
 * YouTube WebM files use unknown-size Segments, so appending works directly.
 */
public class WebmMetadataWriter {

    private static final String TAG = "ReVancedMeta";

    public static void embedMetadata(File file, Mp4MetadataWriter.SongMetadata meta, byte[] coverArt) {
        try {
            Log.d(TAG, "Embedding WebM metadata: " + meta);

            ByteArrayOutputStream tagContent = new ByteArrayOutputStream();

            // Targets { TargetTypeValue = 50 (track) }
            byte[] ttv = ebmlElement(0x68CA, new byte[]{50});
            tagContent.write(ebmlElement(0x63C0, ttv));

            // SimpleTags
            if (meta.title != null) tagContent.write(simpleTag("TITLE", meta.title));
            if (meta.artists != null) tagContent.write(simpleTag("ARTIST", meta.artists));
            if (meta.album != null) tagContent.write(simpleTag("ALBUM", meta.album));
            if (meta.year != null) tagContent.write(simpleTag("DATE_RELEASED", meta.year));
            if (meta.composers != null) tagContent.write(simpleTag("COMPOSER", meta.composers));

            // Wrap: Tag → Tags
            byte[] tagElement = ebmlElement(0x7373, tagContent.toByteArray());
            byte[] tagsElement = ebmlElement4(0x1254C367, tagElement);

            // Append Tags to file.
            try (FileOutputStream fos = new FileOutputStream(file, true)) {
                fos.write(tagsElement);
            }

            // Append cover art as Attachments element.
            if (coverArt != null && coverArt.length > 0) {
                byte[] attachments = buildAttachments(coverArt);
                try (FileOutputStream fos = new FileOutputStream(file, true)) {
                    fos.write(attachments);
                }
            }

            Log.d(TAG, "WebM metadata embedded successfully");
        } catch (Exception e) {
            Log.e(TAG, "WebM metadata error (file still valid)", e);
        }
    }

    private static byte[] simpleTag(String name, String value) throws IOException {
        ByteArrayOutputStream st = new ByteArrayOutputStream();
        st.write(ebmlElement(0x45A3, name.getBytes(StandardCharsets.UTF_8)));
        st.write(ebmlElement(0x4487, value.getBytes(StandardCharsets.UTF_8)));
        return ebmlElement(0x67C8, st.toByteArray());
    }

    private static byte[] buildAttachments(byte[] imageData) throws IOException {
        ByteArrayOutputStream af = new ByteArrayOutputStream();
        af.write(ebmlElement(0x467E, "Cover Art".getBytes(StandardCharsets.UTF_8)));
        af.write(ebmlElement(0x466E, "cover.jpg".getBytes(StandardCharsets.UTF_8)));
        af.write(ebmlElement(0x4660, "image/jpeg".getBytes(StandardCharsets.UTF_8)));

        // FileUID — random uint64
        byte[] uid = new byte[8];
        new Random().nextBytes(uid);
        af.write(ebmlElement(0x46AE, uid));

        af.write(ebmlElement(0x465C, imageData));

        byte[] attachedFile = ebmlElement(0x61A7, af.toByteArray());
        return ebmlElement4(0x1941A469, attachedFile);
    }

    // 2-byte element ID
    private static byte[] ebmlElement(int id, byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write((id >> 8) & 0xFF);
        out.write(id & 0xFF);
        writeVint(out, data.length);
        out.write(data);
        return out.toByteArray();
    }

    // 4-byte element ID (top-level Segment children)
    private static byte[] ebmlElement4(int id, byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write((id >> 24) & 0xFF);
        out.write((id >> 16) & 0xFF);
        out.write((id >> 8) & 0xFF);
        out.write(id & 0xFF);
        writeVint(out, data.length);
        out.write(data);
        return out.toByteArray();
    }

    private static void writeVint(OutputStream out, long value) throws IOException {
        if (value < 0x7F) {
            out.write((int) (0x80 | value));
        } else if (value < 0x3FFF) {
            out.write((int) (0x40 | (value >> 8)));
            out.write((int) (value & 0xFF));
        } else if (value < 0x1FFFFF) {
            out.write((int) (0x20 | (value >> 16)));
            out.write((int) ((value >> 8) & 0xFF));
            out.write((int) (value & 0xFF));
        } else {
            out.write((int) (0x10 | (value >> 24)));
            out.write((int) ((value >> 16) & 0xFF));
            out.write((int) ((value >> 8) & 0xFF));
            out.write((int) (value & 0xFF));
        }
    }
}
