package com.example.travelapp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class WikiCatalogLoader {
    interface Operation { void run(WikiCatalog catalog) throws IOException, JSONException; }
    interface Result { void deliver(List<WikiCatalog.Item> cache, boolean failed); }
    interface GuideResult { void deliver(Map<String, OfflineGuides.Guide> guides, boolean failed); }

    private static final ExecutorService REQUESTS = Executors.newSingleThreadExecutor();
    private static final ExecutorService PHOTOS = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> BITMAPS = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private static final Map<String, List<WeakReference<ImageView>>> PHOTO_REQUESTS = new HashMap<>();
    private static final LruCache<String, Long> PHOTO_FAILURES = new LruCache<>(80);
    private static WikiCatalog instance;
    private final WikiCatalog catalog;
    private final OfflineGuides saved;

    WikiCatalogLoader(Context context) {
        saved = new OfflineGuides(new File(context.getNoBackupFilesDir(), "saved-guides"));
        synchronized (WikiCatalogLoader.class) {
            if (instance == null) instance = new WikiCatalog(context.getApplicationContext());
            catalog = instance;
        }
    }

    void request(Operation operation, Result result) {
        REQUESTS.execute(() -> {
            boolean error = false;
            try {
                operation.run(catalog);
            } catch (IOException | JSONException exception) {
                Log.w("WikiCatalog", "Public catalog request failed", exception);
                error = true;
            }
            List<WikiCatalog.Item> snapshot = catalog.snapshot();
            boolean failed = error;
            MAIN.post(() -> result.deliver(snapshot, failed));
        });
    }

    void updateGuides(String owner, String save, java.util.Set<String> remove, GuideResult result) {
        REQUESTS.execute(() -> {
            boolean error = false;
            for (String id : remove) saved.remove(owner, id);
            if (save != null) {
                try {
                    catalog.saveOfflineGuide(owner, save, saved);
                } catch (IOException | JSONException exception) {
                    Log.w("WikiCatalog", "Offline guide could not be saved", exception);
                    error = true;
                }
            }
            Map<String, OfflineGuides.Guide> guides = saved.read(owner);
            boolean failed = error;
            MAIN.post(() -> result.deliver(guides, failed));
        });
    }

    void bindPhoto(ImageView view, WikiCatalog.Item item) {
        String key = item.photoUrl;
        view.setTag(key);
        view.setImageDrawable(null);
        view.setVisibility(View.GONE);
        if (key.isEmpty()) return;
        Bitmap cached = BITMAPS.get(key);
        if (cached != null) {
            showPhoto(view, cached);
            return;
        }
        Long failedAt = PHOTO_FAILURES.get(key);
        if (item.savedPhoto == null && failedAt != null && SystemClock.elapsedRealtime() - failedAt < 30_000) return;
        List<WeakReference<ImageView>> views = PHOTO_REQUESTS.get(key);
        if (views != null) {
            views.add(new WeakReference<>(view));
            return;
        }
        views = new ArrayList<>();
        views.add(new WeakReference<>(view));
        PHOTO_REQUESTS.put(key, views);
        PHOTOS.execute(() -> {
            Bitmap bitmap = null;
            try {
                File file = catalog.photoFile(item);
                if (file != null) {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(file.getPath(), options);
                    if (options.outWidth > 0 && options.outHeight > 0) {
                        options.inSampleSize = 1;
                        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 960) {
                            options.inSampleSize *= 2;
                        }
                        options.inJustDecodeBounds = false;
                        bitmap = BitmapFactory.decodeFile(file.getPath(), options);
                    }
                }
            } catch (IOException error) {
                Log.d("WikiCatalog", "Thumbnail unavailable", error);
            }
            Bitmap image = bitmap;
            MAIN.post(() -> {
                List<WeakReference<ImageView>> waiting = PHOTO_REQUESTS.remove(key);
                if (image == null) {
                    PHOTO_FAILURES.put(key, SystemClock.elapsedRealtime());
                    return;
                }
                BITMAPS.put(key, image);
                if (waiting == null) return;
                for (WeakReference<ImageView> target : waiting) {
                    ImageView candidate = target.get();
                    if (candidate != null && key.equals(candidate.getTag())) showPhoto(candidate, image);
                }
            });
        });
    }

    private static void showPhoto(ImageView target, Bitmap image) {
        target.setImageBitmap(image);
        target.setVisibility(View.VISIBLE);
    }
}
