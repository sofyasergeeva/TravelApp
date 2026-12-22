package com.example.travelapp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.gms.tasks.Task;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.Blob;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class TripPhoto {
    static final int LIMIT = 200 * 1024;
    private static final int SLOTS = 24;
    private static final ExecutorService IMAGES = Executors.newSingleThreadExecutor();
    private final AppCompatActivity activity;
    private final Consumer<Task<Void>> write;
    private final ActivityResultLauncher<String[]> picker;
    private Panel picked;

    TripPhoto(AppCompatActivity activity, Consumer<Task<Void>> write) {
        this.activity = activity;
        this.write = write;
        picker = activity.registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::selected);
    }

    void bind(LinearLayout form, DocumentSnapshot stop, List<DocumentSnapshot> stops) {
        new Panel(form, stop, stops);
    }

    private final class Panel implements View.OnAttachStateChangeListener {
        final DocumentReference stop;
        final List<DocumentSnapshot> siblings;
        final String uid;
        final LinearLayout box;
        final TextView label, replace, remove;
        final ImageView preview;
        ListenerRegistration stopListener, photoListener;
        String slot, decodingSlot;
        Blob displayed;
        boolean visited, busy;

        Panel(LinearLayout parent, DocumentSnapshot snapshot, List<DocumentSnapshot> siblings) {
            stop = snapshot.getReference();
            uid = FirebaseAuth.getInstance().getUid();
            this.siblings = new ArrayList<>(siblings);
            slot = snapshot.getString("photoSlot");
            visited = Boolean.TRUE.equals(snapshot.getBoolean("visited"));
            box = TripUi.panel(parent, R.drawable.travel_tonal_panel);
            TripUi.text(box, "Личное фото", R.style.TextAppearance_TravelApp_Card);
            preview = new ImageView(activity);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.setContentDescription("Личная фотография");
            preview.setBackgroundResource(R.drawable.travel_photo_outline);
            preview.setClipToOutline(true);
            preview.setVisibility(View.GONE);
            box.addView(preview, new LinearLayout.LayoutParams(-1, TripUi.size(activity, R.dimen.travel_photo_detail)));
            label = TripUi.text(box, "", R.style.TextAppearance_TravelApp_Meta);
            replace = TripUi.action(box, "Добавить фото", R.layout.item_travel_tonal, () -> {
                if (!valid()) return;
                picked = this;
                picker.launch(new String[]{"image/*"});
            });
            remove = TripUi.action(box, "Удалить фото", R.layout.item_travel_quiet, () ->
                    TripUi.confirmDanger(activity, "Удалить личное фото?", "Удалить", this::delete));
            remove.setTextColor(androidx.core.content.ContextCompat.getColor(activity, R.color.travel_error));
            preview.setOnClickListener(v -> {
                if (preview.getDrawable() == null) return;
                ImageView image = new ImageView(activity);
                image.setAdjustViewBounds(true);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                image.setContentDescription("Личная фотография");
                image.setBackgroundResource(R.color.travel_ink);
                image.setMaxHeight(Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.65f));
                image.setImageDrawable(preview.getDrawable());
                TripUi.alert(activity).setTitle("Личное фото").setView(image).setPositiveButton("Закрыть", null).show();
            });
            box.addOnAttachStateChangeListener(this);
            controls();
        }

        boolean valid() {
            return uid != null && uid.equals(FirebaseAuth.getInstance().getUid())
                    && box.isAttachedToWindow() && !activity.isDestroyed();
        }

        @Override public void onViewAttachedToWindow(View view) {
            observePhoto();
            stopListener = stop.addSnapshotListener(MetadataChanges.INCLUDE, (data, error) -> {
                if (!valid() || data == null || !data.exists()) return;
                visited = Boolean.TRUE.equals(data.getBoolean("visited"));
                String newSlot = data.getString("photoSlot");
                if (!java.util.Objects.equals(slot, newSlot)) {
                    slot = newSlot;
                    observePhoto();
                }
                controls();
            });
        }

        @Override public void onViewDetachedFromWindow(View view) {
            if (stopListener != null) stopListener.remove();
            if (photoListener != null) photoListener.remove();
            if (picked == this) picked = null;
        }

        void controls() {
            replace.setEnabled(visited && !busy);
            replace.setText(slot == null ? "Добавить фото" : "Заменить фото");
            remove.setVisibility(slot == null ? View.GONE : View.VISIBLE);
            remove.setEnabled(!busy);
            if (!visited && slot == null && !busy) label.setText("Сначала отметьте посещение и сохраните место.");
        }

        DocumentReference ref(String selected) {
            return stop.getParent().getParent().collection("photos").document(selected);
        }

        void observePhoto() {
            if (photoListener != null) photoListener.remove();
            preview.setVisibility(View.GONE);
            displayed = null;
            decodingSlot = null;
            if (slot == null) { label.setText(""); return; }
            String observed = slot;
            label.setText("Загружаем фото…");
            photoListener = ref(observed).addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                if (!valid() || !observed.equals(slot)) return;
                if (error != null || snapshot == null || !snapshot.exists()) {
                    label.setText("Фото ещё не загружено или недоступно.");
                    return;
                }
                label.setText(snapshot.getMetadata().hasPendingWrites() ? "Фото ожидает синхронизации."
                        : snapshot.getMetadata().isFromCache() ? "Фото с устройства." : "");
                Blob image = snapshot.getBlob("image");
                if (image == null || image.equals(displayed)) return;
                displayed = image;
                decodingSlot = observed;
                IMAGES.execute(() -> {
                    byte[] data = image.toBytes();
                    Bitmap bitmap = null;
                    if (data.length <= LIMIT) {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(data, 0, data.length, options);
                        if (options.outWidth > 0 && options.outHeight > 0
                                && options.outWidth <= 2048 && options.outHeight <= 2048) {
                            bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
                        }
                    }
                    Bitmap previewBitmap = bitmap;
                    activity.runOnUiThread(() -> {
                        if (!valid() || !observed.equals(decodingSlot) || !image.equals(displayed)) return;
                        if (previewBitmap == null) label.setText("Не удалось открыть фото.");
                        else {
                            preview.setImageBitmap(previewBitmap);
                            preview.setVisibility(View.VISIBLE);
                        }
                    });
                });
            });
        }

        void delete() {
            if (!valid() || slot == null) return;
            write.accept(FirebaseFirestore.getInstance().batch().delete(ref(slot)).update(stop, "photoSlot", null).commit());
        }

        void upload(byte[] bytes) {
            if (!valid()) return;
            busy = false;
            if (bytes == null) {
                label.setText("Не удалось подготовить фото. Выберите другое изображение.");
                controls();
                return;
            }
            String target = slot;
            if (target == null) {
                Set<String> used = new HashSet<>();
                for (DocumentSnapshot item : siblings) used.add(item.getString("photoSlot"));
                for (int i = 0; i < SLOTS; i++) {
                    if (!used.contains(String.valueOf(i))) { target = String.valueOf(i); break; }
                }
            }
            if (target == null) {
                label.setText("В поездке можно сохранить до 24 фотографий.");
                controls();
                return;
            }
            Task<Void> task = FirebaseFirestore.getInstance().batch()
                    .set(ref(target), TripData.values("stopId", stop.getId(), "image", Blob.fromBytes(bytes)))
                    .update(stop, "photoSlot", target).commit();
            label.setText("Фото ожидает синхронизации.");
            write.accept(task);
            task.addOnFailureListener(error -> {
                if (valid()) label.setText("Фото не синхронизировалось. Проверьте подключение или выберите другое место для фото.");
            });
            controls();
        }
    }

    private void selected(Uri uri) {
        Panel panel = picked;
        picked = null;
        if (uri == null || panel == null || !panel.valid()) return;
        panel.busy = true;
        panel.label.setText("Готовим уменьшенную копию…");
        panel.controls();
        IMAGES.execute(() -> {
            byte[] data = compress(uri);
            activity.runOnUiThread(() -> panel.upload(data));
        });
    }

    private byte[] compress(Uri uri) {
        Bitmap bitmap = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
                if (stream == null) return null;
                BitmapFactory.decodeStream(stream, null, options);
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1440) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
                if (stream == null) return null;
                bitmap = BitmapFactory.decodeStream(stream, null, options);
            }
            if (bitmap == null) return null;
            int angle = rotation(uri);
            if (angle != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(angle);
                Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
                if (rotated != bitmap) bitmap.recycle();
                bitmap = rotated;
            }
            for (int quality : new int[]{85, 74, 62, 48, 34, 22}) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes) && bytes.size() <= LIMIT) {
                    return bytes.toByteArray();
                }
            }
        } catch (IOException | RuntimeException error) {
            return null;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
        return null;
    }

    private int rotation(Uri uri) {
        try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
            if (stream == null) return 0;
            switch (new ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (IOException | RuntimeException ignored) { return 0; }
    }
}
