package com.example.travelapp;

import android.content.Context;
import android.content.Intent;

import com.google.firebase.Timestamp;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.GeoPoint;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

final class TripData {
    static final long DAY_MS = 86_400_000;
    static final long MAX_MONEY = 100_000_000_000L;
    static final String[] PARTIES = {"solo", "family", "friends"};
    static final String[] STYLES = {"city", "beach", "hiking"};
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final Locale RU = new Locale("ru", "RU");

    static CollectionReference trips(String uid) {
        return AccountProfile.document(uid).collection("trips");
    }

    static final class Trip {
        final String id, title, catalogId, party, style, note;
        final long start, end, budget;
        final boolean children, completed;
        final GeoPoint point;

        Trip(DocumentSnapshot doc) {
            id = doc.getId();
            title = doc.getString("destination");
            catalogId = doc.getString("destinationId");
            party = doc.getString("party");
            style = doc.getString("style");
            note = value(doc.getString("note"));
            start = epochDay(doc.getTimestamp("startDate"));
            end = Math.max(start, epochDay(doc.getTimestamp("endDate")));
            budget = number(doc, "budget");
            children = Boolean.TRUE.equals(doc.getBoolean("withChildren"));
            completed = Boolean.TRUE.equals(doc.getBoolean("completed"));
            point = doc.getGeoPoint("point");
        }

        int days() { return (int) Math.min(366, end - start + 1); }
        String dates() { return display(start) + " — " + display(end); }
        int todayIndex() {
            long delta = today() - start;
            return delta >= 0 && delta < days() ? (int) delta + 1 : 0;
        }
    }

    /** Catalog selections are optional; manual entries are always supported. */
    static final class Selection {
        final String title, id, note, environment;
        final GeoPoint point;
        final boolean place;

        Selection(String title, String id, boolean place, String note, String environment, GeoPoint point) {
            this.title = title;
            this.id = id;
            this.place = place;
            this.note = value(note);
            this.environment = environment == null ? "unknown" : environment.toLowerCase(Locale.ROOT);
            this.point = point;
        }

        Intent intent(Context context, Class<?> activity) {
            Intent intent = new Intent(context, activity).putExtra("selectionTitle", title)
                    .putExtra("selectionId", id).putExtra("selectionPlace", place)
                    .putExtra("selectionNote", note).putExtra("selectionEnvironment", environment);
            if (point != null) {
                intent.putExtra("latitude", point.getLatitude()).putExtra("longitude", point.getLongitude());
            }
            return intent;
        }

        static Selection read(Intent intent) {
            String title = intent.getStringExtra("selectionTitle");
            if (title == null) return null;
            GeoPoint point = intent.hasExtra("latitude")
                    ? new GeoPoint(intent.getDoubleExtra("latitude", 0), intent.getDoubleExtra("longitude", 0)) : null;
            return new Selection(title, intent.getStringExtra("selectionId"), intent.getBooleanExtra("selectionPlace", false),
                    intent.getStringExtra("selectionNote"), intent.getStringExtra("selectionEnvironment"), point);
        }
    }

    static GeoPoint cityPoint(String id) {
        if (id == null) return null;
        switch (id) {
            case "kazan": return new GeoPoint(55.796, 49.109);
            case "sochi": return new GeoPoint(43.585, 39.721);
            case "kislovodsk": return new GeoPoint(43.905, 42.720);
            case "nizhny_novgorod": return new GeoPoint(56.326, 44.006);
            default: return null;
        }
    }

    static Map<String, Object> values(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    static String value(String text) { return text == null ? "" : text; }
    static long number(DocumentSnapshot doc, String field) {
        Long amount = doc.getLong(field);
        return amount == null ? 0 : amount;
    }

    static long today() {
        Calendar local = Calendar.getInstance();
        return day(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH));
    }

    static long day(int year, int month, int day) {
        Calendar date = new GregorianCalendar(UTC);
        date.clear();
        date.set(year, month, day);
        return Math.floorDiv(date.getTimeInMillis(), DAY_MS);
    }

    static Calendar calendar(long day) {
        Calendar date = new GregorianCalendar(UTC);
        date.setTimeInMillis(day * DAY_MS);
        return date;
    }

    static Timestamp stamp(long day) { return new Timestamp(new Date(day * DAY_MS)); }
    static long epochDay(Timestamp value) { return value == null ? today() : Math.floorDiv(value.getSeconds(), 86400); }
    static String iso(long day) { return format(day, "yyyy-MM-dd", Locale.ROOT); }
    static String display(long day) { return format(day, "d MMM yyyy", RU); }

    private static String format(long day, String pattern, Locale locale) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, locale);
        format.setTimeZone(UTC);
        return format.format(new Date(day * DAY_MS));
    }

    static String money(long cents) {
        return NumberFormat.getCurrencyInstance(RU).format(BigDecimal.valueOf(cents, 2));
    }

    static long parseMoney(String text, boolean allowZero) {
        String normalized = text.trim().replace(',', '.');
        if (normalized.isEmpty() && allowZero) return 0;
        if (!normalized.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")) return -1;
        long cents = new BigDecimal(normalized).movePointRight(2).longValueExact();
        return cents <= MAX_MONEY && (allowZero || cents > 0) ? cents : -1;
    }

    static Map<String, String> checklist(Context context, long start, long end,
            String style, String party, boolean children) {
        Map<String, String> items = new LinkedHashMap<>();
        items.put("documents", context.getString(R.string.pack_documents));
        items.put("phone", context.getString(R.string.pack_phone));
        items.put("medicine", context.getString(R.string.pack_medicine));
        int month = calendar(start).get(Calendar.MONTH);
        if (month >= Calendar.NOVEMBER || month <= Calendar.MARCH) items.put("warm", context.getString(R.string.pack_warm));
        if ("beach".equals(style)) items.put("beach", context.getString(R.string.pack_beach));
        else if ("hiking".equals(style)) {
            items.put("boots", context.getString(R.string.pack_boots));
            items.put("water", context.getString(R.string.pack_water));
        } else items.put("shoes", context.getString(R.string.pack_shoes));
        if (end - start >= 3) items.put("clothes", context.getString(R.string.pack_clothes));
        if (children) items.put("children", context.getString(R.string.pack_children));
        if (!"solo".equals(party)) items.put("group", context.getString(R.string.pack_group));
        return items;
    }

    private TripData() {}
}
