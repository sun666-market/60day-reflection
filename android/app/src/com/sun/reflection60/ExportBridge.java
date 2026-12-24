package com.sun.reflection60;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** JS bridge used by the page's "导出成文件" button to write Markdown/JSON into Downloads. */
public final class ExportBridge {
    public static final String SUBDIR = "该干正事了";
    private final Context ctx;

    public ExportBridge(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    static String safeName(String filename) {
        String name = filename == null ? "" : filename;
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (name.isEmpty()) name = "该干正事了-导出.txt";
        if (name.length() > 120) {
            String ext = "";
            int dot = name.lastIndexOf('.');
            if (dot > 0 && name.length() - dot <= 8) ext = name.substring(dot);
            name = name.substring(0, Math.max(1, 120 - ext.length())) + ext;
        }
        return name;
    }

    @JavascriptInterface
    public String saveFile(String filename, String mime, String content) {
        String name = safeName(filename);
        String type = (mime == null || mime.trim().isEmpty()) ? "application/octet-stream" : mime.trim();
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        try {
            String location;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, type);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR);
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return "ERR:无法创建下载文件";
                try (OutputStream os = resolver.openOutputStream(uri)) {
                    if (os == null) return "ERR:无法写入下载文件";
                    os.write(bytes);
                    os.flush();
                }
                location = "下载/" + SUBDIR + "/" + name;
            } else {
                File base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (base == null) base = ctx.getFilesDir();
                File dir = new File(base, SUBDIR);
                if (!dir.exists() && !dir.mkdirs()) return "ERR:无法创建导出目录";
                File f = new File(dir, name);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(bytes);
                    fos.flush();
                }
                location = f.getAbsolutePath();
            }
            toast("已导出：" + location);
            return "OK:" + location;
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return "ERR:" + msg;
        }
    }

    private void toast(final String text) {
        try {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override public void run() {
                    try { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show(); } catch (Exception ignored) { }
                }
            });
        } catch (Exception ignored) { }
    }
}
