package com.example.travelapp;

import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import android.widget.LinearLayout;


import com.google.firebase.firestore.GeoPoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class JournalPicker {
    private final EditText field;
    private final LinearLayout matches;
    private final boolean places;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WikiCatalogLoader wiki;
    private final TravelCatalog catalog = new TravelCatalog();
    private final Runnable search = this::search;
    private final Map<String, TripData.Selection> known = new LinkedHashMap<>();
    private boolean changing, requesting;
    private String checked = "";
    private TripData.Selection selected;
    private Set<String> favorites = java.util.Collections.emptySet();

    JournalPicker(EditText field, LinearLayout matches, boolean places, String uid) {
        this.field = field;
        this.matches = matches;
        this.places = places;
        wiki = new WikiCatalogLoader(field.getContext());
        try { catalog.loadPlaces(field.getContext()); }
        catch (java.io.IOException | org.json.JSONException ignored) { }
        for (TravelCatalog.City city : catalog.cities) {
            if (!places) add(new TripData.Selection(field.getContext().getString(city.title), city.id, false,
                    "", null, TripData.cityPoint(city.id)));
            else for (TravelCatalog.Place place : city.places) add(new TripData.Selection(place.title, place.id,
                    true, place.address, null, new GeoPoint(place.lat, place.lon)));
        }
        AccountProfile.document(uid).collection("favorites").get().addOnSuccessListener(result -> {
            favorites = new java.util.LinkedHashSet<>();
            Set<String> remote = new java.util.LinkedHashSet<>();
            for (com.google.firebase.firestore.DocumentSnapshot doc : result) {
                String id = doc.getId();
                String parent = doc.getString("parentId");
                if (!places && parent != null) {
                    favorites.add(parent);
                    if (parent.startsWith("wiki_c_") && remote.size() < 12) remote.add(parent);
                    String title = doc.getString("parentTitle");
                    if (title != null && !title.isEmpty()) {
                        add(new TripData.Selection(title, parent, false, "", null, null));
                    }
                }
                boolean city = id.startsWith("wiki_c_");
                if (WikiCatalog.isWikiId(id) && city != places && remote.size() < 12) remote.add(id);
                favorites.add(id);
            }
            render();
            if (!remote.isEmpty() && !result.getMetadata().isFromCache()) {
                wiki.request(source -> source.restoreFavorites(remote), (cache, failed) -> {
                    if (matches.isAttachedToWindow()) { merge(cache); render(); }
                });
            }
        });
        wiki.request(source -> {}, (cache, failed) -> { merge(cache); render(); });
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (changing) return;
                selected = null;
                render();
                main.removeCallbacks(search);
                if (value.toString().trim().length() >= 3) main.postDelayed(search, 800);
            }
            @Override public void afterTextChanged(android.text.Editable value) {}
        });
    }

    TripData.Selection selected() {
        if (selected != null) return selected;
        String query = field.getText().toString().trim();
        for (TripData.Selection entry : known.values()) {
            if (entry.title.equalsIgnoreCase(query)) return entry;
        }
        return null;
    }

    void select(TripData.Selection entry) {
        selected = entry;
        changing = true;
        field.setText(entry.title);
        field.setSelection(field.length());
        changing = false;
        render();
    }

    private void search() {
        String query = field.getText().toString().trim();
        if (!matches.isAttachedToWindow() || requesting || query.length() < 3 || query.equalsIgnoreCase(checked)
                || selected() != null) return;
        checked = query;
        requesting = true;
        wiki.request(source -> source.search(query), (cache, failed) -> {
            requesting = false;
            if (!matches.isAttachedToWindow()) return;
            merge(cache);
            render();
            if (failed && query.equalsIgnoreCase(field.getText().toString().trim()) && matches.getChildCount() == 0) {
                TripUi.text(matches, "Поиск недоступен. Название можно оставить как есть.",
                        R.style.TextAppearance_TravelApp_Meta);
            }
            if (!query.equalsIgnoreCase(field.getText().toString().trim())) main.postDelayed(search, 500);
        });
    }

    private void merge(List<WikiCatalog.Item> cache) {
        for (WikiCatalog.Item item : cache) {
            if (item.isCity() == places) continue;
            GeoPoint point = item.hasCoordinates() ? new GeoPoint(item.lat, item.lon) : null;
            add(new TripData.Selection(item.title, item.id, places, item.address, item.environment.name(), point));
        }
    }

    private void add(TripData.Selection item) {
        String key = item.title.trim().toLowerCase(Locale.ROOT);
        TripData.Selection previous = known.get(key);
        if (previous == null || item.id.equals(previous.id) && previous.point == null && item.point != null) {
            known.put(key, item);
        }
    }

    private void render() {
        matches.removeAllViews();
        if (selected != null) return;
        String query = field.getText().toString().trim();
        List<TripData.Selection> visible = new ArrayList<>();
        for (TripData.Selection item : known.values()) {
            if (query.isEmpty() ? favorites.contains(item.id) : TravelCatalog.contains(query, item.title, item.note)) {
                visible.add(item);
            }
        }
        visible.sort(java.util.Comparator.comparing(entry -> !favorites.contains(entry.id)));
        for (int i = 0; i < Math.min(5, visible.size()); i++) {
            TripData.Selection item = visible.get(i);
            TripUi.button(matches, item.title + (favorites.contains(item.id) ? " · Избранное" : ""),
                    false, () -> select(item));
        }
    }
}
