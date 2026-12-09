package com.drath.arenaframelogger;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Shows the screenshots saved for one game (newest first), so a result the screen reader
 * missed can be checked and set with one tap.
 */
public class FramesActivity extends Activity {

    static final String EXTRA_ID = "match_id";
    static final String EXTRA_ZIP = "zip";
    private static final int KEEP_CACHED = 3;

    private String matchId;
    private final List<File> frames = new ArrayList<>();
    private boolean newestFirst = true;
    private TextView status;
    private ListView list;
    private FrameAdapter adapter;
    private int pad;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        matchId = getIntent().getStringExtra(EXTRA_ID);
        String zip = getIntent().getStringExtra(EXTRA_ZIP);
        pad = (int) (8 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, 0);

        status = new TextView(this);
        status.setText("Loading screenshots…");
        status.setTextSize(15);
        status.setPadding(pad, 0, pad, pad / 2);
        root.addView(status);

        LinearLayout row = new LinearLayout(this);
        Button win = new Button(this);
        win.setText("It was a WIN");
        win.setOnClickListener(v -> markResult("W"));
        Button loss = new Button(this);
        loss.setText("It was a LOSS");
        loss.setOnClickListener(v -> markResult("L"));
        Button order = new Button(this);
        order.setText("Oldest first");
        order.setOnClickListener(v -> {
            newestFirst = !newestFirst;
            order.setText(newestFirst ? "Oldest first" : "Newest first");
            Collections.reverse(frames);
            adapter.notifyDataSetChanged();
            list.setSelection(0);
        });
        for (Button b : new Button[]{win, loss, order})
            row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(row);

        list = new ListView(this);
        list.setDividerHeight(pad);
        adapter = new FrameAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showFull(frames.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        new Thread(() -> {
            String err = null;
            List<File> found = new ArrayList<>();
            try {
                found = extract(Uri.parse(zip));
            } catch (java.io.FileNotFoundException e) {
                err = "This game's zip is gone (only the newest 15 are kept on the phone).";
            } catch (Exception e) {
                err = "Could not open the zip: " + e.getMessage();
            }
            List<File> f2 = found;
            String e2 = err;
            runOnUiThread(() -> {
                if (e2 != null) { status.setText(e2); return; }
                frames.clear();
                frames.addAll(f2);
                Collections.reverse(frames);
                adapter.notifyDataSetChanged();
                JSONObject m = MatchStore.find(this, matchId);
                String r = m == null ? "?" : m.optString("result", "?");
                status.setText(frames.size() + " screenshots, newest first. Current result: "
                        + (r.equals("W") ? "WIN" : r.equals("L") ? "LOSS" : "not set") + ". Tap one to enlarge.");
            });
        }).start();
    }

    /** Unzips the game's JPEGs into the cache (once) and returns them oldest first. */
    private List<File> extract(Uri zip) throws Exception {
        File base = new File(getCacheDir(), "frames");
        File dir = new File(base, matchId);
        File done = new File(dir, ".done");
        if (!done.exists()) {
            trimCache(base);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = getContentResolver().openInputStream(zip);
                 ZipInputStream zin = new ZipInputStream(in)) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    String name = new File(e.getName()).getName();
                    if (e.isDirectory() || !name.endsWith(".jpg")) continue;
                    try (OutputStream os = new FileOutputStream(new File(dir, name))) {
                        int r;
                        while ((r = zin.read(buf)) > 0) os.write(buf, 0, r);
                    }
                }
            }
            //noinspection ResultOfMethodCallIgnored
            done.createNewFile();
        }
        File[] jpgs = dir.listFiles((d, n) -> n.endsWith(".jpg"));
        if (jpgs == null) jpgs = new File[0];
        Arrays.sort(jpgs);
        return new ArrayList<>(Arrays.asList(jpgs));
    }

    /** Keeps only the most recently opened games' frames in the cache. */
    private void trimCache(File base) {
        File[] dirs = base.listFiles(File::isDirectory);
        if (dirs == null || dirs.length < KEEP_CACHED) return;
        Arrays.sort(dirs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = KEEP_CACHED - 1; i < dirs.length; i++) {
            File[] files = dirs[i].listFiles();
            if (files != null) for (File f : files) //noinspection ResultOfMethodCallIgnored
                f.delete();
            //noinspection ResultOfMethodCallIgnored
            dirs[i].delete();
        }
    }

    private void markResult(String r) {
        JSONObject m = MatchStore.find(this, matchId);
        if (m == null) { Toast.makeText(this, "Match not found", Toast.LENGTH_SHORT).show(); return; }
        try {
            m.put("result", r);
            m.put("reviewed", true);
        } catch (Exception ignored) {}
        MatchStore.upsert(this, m);
        Uploader.uploadResultAsync(this, m);
        Toast.makeText(this, "Saved as " + (r.equals("W") ? "WIN" : "LOSS"), Toast.LENGTH_SHORT).show();
        status.setText(frames.size() + " screenshots. Result set: " + (r.equals("W") ? "WIN" : "LOSS") + ".");
    }

    private static String caption(File f) {
        // NNNN_tSSSSS.jpg -> "Frame N · m:ss"
        String n = f.getName();
        try {
            int frame = Integer.parseInt(n.substring(0, 4));
            int sec = Integer.parseInt(n.substring(6, 11));
            return String.format(Locale.US, "Frame %d  ·  %d:%02d into the game", frame, sec / 60, sec % 60);
        } catch (Exception e) {
            return n;
        }
    }

    private static Bitmap decode(File f, int sample) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    private void showFull(File f) {
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView iv = new ImageView(this);
        iv.setBackgroundColor(Color.BLACK);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(decode(f, 1));
        iv.setOnClickListener(v -> d.dismiss());
        d.setContentView(iv);
        d.show();
    }

    private class FrameAdapter extends BaseAdapter {
        @Override public int getCount() { return frames.size(); }
        @Override public Object getItem(int i) { return frames.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout cell;
            ImageView iv;
            TextView cap;
            if (convert instanceof LinearLayout) {
                cell = (LinearLayout) convert;
                iv = (ImageView) cell.getChildAt(0);
                cap = (TextView) cell.getChildAt(1);
                Object old = iv.getTag();
                iv.setImageBitmap(null);
                if (old instanceof Bitmap) ((Bitmap) old).recycle();
            } else {
                cell = new LinearLayout(FramesActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                iv = new ImageView(FramesActivity.this);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cell.addView(iv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                cap = new TextView(FramesActivity.this);
                cap.setGravity(Gravity.CENTER);
                cap.setTextSize(13);
                cell.addView(cap);
            }
            File f = frames.get(i);
            Bitmap b = decode(f, 2);
            iv.setImageBitmap(b);
            iv.setTag(b);
            cap.setText(caption(f));
            return cell;
        }
    }
}
