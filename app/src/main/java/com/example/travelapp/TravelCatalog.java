package com.example.travelapp;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class TravelCatalog {
    static final List<String> INTERESTS = Arrays.asList("sea", "mountains", "food", "culture", "hiking");
    static final List<String> PACES = Arrays.asList("any", "relaxed", "balanced", "active");

    enum Environment { INDOOR, OUTDOOR, UNKNOWN }

    static final class City {
        final String id;
        final int title, region, summary, season, photo, firstMonth, lastMonth;
        final boolean withChildren;
        final List<String> interests, paces, parties;
        final List<Place> places = new ArrayList<>();

        City(String id, int title, int region, int summary, int season, int photo,
                int firstMonth, int lastMonth, boolean withChildren, String interests,
                String paces, String parties) {
            this.id = id;
            this.title = title;
            this.region = region;
            this.summary = summary;
            this.season = season;
            this.photo = photo;
            this.firstMonth = firstMonth;
            this.lastMonth = lastMonth;
            this.withChildren = withChildren;
            this.interests = Arrays.asList(interests.split(" "));
            this.paces = Arrays.asList(paces.split(" "));
            this.parties = Arrays.asList(parties.split(" "));
        }
    }

    static final class Place {
        final String id, title, summary, address, website;
        final int photo;
        final double lat, lon;
        final Environment environment;

        Place(Context context, JSONObject data) throws JSONException {
            id = data.getString("id");
            title = data.getString("title");
            summary = data.getString("summary");
            address = data.getString("address");
            website = data.getString("website");
            photo = context.getResources().getIdentifier("place_" + id, "drawable", context.getPackageName());
            lat = data.getDouble("lat");
            lon = data.getDouble("lon");
            environment = Environment.valueOf(data.optString("environment", "UNKNOWN"));
        }
    }

    static final class Filters {
        String interest;
        int month;
        String party;
        boolean withChildren;
    }

    static final class Match {
        final City city;
        final List<String> reasons = new ArrayList<>();
        int score;

        Match(City city) {
            this.city = city;
        }
    }

    final List<City> cities = Arrays.asList(
            new City("kazan", R.string.city_kazan, R.string.city_kazan_region, R.string.city_kazan_summary,
                    R.string.city_kazan_season, R.drawable.travel_kazan, 5, 9, true,
                    "culture food", "relaxed balanced", "solo family friends"),
            new City("sochi", R.string.city_sochi, R.string.city_sochi_region, R.string.city_sochi_summary,
                    R.string.city_sochi_season, R.drawable.travel_sochi, 6, 9, true,
                    "sea mountains hiking", "relaxed balanced active", "family friends"),
            new City("kislovodsk", R.string.city_kisl, R.string.city_kisl_region, R.string.city_kisl_summary,
                    R.string.city_kisl_season, R.drawable.travel_kisl, 5, 10, true,
                    "mountains hiking", "relaxed active", "solo family"),
            new City("nizhny_novgorod", R.string.city_nizh, R.string.city_nizh_region, R.string.city_nizh_summary,
                    R.string.city_nizh_season, R.drawable.travel_nizh, 5, 9, false,
                    "culture food", "balanced active", "solo friends"));

    void loadPlaces(Context context) throws IOException, JSONException {
        try (InputStream input = context.getResources().openRawResource(R.raw.catalog_places);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int count; (count = input.read(buffer)) != -1;) {
                output.write(buffer, 0, count);
            }
            JSONObject data = new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            for (City city : cities) {
                JSONArray entries = data.getJSONArray(city.id);
                List<Place> places = new ArrayList<>();
                for (int i = 0; i < entries.length(); i++) {
                    places.add(new Place(context, entries.getJSONObject(i)));
                }
                city.places.clear();
                city.places.addAll(places);
            }
        }
    }

    City city(String id) {
        for (City city : cities) {
            if (city.id.equals(id)) return city;
        }
        return null;
    }

    List<Match> matches(Context context, String query, Filters filters,
            List<String> interests, String pace, boolean recommendations) {
        List<Match> matches = new ArrayList<>();
        for (City city : cities) {
            if ((filters.interest != null && !city.interests.contains(filters.interest))
                    || (filters.month != 0 && (filters.month < city.firstMonth || filters.month > city.lastMonth))
                    || (filters.party != null && !city.parties.contains(filters.party))
                    || (filters.withChildren && !city.withChildren)) continue;
            boolean found = contains(query, context.getString(city.title), context.getString(city.region));
            for (Place place : city.places) {
                found |= contains(query, place.title, place.address);
            }
            if (!found) continue;
            Match match = new Match(city);
            if (recommendations) {
                List<String> common = new ArrayList<>(interests);
                common.retainAll(city.interests);
                match.score = 3 * common.size();
                if (city.paces.contains(pace)) match.score += 2;
                match.reasons.addAll(common);
                if (city.paces.contains(pace)) match.reasons.add(pace);
                if (filters.month != 0) match.reasons.add("month");
                if (filters.party != null) match.reasons.add(filters.party);
                if (filters.withChildren) match.reasons.add("children");
            }
            matches.add(match);
        }
        if (recommendations) matches.sort(Comparator.comparingInt((Match match) -> match.score).reversed());
        return matches;
    }

    static boolean contains(String query, String... fields) {
        String searchable = normalized(android.text.TextUtils.join(" ", fields));
        for (String word : normalized(query).trim().split("\\s+")) {
            if (!searchable.contains(word)) return false;
        }
        return true;
    }

    private static String normalized(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }
}
