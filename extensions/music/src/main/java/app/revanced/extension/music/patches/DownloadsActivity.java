package app.revanced.extension.music.patches;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.MediaPlayer;
import android.os.Environment;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Full-screen dialog that lists downloaded songs and plays them.
 */
public class DownloadsActivity {

    private static final String TAG = "ReVancedDownloads";
    private static MediaPlayer mediaPlayer;

    public static void show(Context context) {
        try {
            Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.parseColor("#0f0f0f"));
            root.setPadding(dp(context, 16), dp(context, 48), dp(context, 16), dp(context, 16));

            // Header with back button and title
            LinearLayout header = new LinearLayout(context);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0, 0, 0, dp(context, 16));

            TextView back = new TextView(context);
            back.setText("←");
            back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
            back.setTextColor(Color.WHITE);
            back.setPadding(0, 0, dp(context, 16), 0);
            back.setOnClickListener(v -> dialog.dismiss());
            header.addView(back);

            TextView title = new TextView(context);
            title.setText("Downloads");
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            title.setTextColor(Color.WHITE);
            header.addView(title);

            root.addView(header);

            // Now playing bar
            TextView nowPlaying = new TextView(context);
            nowPlaying.setTextColor(Color.parseColor("#aaaaaa"));
            nowPlaying.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            nowPlaying.setPadding(0, 0, 0, dp(context, 12));
            nowPlaying.setVisibility(View.GONE);
            root.addView(nowPlaying);

            // Song list
            ScrollView scroll = new ScrollView(context);
            LinearLayout list = new LinearLayout(context);
            list.setOrientation(LinearLayout.VERTICAL);

            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_MUSIC), "ReVancedMusic");

            if (dir.exists() && dir.isDirectory()) {
                File[] files = dir.listFiles((d, name) ->
                        name.endsWith(".m4a") || name.endsWith(".mp3") || name.endsWith(".ogg"));

                if (files != null && files.length > 0) {
                    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());

                    for (File file : files) {
                        list.addView(createSongItem(context, file, nowPlaying, list));
                    }
                } else {
                    list.addView(createEmptyView(context));
                }
            } else {
                list.addView(createEmptyView(context));
            }

            scroll.addView(list);
            root.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            dialog.setContentView(root);
            dialog.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.parseColor("#0f0f0f")));

            dialog.setOnDismissListener(d -> {
                if (mediaPlayer != null) {
                    mediaPlayer.release();
                    mediaPlayer = null;
                }
            });

            dialog.show();
        } catch (Exception e) {
            Log.e(TAG, "show error", e);
            Toast.makeText(context, "Error opening downloads", Toast.LENGTH_SHORT).show();
        }
    }

    private static View createSongItem(Context ctx, File file, TextView nowPlaying, ViewGroup list) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 8), dp(ctx, 14), dp(ctx, 8), dp(ctx, 14));

        // Icon
        TextView icon = new TextView(ctx);
        icon.setText("♪");
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        icon.setTextColor(Color.parseColor("#ff4444"));
        icon.setPadding(0, 0, dp(ctx, 16), 0);
        row.addView(icon);

        // Song info
        LinearLayout info = new LinearLayout(ctx);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String name = file.getName().replaceAll("\\.(m4a|mp3|ogg)$", "");

        TextView songName = new TextView(ctx);
        songName.setText(name);
        songName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        songName.setTextColor(Color.WHITE);
        songName.setSingleLine(true);
        info.addView(songName);

        TextView size = new TextView(ctx);
        long kb = file.length() / 1024;
        size.setText(kb > 1024 ? (kb / 1024) + " MB" : kb + " KB");
        size.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        size.setTextColor(Color.parseColor("#888888"));
        info.addView(size);

        row.addView(info);

        // Play on tap
        row.setOnClickListener(v -> {
            try {
                if (mediaPlayer != null) mediaPlayer.release();
                mediaPlayer = new MediaPlayer();
                mediaPlayer.setDataSource(file.getAbsolutePath());
                mediaPlayer.prepare();
                mediaPlayer.start();
                nowPlaying.setText("▶ " + name);
                nowPlaying.setVisibility(View.VISIBLE);
                mediaPlayer.setOnCompletionListener(mp -> nowPlaying.setText("■ " + name));
            } catch (Exception e) {
                Log.e(TAG, "play error", e);
                Toast.makeText(ctx, "Error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        // Delete on long press
        row.setOnLongClickListener(v -> {
            if (file.delete()) {
                Toast.makeText(ctx, "Deleted: " + name, Toast.LENGTH_SHORT).show();
                list.removeView(row);
            }
            return true;
        });

        return row;
    }

    private static View createEmptyView(Context ctx) {
        TextView empty = new TextView(ctx);
        empty.setText("No downloaded songs.\nShare a song to download it.");
        empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        empty.setTextColor(Color.parseColor("#888888"));
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, dp(ctx, 64), 0, 0);
        return empty;
    }

    private static int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }
}
