package com.example.travelapp;

import android.util.AtomicFile;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Device-local copies of public guides, outside Android's evictable search cache. */
final class OfflineGuides {
    private static final long MAX_BYTES = 48L * 1024 * 1024;
    private static final String MANIFEST = "guide.json";
    private final File root;

    static final class Guide {
        final List<WikiCatalog.Item> items;
        final boolean complete;

        Guide(List<WikiCatalog.Item> items, boolean complete) {
            this.items = items;
            this.complete = complete;
        }
    }

    OfflineGuides(File root) {
        this.root = root;
    }

    Map<String, Guide> read(String owner) {
        Map<String, Guide> guides = new HashMap<>();
        File[] folders = ownerDirectory(owner).listFiles(File::isDirectory);
        if (folders == null) return guides;
        for (File folder : folders) {
            if (!WikiCatalog.isWikiId(folder.getName())) continue;
            try {
                JSONObject manifest = new JSONObject(new String(new AtomicFile(new File(folder, MANIFEST)).readFully(),
                        StandardCharsets.UTF_8));
                JSONArray entries = manifest.getJSONArray("items");
                List<WikiCatalog.Item> items = new ArrayList<>();
                boolean complete = manifest.optBoolean("complete");
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject entry = entries.getJSONObject(i);
                    WikiCatalog.Item item = new WikiCatalog.Item(entry);
                    String name = fileName(item);
                    File image = name == null ? null : new File(folder, name);
                    if (image != null && !image.isFile()) {
                        image = null;
                        complete = false;
                    }
                    items.add(new WikiCatalog.Item(entry, image));
                }
                if (!items.isEmpty() && folder.getName().equals(items.get(0).id)) {
                    guides.put(folder.getName(), new Guide(items, complete));
                }
            } catch (IOException | JSONException | IllegalArgumentException ignored) {
                // A missing or unreadable package is never advertised as available.
            }
        }
        return guides;
    }

    void save(String owner, String cityId, List<JSONObject> entries, boolean knownNearby, WikiCatalog source)
            throws IOException, JSONException {
        if (!WikiCatalog.isWikiId(cityId)) throw new IOException("Unknown guide ID");
        File folder = new File(ownerDirectory(owner), cityId);
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Could not create guide directory");
        long space = MAX_BYTES - size(root);
        boolean complete = knownNearby;
        Set<String> used = new HashSet<>();
        for (JSONObject entry : entries) {
            WikiCatalog.Item item = new WikiCatalog.Item(entry);
            if (!entry.optBoolean("photosResolved")) complete = false;
            String name = fileName(item);
            if (name == null) continue;
            used.add(name);
            File destination = new File(folder, name);
            if (destination.isFile()) continue;
            try {
                if (space <= 0) throw new IOException("Offline budget exhausted");
                File photo = source.photoFile(item);
                if (photo == null || photo.length() == 0 || photo.length() > space) throw new IOException("Photo unavailable");
                BitmapFactory.Options image = new BitmapFactory.Options();
                image.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(photo.getPath(), image);
                if (image.outWidth <= 0 || image.outHeight <= 0) throw new IOException("Invalid photo");
                copy(photo, destination);
                space -= photo.length();
            } catch (IOException error) {
                complete = false;
            }
        }
        byte[] manifest = new JSONObject().put("complete", complete)
                .put("items", new JSONArray(entries)).toString().getBytes(StandardCharsets.UTF_8);
        AtomicFile metadata = new AtomicFile(new File(folder, MANIFEST));
        if (manifest.length > space + metadata.getBaseFile().length()) throw new IOException("Offline budget exhausted");
        FileOutputStream output = metadata.startWrite();
        try {
            output.write(manifest);
            metadata.finishWrite(output);
        } catch (IOException error) {
            metadata.failWrite(output);
            throw error;
        }
        File[] photos = folder.listFiles((dir, name) -> name.endsWith(".img") && !used.contains(name));
        if (photos != null) for (File photo : photos) photo.delete();
    }

    void remove(String owner, String cityId) {
        if (!WikiCatalog.isWikiId(cityId)) return;
        File folder = new File(ownerDirectory(owner), cityId);
        File[] files = folder.listFiles();
        if (files != null) for (File file : files) file.delete();
        folder.delete();
    }

    private File ownerDirectory(String owner) {
        // Encode the UID as one filesystem segment without exposing it through the UI.
        return new File(root, android.util.Base64.encodeToString(owner.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING));
    }

    private static String fileName(WikiCatalog.Item item) {
        if (item.photoUrl.isEmpty() || !WikiCatalog.isWikiId(item.id)) return null;
        return item.id + "_" + Integer.toHexString(item.photoUrl.hashCode()) + ".img";
    }

    private static long size(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long bytes = 0;
        for (File file : files) bytes += file.isDirectory() ? size(file) : file.length();
        return bytes;
    }

    private static void copy(File source, File target) throws IOException {
        AtomicFile image = new AtomicFile(target);
        FileOutputStream output = image.startWrite();
        try (InputStream input = new FileInputStream(source)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            image.finishWrite(output);
        } catch (IOException error) {
            image.failWrite(output);
            throw error;
        }
    }
}
