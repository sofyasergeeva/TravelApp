package com.example.travelapp;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.QuerySnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class PassportHistory {
    static final class City {
        final String title;
        String id;
        final List<TripData.Trip> visits = new ArrayList<>();
        final Map<String, String> places = new LinkedHashMap<>();

        City(String title, String id) {
            this.title = title;
            this.id = id;
        }
    }

    final Map<String, City> cities = new LinkedHashMap<>();
    final Map<String, String> places = new LinkedHashMap<>();
    int trips;
    boolean cached, incomplete;

    static void read(String uid, Consumer<PassportHistory> done) {
        TripData.trips(uid).get().addOnCompleteListener(result -> {
            if (!result.isSuccessful()) { done.accept(null); return; }
            PassportHistory history = new PassportHistory();
            history.cached = result.getResult().getMetadata().isFromCache();
            List<DocumentSnapshot> documents = new ArrayList<>(result.getResult().getDocuments());
            documents.removeIf(doc -> !Boolean.TRUE.equals(doc.getBoolean("completed"))
                    || Boolean.TRUE.equals(doc.getBoolean("deleted")));
            documents.sort(Comparator.comparingLong((DocumentSnapshot doc) ->
                    TripData.epochDay(doc.getTimestamp("endDate"))).reversed());
            Map<String, String> idsByTitle = new HashMap<>();
            for (DocumentSnapshot doc : documents) {
                String id = doc.getString("destinationId");
                if (id != null) idsByTitle.putIfAbsent(normalized(doc.getString("destination")), id);
            }
            List<Task<QuerySnapshot>> requests = new ArrayList<>();
            List<City> pages = new ArrayList<>();
            for (DocumentSnapshot doc : documents) {
                TripData.Trip trip = new TripData.Trip(doc);
                String name = normalized(trip.title);
                String id = trip.catalogId == null ? idsByTitle.get(name) : trip.catalogId;
                String key = id == null ? ":" + name : id;
                City city = history.cities.computeIfAbsent(key, k -> new City(trip.title, id));
                city.visits.add(trip);
                pages.add(city);
                requests.add(doc.getReference().collection("stops").get());
            }
            history.trips = documents.size();
            Tasks.whenAllComplete(requests).addOnCompleteListener(ignored -> {
                for (int i = 0; i < requests.size(); i++) {
                    Task<QuerySnapshot> task = requests.get(i);
                    if (!task.isSuccessful()) { history.incomplete = true; continue; }
                    QuerySnapshot results = task.getResult();
                    if (results.getMetadata().isFromCache()) {
                        history.cached = true;
                        history.incomplete |= results.isEmpty();
                    }
                    City page = pages.get(i);
                    for (DocumentSnapshot stop : results) {
                        if (!Boolean.TRUE.equals(stop.getBoolean("visited"))) continue;
                        String id = stop.getString("placeId");
                        String title = stop.getString("title");
                        if (title == null) continue;
                        String key = id == null ? ":" + normalized(page.title) + "/" + normalized(title) : id;
                        page.places.putIfAbsent(key, title);
                        history.places.putIfAbsent(key, title);
                    }
                }
                done.accept(history);
            });
        });
    }

    private static String normalized(String text) {
        return TripData.value(text).trim().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " ");
    }
}

