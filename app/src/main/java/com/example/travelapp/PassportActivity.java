package com.example.travelapp;

import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.widget.TextView;
import android.widget.ImageView;
import android.view.ViewGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Source;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PassportActivity extends AppCompatActivity {
    private final Map<String, String> cities = new LinkedHashMap<>();
    private final Map<String, String> places = new LinkedHashMap<>();
    private final List<PassportHistory.City> pages = new ArrayList<>();
    private final Map<String, Integer> catalogPhotos = new LinkedHashMap<>();
    private int pageIndex;
    private boolean settingsOnly;
    private final Map<String, String> catalogNames = new LinkedHashMap<>();
    private FirebaseUser user;
    private LinearLayout body;
    private WikiCatalogLoader wiki;
    private AlertDialog publicDialog;
    private String handle, error;
    private List<String> publishedCities = new ArrayList<>(), publishedPlaces = new ArrayList<>();
    private boolean loading, fromCache, incomplete, visibilityKnown, published, busy;
    private int generation;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) { finish(); return; }
        settingsOnly = getIntent().getBooleanExtra("publicity", false);
        if (state != null) pageIndex = state.getInt("page");
        body = TripUi.page(this, settingsOnly ? "Публичность паспорта" : getString(R.string.passport_title));
        wiki = new WikiCatalogLoader(this);
        TravelCatalog catalog = new TravelCatalog();
        try { catalog.loadPlaces(this); } catch (IOException | JSONException ignored) { }
        for (TravelCatalog.City city : catalog.cities) {
            catalogNames.put(city.id, getString(city.title));
            catalogPhotos.put(city.id, city.photo);
            for (TravelCatalog.Place place : city.places) catalogNames.put(place.id, place.title);
        }
        load();
        if (state == null && getIntent().getBooleanExtra("lookup", false)) lookup();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", pageIndex);
        super.onSaveInstanceState(state);
    }

    @Override protected void onStop() {
        if (publicDialog != null) publicDialog.dismiss();
        super.onStop();
    }

    private boolean valid() {
        FirebaseUser current = FirebaseAuth.getInstance().getCurrentUser();
        return !isFinishing() && !isDestroyed() && current != null && user.getUid().equals(current.getUid());
    }

    private void load() {
        int request = ++generation;
        loading = true;
        incomplete = false;
        fromCache = false;
        error = null;
        render();
        AccountProfile.document(user.getUid()).get().addOnSuccessListener(profile -> {
            if (request != generation || !valid()) return;
            handle = profile.getString("handle");
            loadVisibility(request);
        });
        PassportHistory.read(user.getUid(), result -> {
            if (request != generation || !valid()) return;
            loading = false;
            if (result == null) {
                error = "Не удалось загрузить историю.";
            } else {
                fromCache = result.cached;
                incomplete = result.incomplete;
                pages.clear();
                cities.clear();
                places.clear();
                pages.addAll(result.cities.values());
                for (Map.Entry<String, PassportHistory.City> entry : result.cities.entrySet()) {
                    cities.put(entry.getKey(), entry.getValue().title);
                }
                places.putAll(result.places);
                pageIndex = Math.min(pageIndex, Math.max(0, pages.size() - 1));
            }
            render();
        });
    }

    private DocumentReference publicRecord(String login) {
        return FirebaseFirestore.getInstance().collection("passports").document(login);
    }

    private void loadVisibility(int request) {
        visibilityKnown = false;
        if (handle == null) { render(); return; }
        publicRecord(handle).get(Source.SERVER).addOnCompleteListener(result -> {
            if (!valid() || request != generation) return;
            visibilityKnown = result.isSuccessful();
            if (visibilityKnown) {
                DocumentSnapshot record = result.getResult();
                published = record.exists();
                publishedCities = ids(record, "destinationIds");
                publishedPlaces = ids(record, "placeIds");
            }
            render();
        });
    }

    private void render() {
        if (!valid() || body == null) return;
        body.removeAllViews();
        if (loading) {
            text("Загружаем историю…");
            return;
        }
        if (error != null) text(error);
        if (fromCache || incomplete) text(incomplete ? "Офлайн · история загружена частично." : "Офлайн · история с устройства.");
        if (fromCache || incomplete || error != null) TripUi.button(body, "Обновить", false, this::load);
        if (!settingsOnly) {
            renderBook();
            return;
        }
        if (handle == null) {
            text("Выберите @логин в профиле, чтобы управлять публикацией.");
        } else if (busy) {
            text("Ожидаем ответ сервера…");
        } else if (!visibilityKnown) {
            text("Статус публикации доступен при подключении к интернету.");
            TripUi.button(body, "Проверить статус", false, () -> loadVisibility(generation));
        } else {
            text(published ? "Опубликован · @" + handle : "Приватный");
            if (published) TripUi.button(body, "Скрыть паспорт", false, () ->
                    TripUi.confirm(this, "Скрыть паспорт?", "Скрыть", () -> publish(null, null)));
            if (!user.isEmailVerified()) text("Подтвердите почту для публикации.");
            else if (!pickable(cities).isEmpty() || !pickable(places).isEmpty()) {
                TripUi.button(body, "Выбрать, что показать", true, this::selectVisible);
            }
        }
    }

    private void renderBook() {
        if (pages.isEmpty()) {
            if (error == null) text(fromCache ? "На устройстве пока нет завершённых поездок."
                    : "Завершите поездку, чтобы добавить её в историю.");
            return;
        }
        PassportHistory.City city = pages.get(pageIndex);
        if (pages.size() > 1) {
            LinearLayout navigation = TripUi.row(body);
            TextView prev = TripUi.action(navigation, "‹", R.layout.item_travel_quiet, () -> turnPage(-1));
            prev.setMinWidth(TripUi.size(this, R.dimen.travel_touch_target));
            prev.setContentDescription("Предыдущий город");
            prev.setEnabled(pageIndex > 0);
            TextView label = TripUi.text(navigation, (pageIndex + 1) + " / " + pages.size(), R.style.TextAppearance_TravelApp_Label);
            label.setContentDescription("Страница " + (pageIndex + 1) + " из " + pages.size());
            label.setGravity(android.view.Gravity.CENTER);
            TripUi.weight(label);
            TextView next = TripUi.action(navigation, "›", R.layout.item_travel_quiet, () -> turnPage(1));
            next.setMinWidth(TripUi.size(this, R.dimen.travel_touch_target));
            next.setContentDescription("Следующий город");
            next.setEnabled(pageIndex + 1 < pages.size());
            TripUi.gap(body, R.dimen.space_8);
        }
        LinearLayout paper = TripUi.panel(body, R.drawable.travel_passport_paper);
        Integer photo = catalogPhotos.get(city.id);
        if (photo != null && photo != 0) {
            ImageView image = new ImageView(this);
            image.setImageResource(photo);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundResource(R.drawable.travel_card);
            image.setClipToOutline(true);
            image.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            paper.addView(image, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    TripUi.size(this, R.dimen.travel_photo_hero)));
            TripUi.gap(paper, R.dimen.space_12);
        }
        TripUi.heading(paper, city.title);
        TripUi.gap(paper, R.dimen.space_8);
        TripUi.text(paper, "Посещённые места", R.style.TextAppearance_TravelApp_Section);
        if (city.places.isEmpty()) TripUi.text(paper, "Посещения не отмечены", R.style.TextAppearance_TravelApp_Meta);
        for (String name : city.places.values()) {
            LinearLayout row = TripUi.row(paper);
            TripUi.icon(row, R.drawable.ic_travel_check, null, null);
            TextView place = TripUi.text(row, name, R.style.TextAppearance_TravelApp_Body);
            place.setPaddingRelative(TripUi.size(this, R.dimen.space_8), place.getPaddingTop(), 0, place.getPaddingBottom());
            TripUi.weight(place);
        }
        TripUi.gap(paper, R.dimen.space_12);
        LinearLayout history = TripUi.panel(body, R.drawable.travel_tonal_panel);
        TripUi.text(history, "История поездок", R.style.TextAppearance_TravelApp_Section);
        for (TripData.Trip trip : city.visits) {
            com.google.android.material.button.MaterialButton row = (com.google.android.material.button.MaterialButton)
                    TripUi.action(history, trip.dates(), R.layout.item_travel_row,
                            () -> startActivity(TripActivity.open(this, trip.id)));
            row.setIconResource(R.drawable.ic_travel_calendar);
            TripUi.gap(history, R.dimen.space_6);
        }
    }

    private void turnPage(int change) {
        pageIndex += change;
        render();
        ((android.widget.ScrollView) findViewById(R.id.travel_page_scroll)).scrollTo(0, 0);
    }

    private Map<String, String> pickable(Map<String, String> values) {
        Map<String, String> subset = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!entry.getKey().startsWith(":")) subset.put(entry.getKey(), entry.getValue());
        }
        return subset;
    }

    private void selectVisible() {
        Map<String, String> availableCities = pickable(cities);
        Map<String, String> availablePlaces = pickable(places);
        List<String> ids = new ArrayList<>(availableCities.keySet());
        ids.addAll(availablePlaces.keySet());
        boolean[] checked = new boolean[ids.size()];
        String[] labels = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            boolean city = i < availableCities.size();
            labels[i] = (city ? "Город · " : "Место · ") + (city ? availableCities : availablePlaces).get(ids.get(i));
            checked[i] = (city ? publishedCities : publishedPlaces).contains(ids.get(i));
        }
        AlertDialog confirm = TripUi.alert(this).setTitle("Что видят другие")
                .setMultiChoiceItems(labels, checked, (dialog, which, selected) -> checked[which] = selected)
                .setNegativeButton(R.string.journal_cancel, null).setPositiveButton("Опубликовать", null).create();
        confirm.setOnShowListener(ignored -> confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<String> selectedCities = new ArrayList<>(), selectedPlaces = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) {
                if (checked[i]) (i < availableCities.size() ? selectedCities : selectedPlaces).add(ids.get(i));
            }
            if (selectedCities.size() > 16 || selectedPlaces.size() > 16) {
                toast("Можно выбрать до 16 городов и до 16 мест.");
                return;
            }
            if (selectedCities.isEmpty() && selectedPlaces.isEmpty()) {
                toast("Выберите хотя бы один город или место.");
                return;
            }
            confirm.dismiss();
            publish(selectedCities, selectedPlaces);
        }));
        confirm.show();
    }

    private void publish(List<String> selectedCities, List<String> selectedPlaces) {
        if (busy || handle == null || !valid()) return;
        busy = true;
        render();
        DocumentReference document = publicRecord(handle);
        FirebaseFirestore.getInstance().runTransaction(transaction -> {
            transaction.get(document);
            if (selectedCities == null) transaction.delete(document);
            else transaction.set(document, TripData.values("destinationIds", selectedCities, "placeIds", selectedPlaces));
            return null;
        }).addOnCompleteListener(result -> {
            if (!valid()) return;
            busy = false;
            if (result.isSuccessful()) loadVisibility(generation);
            else {
                toast("Не удалось изменить публикацию. Проверьте подключение и подтверждение почты.");
                render();
            }
        });
    }

    private void lookup() {
        LinearLayout form = TripUi.form(this);
        EditText login = TripUi.field(form, "@логин", "", InputType.TYPE_CLASS_TEXT, 25);
        TripUi.dialog(this, "Найти паспорт", form, () -> {
            String normalized = AccountProfile.normalizeHandle(login.getText().toString());
            if (!AccountProfile.validHandle(normalized)) {
                login.setError("Введите от 3 до 24 символов: латиница, цифры или подчёркивание.");
                return false;
            }
            openPublic(normalized);
            return true;
        });
    }

    private void openPublic(String login) {
        if (publicDialog != null) publicDialog.dismiss();
        LinearLayout content = TripUi.form(this);
        TripUi.text(content, getString(R.string.auth_loading), R.style.TextAppearance_TravelApp_Body);
        AlertDialog dialog = TripUi.alert(this).setTitle("@" + login).setView(TripUi.scroll(content))
                .setPositiveButton(android.R.string.ok, null).show();
        publicDialog = dialog;
        publicRecord(login).get(Source.SERVER).addOnCompleteListener(result -> {
            if (!valid() || !dialog.isShowing()) return;
            content.removeAllViews();
            if (!result.isSuccessful()) {
                TripUi.text(content, "Для просмотра нужен ответ сервера.", R.style.TextAppearance_TravelApp_Body);
                return;
            }
            if (!result.getResult().exists()) {
                TripUi.text(content, "Паспорт приватный или не найден.", R.style.TextAppearance_TravelApp_Body);
                return;
            }
            List<String> cities = ids(result.getResult(), "destinationIds");
            List<String> places = ids(result.getResult(), "placeIds");
            java.util.Set<String> load = new java.util.HashSet<>(cities);
            load.addAll(places);
            load.removeIf(id -> !WikiCatalog.isWikiId(id));
            wiki.request(source -> source.restoreFavorites(load), (cache, failed) -> {
                if (!valid() || !dialog.isShowing()) return;
                Map<String, String> names = new LinkedHashMap<>(catalogNames);
                for (WikiCatalog.Item item : cache) names.put(item.id, item.title);
                publicList(content, "Города", cities, names);
                publicList(content, "Места", places, names);
            });
        });
    }

    private void publicList(LinearLayout view, String title, List<String> ids, Map<String, String> names) {
        if (ids.isEmpty()) return;
        TripUi.text(view, title, R.style.TextAppearance_TravelApp_Section);
        for (String id : ids) TripUi.text(view, names.getOrDefault(id, "Карточка недоступна"), R.style.TextAppearance_TravelApp_Body);
    }

    private List<String> ids(DocumentSnapshot source, String field) {
        List<String> result = new ArrayList<>();
        Object data = source.get(field);
        if (data instanceof List<?>) for (Object value : (List<?>) data) {
            if (value instanceof String) result.add((String) value);
        }
        return result;
    }

    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    private void text(String value) { TripUi.text(body, value, R.style.TextAppearance_TravelApp_Body); }
}
