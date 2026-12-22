package com.example.travelapp;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.firestore.GeoPoint;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class TripForecast {
    private static final long FRESH_MS = 60 * 60 * 1000;
    private static final int DAYS = 1;
    private static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AppCompatActivity activity;
    private final Runnable changed;
    private final SharedPreferences cache;
    private String key = "";
    private JSONObject data;
    private long timestamp;
    private boolean loading, failed, attempted, locating;

    TripForecast(AppCompatActivity activity, Runnable changed) {
        this.activity = activity;
        this.changed = changed;
        cache = activity.getSharedPreferences("public_forecast", Context.MODE_PRIVATE);
    }

    void request(TripData.Trip trip) {
        GeoPoint point = pointFor(trip);
        if (point == null || trip.completed || trip.start > TripData.today() + DAYS - 1
                || trip.end < TripData.today() - 1) return;
        String next = String.format(Locale.ROOT, "%.2f,%.2f", point.getLatitude(), point.getLongitude());
        if (!key.equals(next)) {
            key = next;
            attempted = false;
            loading = false;
            failed = false;
            timestamp = 0;
            data = null;
            try {
                JSONObject cached = new JSONObject(cache.getString(next, "{}"));
                data = cached.optJSONObject("data");
                timestamp = cached.optLong("at");
            } catch (JSONException ignored) { }
        }
        if (attempted || loading || data != null && System.currentTimeMillis() - timestamp <= FRESH_MS) return;
        attempted = true;
        loading = true;
        failed = false;
        String[] coordinate = next.split(",");
        Uri address = Uri.parse("https://api.open-meteo.com/v1/forecast").buildUpon()
                .appendQueryParameter("latitude", coordinate[0]).appendQueryParameter("longitude", coordinate[1])
                .appendQueryParameter("daily", "temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code")
                .appendQueryParameter("timezone", "auto").appendQueryParameter("forecast_days", String.valueOf(DAYS)).build();
        NETWORK.execute(() -> {
            JSONObject result = get(address);
            if (result != null && result.optJSONObject("daily") == null) result = null;
            long time = System.currentTimeMillis();
            if (result != null) store(next, time, result);
            JSONObject response = result;
            main.post(() -> {
                if (activity.isDestroyed() || !next.equals(key)) return;
                loading = false;
                failed = response == null;
                if (response != null) { timestamp = time; data = response; }
                changed.run();
            });
        });
    }

    void renderToday(LinearLayout body, TripData.Trip trip, Consumer<GeoPoint> selected) {
        LinearLayout panel = TripUi.panel(body, R.drawable.travel_tonal_panel);
        if (pointFor(trip) == null) {
            TripUi.text(panel, "Погода сегодня", R.style.TextAppearance_TravelApp_Card);
            TripUi.button(panel, locating ? "Ищем город…" : "Указать город для прогноза", false,
                    () -> locate(trip.title, selected)).setEnabled(!locating);
            return;
        }
        JSONObject days = data == null ? null : data.optJSONObject("daily");
        JSONArray dates = days == null ? null : days.optJSONArray("time");
        boolean shown = false;
        if (dates != null) {
            SimpleDateFormat localDate = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            localDate.setTimeZone(TimeZone.getTimeZone(data.optString("timezone", "UTC")));
            String today = localDate.format(new Date());
            for (int i = 0; i < dates.length(); i++) {
                if (!today.equals(dates.optString(i))) continue;
                Double low = number(days, "temperature_2m_min", i);
                Double high = number(days, "temperature_2m_max", i);
                Double wmo = number(days, "weather_code", i);
                if (low == null || high == null) break;
                shown = true;
                boolean stacked = activity.getResources().getConfiguration().fontScale > 1.4f
                        && activity.getResources().getConfiguration().screenWidthDp < 600;
                LinearLayout weather = stacked ? panel : TripUi.row(panel);
                LinearLayout description = TripUi.column(activity);
                weather.addView(description, stacked ? new LinearLayout.LayoutParams(-1, -2)
                        : new LinearLayout.LayoutParams(0, -2, 1));
                TripUi.text(description, "Погода сегодня", R.style.TextAppearance_TravelApp_Card);
                if (wmo != null) TripUi.text(description, condition(wmo.intValue()), R.style.TextAppearance_TravelApp_Meta);
                android.widget.TextView temperature = TripUi.text(weather, Math.round(low) + "° / " + Math.round(high) + "°",
                        R.style.TextAppearance_TravelApp_Number);
                if (!stacked) {
                    temperature.getLayoutParams().width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                    temperature.setPaddingRelative(TripUi.size(activity, R.dimen.space_8), 0, 0, 0);
                }
                TripUi.text(panel, System.currentTimeMillis() - timestamp > FRESH_MS
                        ? "Сохранённый прогноз · Open-Meteo (CC BY 4.0)" : "Open-Meteo (CC BY 4.0)",
                        R.style.TextAppearance_TravelApp_Meta);
                break;
            }
        }
        if (!shown) {
            TripUi.text(panel, "Погода сегодня", R.style.TextAppearance_TravelApp_Card);
            text(panel, loading ? "Загружаем прогноз…" : "Прогноз сейчас недоступен.");
        }
        if (failed) TripUi.button(panel, "Повторить запрос", false, () -> {
            attempted = false;
            request(trip);
            changed.run();
        });
    }

    private GeoPoint pointFor(TripData.Trip trip) {
        if (trip.point != null) return trip.point;
        GeoPoint known = TripData.cityPoint(trip.catalogId);
        if (known != null) return known;
        for (TravelCatalog.City city : new TravelCatalog().cities) {
            if (activity.getString(city.title).equalsIgnoreCase(TripData.value(trip.title).trim())) {
                return TripData.cityPoint(city.id);
            }
        }
        return null;
    }

    private void locate(String name, Consumer<GeoPoint> selected) {
        if (locating || name.length() < 2) {
            if (name.length() < 2) Toast.makeText(activity, "Укажите более точное название города.", Toast.LENGTH_SHORT).show();
            return;
        }
        locating = true;
        changed.run();
        Uri uri = Uri.parse("https://geocoding-api.open-meteo.com/v1/search").buildUpon()
                .appendQueryParameter("name", name).appendQueryParameter("language", "ru")
                .appendQueryParameter("count", "6").appendQueryParameter("format", "json").build();
        NETWORK.execute(() -> {
            JSONObject result = get(uri);
            JSONArray places = result == null ? null : result.optJSONArray("results");
            List<String> names = new ArrayList<>();
            List<GeoPoint> points = new ArrayList<>();
            if (places != null) for (int i = 0; i < places.length(); i++) {
                JSONObject place = places.optJSONObject(i);
                if (place == null) continue;
                double lat = place.optDouble("latitude"), lon = place.optDouble("longitude");
                if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) continue;
                List<String> parts = new ArrayList<>();
                for (String part : new String[]{place.optString("name"), place.optString("admin1"), place.optString("country")}) {
                    if (!part.isEmpty() && !parts.contains(part)) parts.add(part);
                }
                names.add(android.text.TextUtils.join(", ", parts));
                points.add(new GeoPoint(lat, lon));
            }
            main.post(() -> {
                if (activity.isDestroyed() || activity.isFinishing()) return;
                locating = false;
                changed.run();
                if (points.isEmpty()) {
                    Toast.makeText(activity, result == null ? "Поиск города для прогноза недоступен."
                            : "Город не найден. Уточните название в настройках поездки.", Toast.LENGTH_LONG).show();
                } else TripUi.alert(activity).setTitle("Место для прогноза")
                        .setItems(names.toArray(new String[0]), (d, index) -> selected.accept(points.get(index)))
                        .setNegativeButton(R.string.journal_cancel, null).show();
            });
        });
    }

    private void store(String key, long time, JSONObject data) {
        try {
            SharedPreferences.Editor edit = cache.edit();
            if (!cache.contains(key) && cache.getAll().size() >= 12) {
                String oldest = null;
                long at = Long.MAX_VALUE;
                for (String entry : cache.getAll().keySet()) {
                    long saved = new JSONObject(cache.getString(entry, "{}")).optLong("at");
                    if (saved < at) { oldest = entry; at = saved; }
                }
                if (oldest != null) edit.remove(oldest);
            }
            edit.putString(key, new JSONObject().put("at", time).put("data", data).toString()).apply();
        } catch (JSONException ignored) { }
    }

    private static JSONObject get(Uri uri) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(uri.toString()).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(7000);
            connection.setInstanceFollowRedirects(false);
            if (connection.getResponseCode() != 200) return null;
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (output.size() + count > 65536) return null;
                    output.write(buffer, 0, count);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (IOException | JSONException error) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static Double number(JSONObject data, String field, int i) {
        JSONArray values = data.optJSONArray(field);
        if (values == null || values.isNull(i)) return null;
        double number = values.optDouble(i);
        return Double.isFinite(number) ? number : null;
    }

    private static String condition(int code) {
        if (code == 0) return "Ясно";
        if (code <= 3) return "Облачно";
        if (code <= 48) return "Туман";
        if (code >= 95) return "Гроза";
        if (code >= 71 && code <= 77 || code == 85 || code == 86) return "Снег";
        return "Осадки";
    }

    private static void text(LinearLayout body, String value) {
        TripUi.text(body, value, R.style.TextAppearance_TravelApp_Body);
    }
}
