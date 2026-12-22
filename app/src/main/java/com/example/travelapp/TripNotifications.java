package com.example.travelapp;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.ListenerRegistration;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class TripNotifications extends BroadcastReceiver {
    static final int REQUEST = 742;
    private static final String CHANNEL = "trip_reminders";
    private static final String ACTION = "com.example.travelapp.TRIP_REMINDER";
    private static Context app;
    private static String owner;
    private static ListenerRegistration tripListener, settingListener;
    private static Settings settings;
    private static List<DocumentSnapshot> trips;
    private static int generation;

    private static final class Settings {
        final boolean before, evening;
        final int minute;

        Settings(DocumentSnapshot doc) {
            before = doc != null && Boolean.TRUE.equals(doc.getBoolean("before"));
            evening = doc != null && Boolean.TRUE.equals(doc.getBoolean("evening"));
            Long value = doc == null ? null : doc.getLong("minute");
            minute = value == null ? 23 * 60 : (int) Math.min(1439, Math.max(0, value));
        }
    }

    static void watch(Context context, String uid) {
        app = context.getApplicationContext();
        if (Objects.equals(owner, uid)) {
            if (uid == null && !persisted(app).isEmpty()) clear(app);
            else refresh();
            return;
        }
        if (tripListener != null) tripListener.remove();
        if (settingListener != null) settingListener.remove();
        String previous = preferences(app).getString("owner", null);
        if (!Objects.equals(previous, uid)) clear(app);
        owner = uid;
        trips = null;
        settings = null;
        int session = ++generation;
        if (uid == null) return;
        settingListener = ref(uid).addSnapshotListener((snapshot, failure) -> {
            if (session != generation || snapshot == null) return;
            if (snapshot.getMetadata().isFromCache() && !snapshot.exists()) return;
            settings = new Settings(snapshot);
            refresh();
        });
        tripListener = TripData.trips(uid).addSnapshotListener((snapshot, failure) -> {
            if (session != generation || snapshot == null) return;
            if (snapshot.getMetadata().isFromCache() && snapshot.isEmpty()) return;
            trips = snapshot.getDocuments();
            refresh();
        });
    }

    private static DocumentReference ref(String uid) {
        return AccountProfile.document(uid).collection("settings").document("notifications");
    }

    static void show(AppCompatActivity activity, String uid) {
        ref(uid).get().addOnCompleteListener(result -> {
            if (activity.isFinishing() || activity.isDestroyed() || !uid.equals(FirebaseAuth.getInstance().getUid())) return;
            Settings value = new Settings(result.isSuccessful() ? result.getResult() : null);
            LinearLayout form = TripUi.form(activity);
            LinearLayout options = TripUi.panel(form, R.drawable.travel_tonal_panel);
            CompoundButton before = toggle(options, "За день до начала поездки", value.before);
            CompoundButton evening = toggle(options, "Вечером подвести итоги дня", value.evening);
            int[] minute = {value.minute};
            TripUi.gap(options, R.dimen.space_8);
            TextView time = TripUi.action(options, label(minute[0]), R.layout.item_travel_row, () -> {});
            time.setOnClickListener(v -> new TimePickerDialog(activity, (view, hour, mins) -> {
                minute[0] = hour * 60 + mins;
                time.setText(label(minute[0]));
            }, minute[0] / 60, minute[0] % 60, true).show());
            if (!allowed(activity)) TripUi.text(form, "Уведомления отключены в Android.",
                    R.style.TextAppearance_TravelApp_Meta);
            TripUi.dialog(activity, "Уведомления", form, () -> {
                ref(uid).set(TripData.values("before", before.isChecked(), "evening", evening.isChecked(), "minute", minute[0]))
                        .addOnFailureListener(error -> android.widget.Toast.makeText(activity,
                                "Не удалось сохранить настройки уведомлений.", android.widget.Toast.LENGTH_LONG).show());
                if (Build.VERSION.SDK_INT >= 33 && (before.isChecked() || evening.isChecked())
                        && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST);
                }
                return true;
            });
        });
    }

    private static String label(int minute) {
        return String.format(Locale.ROOT, "Вечернее напоминание · %02d:%02d", minute / 60, minute % 60);
    }

    private static CompoundButton toggle(LinearLayout form, String label, boolean checked) {
        androidx.appcompat.widget.SwitchCompat option = new androidx.appcompat.widget.SwitchCompat(form.getContext());
        option.setTextAppearance(R.style.TextAppearance_TravelApp_FormLabel);
        option.setSwitchPadding(TripUi.size(form.getContext(), R.dimen.space_12));
        option.setText(label);
        option.setChecked(checked);
        option.setMinHeight(TripUi.size(form.getContext(), R.dimen.travel_touch_target));
        form.addView(option, new LinearLayout.LayoutParams(-1, -2));
        return option;
    }

    static void refresh() {
        if (app == null || owner == null || trips == null || settings == null) return;
        List<JSONObject> desired = new ArrayList<>();
        if (allowed(app)) for (DocumentSnapshot doc : trips) {
            if (Boolean.TRUE.equals(doc.getBoolean("deleted"))) continue;
            TripData.Trip trip = new TripData.Trip(doc);
            if (trip.completed) continue;
            if (settings.before) add(desired, owner, trip, false, 19 * 60);
            if (settings.evening) add(desired, owner, trip, true, settings.minute);
        }
        List<JSONObject> previous = persisted(app);
        for (JSONObject event : previous) {
            if (desired.stream().noneMatch(entry -> entry.toString().equals(event.toString()))) cancel(app, event);
        }
        persist(app, owner, desired);
        for (JSONObject event : desired) schedule(app, event);
    }

    private static void add(List<JSONObject> events, String uid, TripData.Trip trip, boolean evening, int minute) {
        try {
            JSONObject event = new JSONObject().put("uid", uid).put("trip", trip.id).put("title", trip.title)
                    .put("start", trip.start).put("end", trip.end).put("evening", evening).put("minute", minute);
            if (next(event, System.currentTimeMillis()) > 0) events.add(event);
        } catch (JSONException ignored) { }
    }

    static long next(JSONObject event, long now) {
        long today = TripData.today();
        long first = event.optBoolean("evening") ? Math.max(event.optLong("start"), today) : event.optLong("start") - 1;
        long last = event.optBoolean("evening") ? event.optLong("end") : first;
        for (long day = first; day <= last && day <= first + 1; day++) {
            Calendar date = TripData.calendar(day);
            Calendar local = Calendar.getInstance();
            local.clear();
            int minute = event.optInt("minute");
            local.set(date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH),
                    minute / 60, minute % 60);
            if (local.getTimeInMillis() > now) return local.getTimeInMillis();
        }
        return -1;
    }

    static void cancelTrip(Context context, String uid, String trip) {
        List<JSONObject> values = persisted(context);
        values.removeIf(event -> {
            if (!uid.equals(event.optString("uid")) || !trip.equals(event.optString("trip"))) return false;
            cancel(context, event);
            return true;
        });
        persist(context, preferences(context).getString("owner", null), values);
    }

    private static boolean allowed(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return manager != null && manager.areNotificationsEnabled()
                && (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED);
    }

    private static void schedule(Context context, JSONObject event) {
        long next = next(event, System.currentTimeMillis());
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (next > 0 && alarms != null) {
            PendingIntent intent = alarm(context, event, PendingIntent.FLAG_UPDATE_CURRENT);
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent);
        }
    }

    private static void cancel(Context context, JSONObject event) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        PendingIntent existing = alarm(context, event, PendingIntent.FLAG_NO_CREATE);
        if (alarms != null && existing != null) {
            alarms.cancel(existing);
            existing.cancel();
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(eventId(event), 0);
    }

    private static PendingIntent alarm(Context context, JSONObject event, int flags) {
        Intent intent = new Intent(context, TripNotifications.class).setAction(ACTION)
                .setData(Uri.parse("travelapp://alarm/" + eventId(event)));
        return PendingIntent.getBroadcast(context, 0, intent, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String eventId(JSONObject event) {
        return event.optString("uid") + "/" + event.optString("trip") + "/" + (event.optBoolean("evening") ? "evening" : "before");
    }

    @Override public void onReceive(Context context, Intent intent) {
        String uid = FirebaseAuth.getInstance().getUid();
        List<JSONObject> events = persisted(context);
        if (uid == null || !allowed(context)) return;
        if (!ACTION.equals(intent.getAction())) {
            for (JSONObject event : events) if (uid.equals(event.optString("uid"))) schedule(context, event);
            return;
        }
        for (JSONObject event : events) {
            if (!uid.equals(event.optString("uid")) || !("travelapp://alarm/" + eventId(event)).equals(intent.getDataString())) continue;
            boolean evening = event.optBoolean("evening");
            long today = TripData.today();
            if (evening ? today < event.optLong("start") || today > event.optLong("end") : today != event.optLong("start") - 1) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Напоминания о поездках", NotificationManager.IMPORTANCE_DEFAULT));
            Intent open = TripActivity.open(context, event.optString("trip"))
                    .setData(Uri.parse("travelapp://notice/" + eventId(event)));
            PendingIntent tap = PendingIntent.getActivity(context, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(context, CHANNEL)
                    : new Notification.Builder(context);
            manager.notify(eventId(event), 0, builder.setSmallIcon(R.drawable.ic_reminder)
                    .setContentTitle(evening ? "Подведите итоги дня" : "Завтра начинается поездка")
                    .setContentText(event.optString("title")).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setAutoCancel(true).setContentIntent(tap).build());
            if (evening) schedule(context, event);
            return;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("scheduled_trip_reminders", Context.MODE_PRIVATE);
    }

    private static List<JSONObject> persisted(Context context) {
        List<JSONObject> values = new ArrayList<>();
        try {
            JSONArray entries = new JSONArray(preferences(context).getString("events", "[]"));
            for (int i = 0; i < entries.length(); i++) values.add(entries.getJSONObject(i));
        } catch (JSONException ignored) { }
        return values;
    }

    private static void persist(Context context, String uid, List<JSONObject> events) {
        preferences(context).edit().putString("owner", uid).putString("events", new JSONArray(events).toString()).apply();
    }

    private static void clear(Context context) {
        for (JSONObject event : persisted(context)) cancel(context, event);
        persist(context, null, Collections.emptyList());
    }
}
