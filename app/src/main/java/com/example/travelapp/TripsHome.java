package com.example.travelapp;

import android.view.View;
import android.widget.ImageView;
import androidx.core.view.ViewCompat;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

final class TripsHome {
    private final MainActivity activity;
    private final TravelCatalog catalog = new TravelCatalog();
    private final Runnable login;
    private final TextView add, status;
    private final View retry, empty, explore;
    private final LinearLayout rows;
    private ListenerRegistration registration;
    private String uid;
    private int generation;

    TripsHome(MainActivity activity, Runnable login) {
        this.activity = activity;
        this.login = login;
        add = activity.findViewById(R.id.trip_add);
        status = activity.findViewById(R.id.trip_list_status);
        retry = activity.findViewById(R.id.trip_list_retry);
        empty = activity.findViewById(R.id.trips_empty_state);
        explore = activity.findViewById(R.id.open_explore);
        rows = activity.findViewById(R.id.trip_rows);
        add.setVisibility(View.VISIBLE);
        add.setOnClickListener(v -> {
            if (uid == null) login.run();
            else activity.startActivity(TripActivity.open(activity, null));
        });
        retry.setOnClickListener(v -> subscribe());
        render(Collections.emptyList(), false, false, false, false);
    }

    void connect(FirebaseUser user) {
        String next = user == null ? null : user.getUid();
        if (Objects.equals(uid, next) && (next == null || registration != null)) return;
        disconnect();
        uid = next;
        subscribe();
    }

    void disconnect() {
        generation++;
        if (registration != null) registration.remove();
        registration = null;
        uid = null;
        render(Collections.emptyList(), false, false, false, false);
    }

    private void subscribe() {
        if (registration != null) registration.remove();
        render(Collections.emptyList(), false, false, false, false);
        if (uid == null) return;
        int session = ++generation;
        registration = TripData.trips(uid).addSnapshotListener(MetadataChanges.INCLUDE, (result, error) -> {
            if (session != generation || activity.isDestroyed()) return;
            render(result == null ? Collections.emptyList() : result.getDocuments(), result != null,
                    result != null && result.getMetadata().isFromCache(),
                    result != null && result.getMetadata().hasPendingWrites(), error != null);
        });
    }

    private void render(List<DocumentSnapshot> documents, boolean ready, boolean cached, boolean pending, boolean failed) {
        List<TripData.Trip> trips = new ArrayList<>();
        for (DocumentSnapshot item : documents) {
            if (!Boolean.TRUE.equals(item.getBoolean("deleted"))) trips.add(new TripData.Trip(item));
        }
        add.setText(uid == null ? R.string.auth_login : R.string.trip_add);
        rows.removeAllViews();
        empty.setVisibility(uid != null && ready && !cached && trips.isEmpty() ? View.VISIBLE : View.GONE);
        explore.setVisibility(uid == null || empty.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
        retry.setVisibility(failed ? View.VISIBLE : View.GONE);
        int info = uid == null ? R.string.trip_guest : failed ? R.string.trip_load_error : !ready ? R.string.auth_loading
                : pending ? R.string.catalog_pending : cached ? trips.isEmpty()
                ? R.string.trip_no_cache : R.string.catalog_cached : 0;
        status.setVisibility(info == 0 ? View.GONE : View.VISIBLE);
        if (info != 0) status.setText(info);
        long today = TripData.today();
        trips.sort(Comparator.comparingInt((TripData.Trip trip) -> group(trip, today))
                .thenComparingLong(trip -> trip.completed || trip.end < today ? -trip.end : trip.start));
        String[] headings = {"Текущие", "Предстоящие", "Требуют завершения", "Завершённые"};
        int previous = -1;
        for (TripData.Trip trip : trips) {
            int group = group(trip, today);
            if (group != previous) {
                if (previous != -1) TripUi.gap(rows, R.dimen.space_12);
                ViewCompat.setAccessibilityHeading(TripUi.text(rows, headings[group],
                        R.style.TextAppearance_TravelApp_Section), true);
                previous = group;
            }
            LinearLayout card = TripUi.panel(rows, group == 0 ? R.drawable.travel_active_panel
                    : group == 3 ? R.drawable.travel_tonal_panel : R.drawable.travel_framed_panel);
            LinearLayout row = TripUi.row(card);
            TravelCatalog.City city = catalog.city(trip.catalogId);
            if (city != null && city.photo != 0 && activity.getResources().getConfiguration().fontScale <= 1.3f) {
                ImageView thumb = new ImageView(activity);
                thumb.setImageResource(city.photo);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackgroundResource(R.drawable.travel_card);
                thumb.setClipToOutline(true);
                thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                int side = TripUi.size(activity, R.dimen.travel_card_thumb);
                LinearLayout.LayoutParams image = new LinearLayout.LayoutParams(side, side);
                image.setMarginEnd(TripUi.size(activity, R.dimen.space_12));
                row.addView(thumb, image);
            }
            LinearLayout infoColumn = TripUi.column(activity);
            row.addView(infoColumn, new LinearLayout.LayoutParams(0, -2, 1));
            String state = group == 0 ? "В поездке · День " + trip.todayIndex() + " из " + trip.days()
                    : group == 1 ? "Запланирована" : group == 2 ? "Даты прошли" : "Завершена";
            TripUi.text(infoColumn, state, R.style.TextAppearance_TravelApp_Meta);
            TripUi.text(infoColumn, trip.title, R.style.TextAppearance_TravelApp_Section);
            TripUi.text(infoColumn, trip.dates(), R.style.TextAppearance_TravelApp_Meta);
            TripUi.icon(row, R.drawable.ic_travel_next, null, null);
            ViewCompat.setScreenReaderFocusable(card, true);
            TripUi.link(card, () -> activity.startActivity(TripActivity.open(activity, trip.id)));
        }
    }
    private int group(TripData.Trip trip, long today) {
        if (trip.completed) return 3;
        if (today < trip.start) return 1;
        return today > trip.end ? 2 : 0;
    }
}
