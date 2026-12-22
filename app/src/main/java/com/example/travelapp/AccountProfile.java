package com.example.travelapp;

import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class AccountProfile {
    private static final Pattern HANDLE = Pattern.compile("[a-z0-9_]{3,24}");

    private AccountProfile() {}

    static DocumentReference document(String uid) {
        return FirebaseFirestore.getInstance().collection("users").document(uid);
    }

    static String normalizeHandle(String input) {
        String handle = input.trim().toLowerCase(Locale.ROOT);
        return handle.startsWith("@") ? handle.substring(1) : handle;
    }

    static boolean validHandle(String handle) {
        return HANDLE.matcher(handle).matches();
    }

    static Task<Void> reserveHandle(String uid, String handle) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        DocumentReference profile = db.collection("users").document(uid);
        DocumentReference reservation = db.collection("handles").document(handle);
        // Only the owner can read the profile. Rules allow creating, never replacing, a reservation.
        return db.runTransaction(transaction -> {
            if (transaction.get(profile).exists()) {
                return null;
            }
            Map<String, Object> defaults = new HashMap<>();
            defaults.put("handle", handle);
            defaults.put("pace", "any");
            defaults.put("interests", Collections.emptyList());
            transaction.set(profile, defaults);
            transaction.set(reservation, Collections.singletonMap("uid", uid));
            return null;
        });
    }
}
