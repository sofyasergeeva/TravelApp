package com.example.travelapp;

import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.gms.tasks.Task;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.GeoPoint;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.WriteBatch;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

public final class TripActivity extends AppCompatActivity {
    private static final String TRIP = "tripId";
    private static final String[] PARTY_NAMES = {"Один", "Вдвоём", "С семьёй"};
    private static final String[] PARTY_KEYS = {"solo", "couple", "family"};
    private static final String[] COLLECTIONS = {"stops", "days", "expenses"};
    private static final long UNDATED = Long.MIN_VALUE;
    private static final long OVERFLOW = Long.MIN_VALUE + 1;
    private final List<ListenerRegistration> listeners = new ArrayList<>();
    private final List<List<DocumentSnapshot>> records = new ArrayList<>(Arrays.asList(
            Collections.emptyList(), Collections.emptyList(), Collections.emptyList()));
    private final boolean[] loaded = new boolean[3];
    private final boolean[] cached = new boolean[4];
    private final boolean[] pending = new boolean[4];
    private final boolean[] errors = new boolean[4];

    private LinearLayout body;
    private String uid, id;
    private TripData.Trip trip;
    private long selected = UNDATED, generation;
    private boolean editing, report, missingConfirmed, detached;
    private String writeError;
    private int writes;
    private TripForecast forecast;
    private TripPhoto photos;

    static Intent open(Context context, String tripId) {
        return new Intent(context, TripActivity.class).putExtra(TRIP, tripId);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) { finish(); return; }
        uid = user.getUid();
        id = state == null ? getIntent().getStringExtra(TRIP) : state.getString(TRIP);
        selected = state == null ? UNDATED : state.getLong("selected", UNDATED);
        report = state != null && state.getBoolean("report");
        body = TripUi.page(this, getString(R.string.tab_trips));
        forecast = new TripForecast(this, this::render);
        photos = new TripPhoto(this, this::write);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if ((editing || report) && id != null) {
                    editing = false;
                    report = false;
                    render();
                } else finish();
            }
        });
        findViewById(R.id.travel_page_back).setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        if (id == null) showForm(null);
        else render();
    }

    @Override protected void onStart() {
        super.onStart();
        detached = false;
        if (body != null) observe();
    }

    @Override protected void onStop() {
        detached = true;
        detach();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(TRIP, id);
        state.putLong("selected", selected);
        state.putBoolean("report", report);
        super.onSaveInstanceState(state);
    }

    private boolean active() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        return !isFinishing() && !isDestroyed() && user != null && uid.equals(user.getUid());
    }

    private DocumentReference tripRef() { return TripData.trips(uid).document(id); }

    private void detach() {
        generation++;
        for (ListenerRegistration listener : listeners) listener.remove();
        listeners.clear();
    }

    private void observe() {
        detach();
        if (!active()) { finish(); return; }
        if (id == null) return;
        Arrays.fill(errors, false);
        long current = generation;
        DocumentReference doc = tripRef();
        listeners.add(doc.addSnapshotListener(MetadataChanges.INCLUDE, (result, error) -> {
            if (current != generation || !active()) return;
            errors[3] = error != null;
            if (result != null) {
                cached[3] = result.getMetadata().isFromCache();
                pending[3] = result.getMetadata().hasPendingWrites();
                missingConfirmed = !cached[3] && !result.exists();
                if (Boolean.TRUE.equals(result.getBoolean("deleted"))) { finish(); return; }
                trip = result.exists() ? new TripData.Trip(result) : null;
                if (trip != null && selected == UNDATED) {
                    selected = trip.todayIndex() == 0 ? trip.start : TripData.today();
                }
            }
            render();
        }));
        for (int i = 0; i < COLLECTIONS.length; i++) {
            int index = i;
            listeners.add(doc.collection(COLLECTIONS[i]).addSnapshotListener(MetadataChanges.INCLUDE, (result, error) -> {
                if (current != generation || !active()) return;
                errors[index] = error != null;
                if (result != null) {
                    records.set(index, result.getDocuments());
                    loaded[index] = true;
                    cached[index] = result.getMetadata().isFromCache();
                    pending[index] = result.getMetadata().hasPendingWrites();
                }
                render();
            }));
        }
    }

    private void write(Task<Void> task) {
        writes++;
        writeError = null;
        task.addOnCompleteListener(result -> {
            writes--;
            if (!active()) return;
            if (!result.isSuccessful()) {
                writeError = "Изменение не сохранено. Проверьте подключение и доступ.";
                android.widget.Toast.makeText(this, writeError, android.widget.Toast.LENGTH_LONG).show();
            }
            render();
        });
        render();
    }

    private void render() {
        if (body == null || editing || detached || !active() || id == null) return;
        body.removeAllViews();
        pageTitle(report ? "Итоги путешествия" : "Поездка");
        if (trip == null) {
            if (errors[3] || missingConfirmed) message(body, "Поездка недоступна.");
            else if (cached[3]) message(body, "Поездка ещё не загружена на устройство.");
            else message(body, getString(R.string.auth_loading));
            if (errors[3] || cached[3]) TripUi.button(body, "Повторить", false, this::observe);
            if (writeError != null) message(body, writeError);
            return;
        }
        LinearLayout hero = TripUi.panel(body, R.drawable.travel_active_panel);
        LinearLayout header = TripUi.row(hero);
        LinearLayout identity = TripUi.column(this);
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        TripUi.heading(identity, trip.title);
        TripUi.text(identity, trip.dates() + (trip.completed ? " · Завершена" : ""), R.style.TextAppearance_TravelApp_Body);
        if (!report) TripUi.icon(header, R.drawable.ic_travel_more, "Настройки поездки", this::actions);
        boolean anyPending = writes > 0;
        for (boolean item : pending) anyPending |= item;
        if (writeError != null) message(body, writeError);
        else if (anyPending) message(body, getString(R.string.catalog_pending));
        else if (cached[3]) message(body, "Данные с устройства");
        boolean failed = errors[0] || errors[1] || errors[2] || errors[3];
        if (failed) {
            message(body, "Часть данных пока недоступна.");
            TripUi.button(body, "Повторить", false, this::observe);
        }
        if (report) renderReport();
        else renderJournal();
    }

    private void renderJournal() {
        dayNavigation();
        if (selected == TripData.today() && !trip.completed) {
            forecast.request(trip);
            forecast.renderToday(body, trip, point -> write(tripRef().update("point", point)));
        }
        List<DocumentSnapshot> stops = new ArrayList<>();
        for (DocumentSnapshot item : records.get(0)) {
            long date = stopDate(item);
            if (selected == OVERFLOW ? date < trip.start || date > trip.end : date == selected) stops.add(item);
        }
        stops.sort(Comparator.comparingLong(item -> TripData.number(item, "position")));
        long visited = stops.stream().filter(doc -> Boolean.TRUE.equals(doc.getBoolean("visited"))).count();
        long spent = stops.stream().mapToLong(doc -> TripData.number(doc, "spent")).sum();
        if (selected != OVERFLOW) {
            spent += legacyFor(selected);
            String date = TripData.iso(selected);
            for (DocumentSnapshot summary : records.get(1)) {
                if (date.equals(summary.getId())) spent += TripData.number(summary, "extra");
            }
        }
        LinearLayout totals = TripUi.panel(body, R.drawable.travel_tonal_panel);
        if (loaded[0]) TripUi.text(totals, "Посещено " + visited + " из " + stops.size()
                + " · " + TripData.money(spent) + (selected == OVERFLOW ? "" : " за день"),
                R.style.TextAppearance_TravelApp_Card);
        long total = totalExpenses();
        if (trip.budget > 0 || total > 0) message(totals, "Потрачено " + TripData.money(total) + (trip.budget > 0
                ? " из " + TripData.money(trip.budget) : ""));
        if (totals.getChildCount() == 0) message(totals, "Загружаем данные поездки…");

        boolean compactHeader = TripUi.compact(this);
        LinearLayout placesHeader = compactHeader ? body : TripUi.row(body);
        TextView placesTitle = TripUi.text(placesHeader, "Места", R.style.TextAppearance_TravelApp_Section);
        androidx.core.view.ViewCompat.setAccessibilityHeading(placesTitle, true);
        if (!compactHeader) TripUi.weight(placesTitle);
        if (selected != OVERFLOW) {
            com.google.android.material.button.MaterialButton add = (com.google.android.material.button.MaterialButton)
                    TripUi.button(placesHeader, "Добавить место", true, () -> stopForm(null));
            add.setIconResource(R.drawable.ic_travel_add);
            if (!compactHeader) add.getLayoutParams().width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        TripUi.gap(body, R.dimen.space_8);
        if (!loaded[0]) message(body, "Загружаем места…");
        if (stops.isEmpty() && loaded[0]) {
            LinearLayout empty = TripUi.panel(body, R.drawable.travel_tonal_panel);
            message(empty, cached[0] && records.get(0).isEmpty()
                    ? "Сохранённых мест на устройстве пока нет." : "На этот день мест пока нет.");
        } else if (!stops.isEmpty()) {
            LinearLayout list = TripUi.panel(body);
            for (int i = 0; i < stops.size(); i++) {
                DocumentSnapshot item = stops.get(i);
                if (i > 0) {
                    View line = new View(this);
                    line.setBackgroundResource(R.color.travel_line);
                    list.addView(line, new LinearLayout.LayoutParams(-1, TripUi.size(this, R.dimen.space_2) / 2));
                }
                LinearLayout row = TripUi.row(list);
                CheckBox mark = new androidx.appcompat.widget.AppCompatCheckBox(this);
                mark.setMinWidth(TripUi.size(this, R.dimen.travel_touch_target));
                mark.setMinHeight(TripUi.size(this, R.dimen.travel_touch_target));
                String title = TripData.value(item.getString("title"));
                mark.setContentDescription("Посещение: " + title);
                mark.setChecked(Boolean.TRUE.equals(item.getBoolean("visited")));
                row.addView(mark, new LinearLayout.LayoutParams(-2, -2));
                mark.setOnCheckedChangeListener((view, value) -> write(item.getReference().update("visited", value)));
                LinearLayout details = TripUi.row(row);
                TripUi.weight(details);
                LinearLayout words = TripUi.column(this);
                details.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                TripUi.text(words, title, R.style.TextAppearance_TravelApp_Card);
                String location = address(item);
                if (!location.isEmpty()) TripUi.text(words, location, R.style.TextAppearance_TravelApp_Meta);
                long price = TripData.number(item, "spent");
                if (price > 0) TripUi.text(words, TripData.money(price), R.style.TextAppearance_TravelApp_Meta);
                TripUi.icon(details, R.drawable.ic_travel_next, null, null);
                details.setMinimumHeight(TripUi.size(this, R.dimen.travel_touch_target));
                androidx.core.view.ViewCompat.setScreenReaderFocusable(details, true);
                TripUi.link(details, () -> stopForm(item));
            }
        }
        if (selected != OVERFLOW) {
            TextView day = TripUi.action(body, "Итоги дня", R.layout.item_travel_row, this::dayForm);
            ((com.google.android.material.button.MaterialButton) day).setIconResource(R.drawable.ic_travel_check);
        }
    }

    private void dayNavigation() {
        if (selected != OVERFLOW && (selected < trip.start || selected > trip.end)) selected = trip.start;
        LinearLayout header = TripUi.row(body);
        TextView heading = TripUi.text(header, selected == OVERFLOW ? "Без даты и вне поездки" : formatDay(selected),
                R.style.TextAppearance_TravelApp_Section);
        TripUi.weight(heading);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
        if (selected != OVERFLOW) {
            TripUi.icon(header, R.drawable.ic_travel_calendar, "Выбрать дату",
                    () -> chooseDate(selected, trip.start, trip.end, this::selectDay));
            int visible = getResources().getConfiguration().screenWidthDp >= 600
                    && getResources().getConfiguration().fontScale <= 1.65f ? 5 : 3;
            long first = Math.max(trip.start, Math.min(selected - visible / 2, trip.end - visible + 1));
            LinearLayout strip = TripUi.row(body);
            for (long date = first; date <= Math.min(trip.end, first + visible - 1); date++) {
                long target = date;
                java.util.Calendar value = TripData.calendar(target);
                String weekday = value.getDisplayName(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.SHORT,
                        Locale.forLanguageTag("ru-RU"));
                TextView day = TripUi.action(strip, weekday + "\n" + value.get(java.util.Calendar.DAY_OF_MONTH),
                        target == selected ? R.layout.item_travel_primary : R.layout.item_travel_tonal, () -> selectDay(target));
                day.setContentDescription(formatDay(target));
                day.setSelected(target == selected);
                TripUi.weight(day);
                if (target != first) {
                    LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) day.getLayoutParams();
                    layout.setMarginStart(TripUi.size(this, R.dimen.space_6));
                }
            }
            TripUi.gap(body, R.dimen.space_12);
        }
        if (selected != TripData.today() && trip.todayIndex() != 0) {
            TripUi.action(body, "Сегодня", R.layout.item_travel_quiet, () -> selectDay(TripData.today()));
        }
        boolean outside = records.get(0).stream().anyMatch(doc -> stopDate(doc) < trip.start || stopDate(doc) > trip.end);
        if (selected == OVERFLOW) TripUi.button(body, "К дням поездки", false, () -> selectDay(trip.start));
        else if (outside) TripUi.button(body, "Без даты и вне поездки", false, () -> selectDay(OVERFLOW));
    }

    private void selectDay(long day) { selected = day; render(); }

    private void actions() {
        String[] options = {"Редактировать поездку", "Итоги путешествия",
                trip.completed ? "Возобновить поездку" : "Завершить поездку", "Убрать поездку"};
        TripUi.alert(this).setTitle("Поездка").setItems(options, (dialog, index) -> {
            if (index == 0) showForm(trip);
            else if (index == 1) { report = true; render(); }
            else if (index == 2) {
                boolean completed = !trip.completed;
                TripUi.confirm(this, options[2] + "?", options[2], () -> {
                    report = completed;
                    write(tripRef().update("completed", completed));
                });
            } else TripUi.confirmDanger(this, "Убрать поездку из списка?", "Убрать", () -> {
                TripNotifications.cancelTrip(this, uid, id);
                write(tripRef().update("deleted", true));
            });
        }).show();
    }

    private void showForm(TripData.Trip original) {
        editing = true;
        body.removeAllViews();
        pageTitle(original == null ? "Новая поездка" : "Редактировать поездку");
        TripData.Selection initial = original == null ? TripData.Selection.read(getIntent()) : null;
        String oldTitle = original != null ? original.title : initial != null && !initial.place ? initial.title : "";
        EditText name = TripUi.field(body, "Куда едем?", oldTitle, InputType.TYPE_CLASS_TEXT, 100);
        JournalPicker picker = new JournalPicker(name, appendColumn(body), false, uid);
        long[] dates = original == null ? new long[]{TripData.today(), TripData.today() + 2}
                : new long[]{original.start, original.end};
        TripUi.text(body, "Даты поездки", R.style.TextAppearance_TravelApp_Section);
        boolean horizontal = !TripUi.compact(this);
        LinearLayout dateFields = horizontal ? TripUi.row(body) : body;
        TextView start = TripUi.action(dateFields, "", R.layout.item_travel_tonal, () -> {});
        TextView end = TripUi.action(dateFields, "", R.layout.item_travel_tonal, () -> {});
        if (horizontal) {
            TripUi.weight(start);
            TripUi.weight(end);
            ((LinearLayout.LayoutParams) end.getLayoutParams()).setMarginStart(TripUi.size(this, R.dimen.space_8));
        } else {
            ((LinearLayout.LayoutParams) end.getLayoutParams()).topMargin = TripUi.size(this, R.dimen.space_8);
        }
        TextView duration = message(body, "");
        Runnable showDates = () -> {
            start.setText("Начало\n" + TripData.display(dates[0]));
            end.setText("Окончание\n" + TripData.display(dates[1]));
            duration.setText("Дней: " + (dates[1] - dates[0] + 1));
            duration.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.travel_muted));
        };
        start.setOnClickListener(v -> chooseDate(dates[0], 0, 0, value -> {
            dates[0] = value;
            if (dates[1] < value) dates[1] = value;
            showDates.run();
        }));
        end.setOnClickListener(v -> chooseDate(dates[1], dates[0], dates[0] + 365, value -> {
            dates[1] = value;
            showDates.run();
        }));
        showDates.run();
        int party = original == null ? 0 : Arrays.asList(PARTY_KEYS).indexOf(original.party);
        TripUi.text(body, "С кем едем?", R.style.TextAppearance_TravelApp_Section);
        boolean compactParty = TripUi.compact(this);
        LinearLayout partyOptions = compactParty ? TripUi.panel(body, R.drawable.travel_tonal_panel) : TripUi.row(body);
        TextView[] parties = new TextView[PARTY_NAMES.length];
        int[] company = {Math.max(0, party)};
        for (int i = 0; i < parties.length; i++) {
            int option = i;
            parties[i] = TripUi.action(partyOptions, PARTY_NAMES[i], R.layout.item_travel_tonal, () -> {
                company[0] = option;
                markParty(parties, option);
            });
            if (!compactParty) {
                TripUi.weight(parties[i]);
                if (i > 0) ((LinearLayout.LayoutParams) parties[i].getLayoutParams())
                        .setMarginStart(TripUi.size(this, R.dimen.space_6));
            }
        }
        markParty(parties, company[0]);
        TripUi.gap(body, R.dimen.space_12);
        EditText budget = moneyField(body, "Бюджет, ₽ (необязательно)", original == null ? 0 : original.budget);
        TripUi.button(body, original == null ? "Создать поездку" : "Сохранить изменения", true, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Укажите город"); name.requestFocus(); return; }
            long cents = TripData.parseMoney(budget.getText().toString(), true);
            if (cents < 0) { budget.setError("Проверьте сумму в рублях"); budget.requestFocus(); return; }
            if (dates[1] < dates[0] || dates[1] - dates[0] > 365) {
                duration.setText("Проверьте даты поездки");
                duration.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.travel_error));
                end.requestFocus(); return;
            }
            TripData.Selection found = picker.selected();
            if (found == null && title.equalsIgnoreCase(oldTitle)) found = initial;
            String catalogId = found == null ? null : found.id;
            GeoPoint point = found == null ? null : found.point;
            if (original != null && title.equalsIgnoreCase(original.title) && point == null) {
                catalogId = original.catalogId;
                point = original.point;
            }
            Map<String, Object> values = TripData.values("destination", title, "destinationId", catalogId,
                    "startDate", TripData.stamp(dates[0]), "endDate", TripData.stamp(dates[1]),
                    "party", PARTY_KEYS[company[0]],
                    "withChildren", original != null && original.children, "point", point, "budget", cents);
            if (original == null) {
                values.put("completed", false);
                DocumentReference ref = TripData.trips(uid).document();
                id = ref.getId();
                editing = false;
                write(ref.set(values));
                observe();
            } else {
                if (dates[0] != original.start && (!loaded[0] || cached[0] && records.get(0).isEmpty())) {
                    duration.setText("Загрузите план, прежде чем менять начало поездки");
                    duration.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.travel_error));
                    return;
                }
                WriteBatch batch = FirebaseFirestore.getInstance().batch().update(tripRef(), values);
                if (dates[0] != original.start) {
                    for (DocumentSnapshot stop : records.get(0)) {
                        if (stop.getString("date") == null && stop.getLong("day") != null) {
                            batch.update(stop.getReference(), "date", TripData.iso(stopDate(stop)));
                        }
                    }
                }
                editing = false;
                write(batch.commit());
            }
        });
    }

    private void markParty(TextView[] options, int selected) {
        for (int i = 0; i < options.length; i++) {
            TextView option = options[i];
            boolean active = i == selected;
            option.setSelected(active);
            androidx.core.view.ViewCompat.setStateDescription(option, active ? "Выбрано" : null);
            option.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    androidx.core.content.ContextCompat.getColor(this, active ? R.color.travel_brand : R.color.travel_eucalyptus)));
            option.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                    active ? R.color.travel_surface : R.color.travel_brand_dark));
        }
    }

    private void stopForm(DocumentSnapshot existing) {
        LinearLayout form = TripUi.form(this);
        EditText name = TripUi.field(form, "Название", existing == null ? "" : existing.getString("title"),
                InputType.TYPE_CLASS_TEXT, 120);
        EditText address = TripUi.field(form, "Адрес", existing == null ? "" : address(existing),
                InputType.TYPE_CLASS_TEXT, 250);
        JournalPicker picker = existing == null ? new JournalPicker(name, appendColumn(form), true, uid) : null;
        long originalDay = existing == null ? selected == OVERFLOW ? trip.start : selected : stopDate(existing);
        int plannedDay = originalDay >= trip.start && originalDay <= trip.end ? (int) (originalDay - trip.start) + 1 : 0;
        String[] dates = new String[trip.days() + 1];
        dates[0] = "Без даты";
        for (int i = 1; i < dates.length; i++) dates[i] = formatDay(trip.start + i - 1);
        Spinner day = TripUi.choice(form, "День", dates, plannedDay);
        CheckBox visited = check(form, "Место посещено", existing != null
                && Boolean.TRUE.equals(existing.getBoolean("visited")));
        TripUi.gap(form, R.dimen.space_8);
        EditText note = TripUi.field(form, "Впечатления", existing == null ? "" : note(existing),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 1000);
        EditText spent = moneyField(form, "Потрачено здесь, ₽", existing == null ? 0 : TripData.number(existing, "spent"));
        if (existing != null) {
            photos.bind(form, existing, records.get(0));
            TextView delete = TripUi.action(form, "Удалить место", R.layout.item_travel_quiet, () -> TripUi.confirmDanger(this, "Удалить место и его фото?", "Удалить", () -> {
                WriteBatch batch = FirebaseFirestore.getInstance().batch();
                String slot = existing.getString("photoSlot");
                if (slot != null) batch.delete(tripRef().collection("photos").document(slot));
                batch.delete(existing.getReference());
                write(batch.commit());
                TripUi.closeForm(form);
            }));
            delete.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.travel_error));
        }
        TripUi.dialog(this, existing == null ? "Добавить место" : "Место в поездке", form, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Укажите название"); return false; }
            long amount = TripData.parseMoney(spent.getText().toString(), true);
            if (amount < 0) { spent.setError("Проверьте сумму в рублях"); return false; }
            int position = day.getSelectedItemPosition();
            String date = position == 0 ? null : TripData.iso(trip.start + position - 1);
            TripData.Selection catalog = picker == null ? null : picker.selected();
            String location = address.getText().toString().trim();
            if (location.isEmpty() && catalog != null) location = catalog.note;
            Map<String, Object> values = TripData.values("title", title, "date", date,
                    "day", position == 0 ? null : position, "address", location, "visited", visited.isChecked(),
                    "note", note.getText().toString().trim(), "spent", amount);
            if (existing == null) {
                values.put("placeId", catalog == null ? null : catalog.id);
                values.put("point", catalog == null ? null : catalog.point);
                values.put("position", System.currentTimeMillis());
                values.put("planned", !(selected == TripData.today() && visited.isChecked()));
                write(tripRef().collection("stops").document().set(values));
            } else write(existing.getReference().update(values));
            return true;
        });
    }

    private void dayForm() {
        String date = TripData.iso(selected);
        DocumentSnapshot entry = records.get(1).stream().filter(doc -> date.equals(doc.getId())).findFirst().orElse(null);
        LinearLayout form = TripUi.form(this);
        LinearLayout highlight = TripUi.panel(form, R.drawable.travel_tonal_panel);
        TripUi.text(highlight, formatDay(selected), R.style.TextAppearance_TravelApp_Card);
        long count = records.get(0).stream().filter(doc -> stopDate(doc) == selected)
                .filter(doc -> Boolean.TRUE.equals(doc.getBoolean("visited"))).count();
        message(highlight, "Посещено мест: " + count);
        Long previous = entry == null ? null : entry.getLong("steps");
        EditText steps = TripUi.field(form, "Шаги за день", previous == null ? "" : previous.toString(),
                InputType.TYPE_CLASS_NUMBER, 6);
        long cost = records.get(0).stream().filter(doc -> stopDate(doc) == selected)
                .mapToLong(doc -> TripData.number(doc, "spent")).sum() + legacyFor(selected);
        LinearLayout expenses = TripUi.panel(form, R.drawable.travel_tonal_panel);
        TripUi.text(expenses, "Учтённые расходы", R.style.TextAppearance_TravelApp_Card);
        TripUi.text(expenses, TripData.money(cost), R.style.TextAppearance_TravelApp_Number);
        EditText expense = moneyField(form, "Дополнительные расходы, ₽", entry == null ? 0 : TripData.number(entry, "extra"));
        EditText note = TripUi.field(form, "Впечатления", entry == null ? "" : TripData.value(entry.getString("note")),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 1500);
        TripUi.dialog(this, "Итоги дня", form, () -> {
            String value = steps.getText().toString().trim();
            Long walked = null;
            if (!value.isEmpty()) {
                if (!value.matches("[0-9]{1,6}") || Long.parseLong(value) > 200000) {
                    steps.setError("Введите от 0 до 200 000"); return false;
                }
                walked = Long.valueOf(value);
            }
            long extra = TripData.parseMoney(expense.getText().toString(), true);
            if (extra < 0) { expense.setError("Проверьте сумму в рублях"); return false; }
            write(tripRef().collection("days").document(date).set(TripData.values("steps", walked,
                    "extra", expense.getText().toString().trim().isEmpty() ? null : extra,
                    "note", note.getText().toString().trim())));
            return true;
        });
    }

    private void renderReport() {
        LinearLayout counts = TripUi.panel(body, R.drawable.travel_tonal_panel);
        if (!loaded[0] || !loaded[1] || !loaded[2]) message(counts, "Загружаем данные отчёта…");
        if (cached[0] || cached[1] || cached[2]) message(counts, "Отчёт по данным, загруженным на устройство.");
        long total = totalExpenses();
        TripUi.text(counts, "Фактические расходы", R.style.TextAppearance_TravelApp_Card);
        TripUi.text(counts, TripData.money(total), R.style.TextAppearance_TravelApp_Number);
        if (trip.budget > 0) message(counts, "Планировали " + TripData.money(trip.budget));
        if (trip.budget > 0) message(counts, trip.budget >= total
                ? "Осталось " + TripData.money(trip.budget - total) : "Сверх бюджета " + TripData.money(total - trip.budget));
        long planned = records.get(0).stream().filter(doc -> !Boolean.FALSE.equals(doc.getBoolean("planned"))).count();
        long visited = records.get(0).stream().filter(doc -> Boolean.TRUE.equals(doc.getBoolean("visited"))).count();
        LinearLayout visits = TripUi.panel(body);
        TripUi.text(visits, "Посещения", R.style.TextAppearance_TravelApp_Section);
        TripUi.text(visits, Long.toString(visited), R.style.TextAppearance_TravelApp_Number);
        message(visits, "Запланировано мест: " + planned);
        int stepDays = 0;
        long steps = 0;
        List<DocumentSnapshot> days = new ArrayList<>(records.get(1));
        days.sort(Comparator.comparing(DocumentSnapshot::getId));
        for (DocumentSnapshot day : days) {
            Long amount = day.getLong("steps");
            if (amount != null) { stepDays++; steps += amount; }
        }
        if (stepDays != 0) message(visits, "В среднем шагов: " + Math.round((double) steps / stepDays)
                + " · Заполнено дней: " + stepDays);
        for (DocumentSnapshot day : days) {
            String note = TripData.value(day.getString("note"));
            if (note.isEmpty()) continue;
            LinearLayout memory = TripUi.panel(body);
            TripUi.text(memory, day.getId(), R.style.TextAppearance_TravelApp_Meta);
            message(memory, note);
        }
        TripUi.button(body, "Открыть дневник", true, () -> { report = false; render(); });
    }

    private long totalExpenses() {
        return records.get(0).stream().mapToLong(doc -> TripData.number(doc, "spent")).sum()
                + records.get(1).stream().mapToLong(doc -> TripData.number(doc, "extra")).sum()
                + records.get(2).stream().mapToLong(doc -> TripData.number(doc, "amount")).sum();
    }

    private long legacyFor(long day) {
        return records.get(2).stream().filter(doc -> TripData.epochDay(doc.getTimestamp("date")) == day)
                .mapToLong(doc -> TripData.number(doc, "amount")).sum();
    }

    private long stopDate(DocumentSnapshot stop) {
        String date = stop.getString("date");
        if (date != null) {
            try {
                SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
                parser.setTimeZone(TimeZone.getTimeZone("UTC"));
                parser.setLenient(false);
                Date parsed = parser.parse(date);
                if (parsed != null) return Math.floorDiv(parsed.getTime(), TripData.DAY_MS);
            } catch (java.text.ParseException ignored) { }
        }
        Long legacy = stop.getLong("day");
        return legacy == null ? UNDATED : trip.start + legacy - 1;
    }

    private static String address(DocumentSnapshot item) {
        return TripData.value(item.getString("address"));
    }

    private static String note(DocumentSnapshot item) { return TripData.value(item.getString("note")); }

    private void pageTitle(String title) { ((TextView) findViewById(R.id.travel_page_title)).setText(title); }

    private LinearLayout appendColumn(LinearLayout parent) {
        LinearLayout column = TripUi.column(this);
        parent.addView(column);
        return column;
    }

    private EditText moneyField(LinearLayout form, String label, long cents) {
        return TripUi.field(form, label, cents == 0 ? "" : BigDecimal.valueOf(cents, 2).toPlainString(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL, 14);
    }

    private CheckBox check(LinearLayout form, String title, boolean value) {
        CheckBox box = new androidx.appcompat.widget.AppCompatCheckBox(this);
        box.setText(title);
        box.setChecked(value);
        box.setMinHeight(TripUi.size(this, R.dimen.travel_touch_target));
        form.addView(box);
        return box;
    }

    private TextView message(LinearLayout form, String label) {
        return TripUi.text(form, label, R.style.TextAppearance_TravelApp_Body);
    }

    private String formatDay(long day) {
        SimpleDateFormat formatter = new SimpleDateFormat("EEEE, d MMMM", new Locale("ru"));
        formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
        return formatter.format(new Date(day * TripData.DAY_MS));
    }

    private interface DateChosen { void select(long day); }

    private void chooseDate(long value, long min, long max, DateChosen chosen) {
        long initial = max == 0 ? value : Math.min(Math.max(value, min), max);
        Calendar date = TripData.calendar(initial);
        DatePickerDialog picker = new DatePickerDialog(this,
                (view, year, month, day) -> chosen.select(TripData.day(year, month, day)),
                date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH));
        if (min != 0) picker.getDatePicker().setMinDate(localDayMillis(min));
        if (max != 0) picker.getDatePicker().setMaxDate(localDayMillis(max));
        picker.show();
    }

    private long localDayMillis(long day) {
        Calendar local = Calendar.getInstance();
        Calendar utc = TripData.calendar(day);
        local.clear();
        local.set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH));
        return local.getTimeInMillis();
    }
}
