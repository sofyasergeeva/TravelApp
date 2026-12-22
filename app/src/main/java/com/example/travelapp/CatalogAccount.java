package com.example.travelapp;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class CatalogAccount {
    private final Runnable changed;
    private ListenerRegistration listener;
    private String uid;
    private int generation, writes;
    final Set<String> favorites = new HashSet<>();
    final Map<String, String> parents = new LinkedHashMap<>();
    final Map<String, String> parentTitles = new LinkedHashMap<>();
    final Map<String, String> titles = new LinkedHashMap<>();
    boolean ready, cached, favoriteError, favoriteWriteError;
    private boolean favoritePending, earlierWrites;

    CatalogAccount(Runnable changed) { this.changed = changed; }

    boolean signedIn() { return uid != null; }

    boolean pending() { return writes > 0 || favoritePending || earlierWrites; }

    void connect(String nextUid) {
        if (Objects.equals(uid, nextUid)) return;
        disconnect();
        uid = nextUid;
        if (uid == null) return;
        int session = generation;
        earlierWrites = true;
        FirebaseFirestore.getInstance().waitForPendingWrites().addOnCompleteListener(result -> {
            if (session != generation) return;
            earlierWrites = false;
            changed.run();
        });
        listener = collection().addSnapshotListener(MetadataChanges.INCLUDE, (result, error) -> {
            if (session != generation) return;
            favoriteError = error != null;
            if (result != null) {
                favorites.clear();
                parents.clear();
                parentTitles.clear();
                titles.clear();
                for (DocumentSnapshot item : result) {
                    String id = item.getId();
                    favorites.add(id);
                    if (item.getString("parentId") != null) {
                        parents.put(id, item.getString("parentId"));
                        parentTitles.put(id, item.getString("parentTitle"));
                    }
                    if (item.getString("label") != null) titles.put(id, item.getString("label"));
                }
                cached = result.getMetadata().isFromCache();
                favoritePending = result.getMetadata().hasPendingWrites();
                ready = true;
            }
            changed.run();
        });
    }

    void disconnect() {
        generation++;
        if (listener != null) listener.remove();
        listener = null;
        uid = null;
        favorites.clear();
        parents.clear();
        parentTitles.clear();
        titles.clear();
        ready = cached = favoriteError = favoriteWriteError = false;
        favoritePending = earlierWrites = false;
        writes = 0;
    }

    void remove(String id) { track(collection().document(id).delete()); }

    void add(String id, String label, String parent, String parentTitle) {
        Map<String, Object> data = TripData.values("addedAt", FieldValue.serverTimestamp());
        if (label != null && !label.isEmpty()) data.put("label", bound(label));
        if (parent != null && parentTitle != null && !parentTitle.isEmpty()) {
            data.put("parentId", parent);
            data.put("parentTitle", bound(parentTitle));
        }
        track(collection().document(id).set(data));
    }

    private static String bound(String value) { return value.substring(0, Math.min(130, value.length())); }

    private CollectionReference collection() { return AccountProfile.document(uid).collection("favorites"); }

    private void track(Task<Void> task) {
        int session = generation;
        writes++;
        favoriteWriteError = false;
        changed.run();
        task.addOnCompleteListener(result -> {
            if (session != generation) return;
            writes--;
            favoriteWriteError = !result.isSuccessful();
            changed.run();
        });
    }
}
