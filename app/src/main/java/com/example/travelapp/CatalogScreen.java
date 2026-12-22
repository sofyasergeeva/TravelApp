package com.example.travelapp;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.util.LruCache;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.firebase.auth.FirebaseUser;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Locale;

final class CatalogScreen {
    private static final int ALL = 0, SAVED = 2;
    private static final String[] CATEGORIES = {"Все", "Пляжный отдых", "Культура и история",
            "Природа и походы", "Горнолыжный отдых", "Оздоровительный отдых"};
    private final Set<String> expanded = new HashSet<>();
    private int category;
    private final AppCompatActivity activity;
    private final Runnable navigationChanged;
    private final Runnable login;
    private final TravelCatalog data = new TravelCatalog();
    private final CatalogAccount account = new CatalogAccount(this::accountChanged);
    private final ScrollView details;
    private final EditText search;
    private final WikiCatalogLoader wiki;
    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private final Runnable delayedSearch = () -> searchOnline(false);
    private final LruCache<String, Set<String>> recentSearches = new LruCache<>(12);
    private long nextSearchAt;
    private boolean searchQueued;
    private boolean guidesReady;
    private Map<String, OfflineGuides.Guide> guides = Collections.emptyMap();
    private final Set<String> savingGuides = new HashSet<>();
    private final Set<String> failedGuides = new HashSet<>();
    private final Set<String> attemptedGuides = new HashSet<>();
    private final Set<String> pruningGuides = new HashSet<>();
    private final Map<String, WikiCatalog.Item> wikiItems = new LinkedHashMap<>();
    private final Set<String> attemptedFavorites = new HashSet<>();
    private final Set<String> loadingNearby = new HashSet<>();
    private final Set<String> failedNearby = new HashSet<>();
    private WikiCatalog.Item wikiDetail;
    private String wikiParent;
    private String restoreWikiId;
    private String searchedOnline = "";
    private Set<String> onlineResults = Collections.emptySet();
    private boolean wikiSearching;
    private boolean wikiSearchFailed;
    private boolean restoringFavorites;
    private String accountUid;
    private int accountGeneration;
    private TravelCatalog.City city;
    private TravelCatalog.Place place;
    private int cityScroll;
    private int selectedTab;
    private boolean dataError;

    CatalogScreen(AppCompatActivity activity, Runnable navigationChanged, Runnable login) {
        this.activity = activity;
        this.navigationChanged = navigationChanged;
        this.login = login;
        details = activity.findViewById(R.id.screen_destination);
        search = activity.findViewById(R.id.catalog_search);
        wiki = new WikiCatalogLoader(activity);
        if (activity.getResources().getConfiguration().fontScale > 1.2f) {
            ((LinearLayout) activity.findViewById(R.id.place_actions)).setOrientation(LinearLayout.VERTICAL);
        }
        activity.findViewById(R.id.destination_offline_retry).setOnClickListener(v -> {
            if (wikiDetail != null && savedCities().contains(wikiDetail.id)) saveGuide(wikiDetail.id);
        });
        activity.findViewById(R.id.wiki_retry_places).setOnClickListener(v -> {
            if (wikiDetail != null && wikiDetail.isCity()) loadNearby(wikiDetail);
        });
        try {
            data.loadPlaces(activity);
        } catch (IOException | JSONException error) {
            dataError = true;
            Log.e("TravelCatalog", "Invalid bundled places", error);
        }
        LinearLayout categories = activity.findViewById(R.id.guide_categories);
        for (int i = 0; i < CATEGORIES.length; i++) {
            int value = i;
            TextView chip = new androidx.appcompat.widget.AppCompatTextView(activity, null, android.R.attr.textViewStyle);
            chip.setText(CATEGORIES[i]);
            chip.setTextAppearance(R.style.TextAppearance_TravelApp_Label);
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setMinHeight(size(R.dimen.travel_touch_target));
            int pad = size(R.dimen.space_12);
            chip.setPadding(pad, 0, pad, 0);
            chip.setBackgroundResource(R.drawable.travel_chip);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginEnd(size(R.dimen.space_8));
            categories.addView(chip, lp);
            TripUi.link(chip, () -> {
                category = value;
                scheduleOnline(800);
                renderList();
            });
        }
        activity.findViewById(R.id.catalog_photo_credits).setOnClickListener(v -> showCredits());
        activity.findViewById(R.id.destination_save).setOnClickListener(v -> toggleDetailFavorite());
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideSearchKeyboard();
            scheduleOnline(0);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                scheduleOnline(800);
                renderList();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        renderList();
        wiki.request(ignored -> {}, (cache, failed) -> {
            if (!updateWikiCache(cache)) return;
            restoreWikiDetails();
            accountChanged();
        });
    }

    void connect(FirebaseUser user) {
        String uid = user == null ? null : user.getUid();
        if (!Objects.equals(accountUid, uid)) {
            accountUid = uid;
            accountGeneration++;
            attemptedFavorites.clear();
            restoringFavorites = false;
            guides = Collections.emptyMap();
            guidesReady = false;
            savingGuides.clear();
            failedGuides.clear();
            attemptedGuides.clear();
            pruningGuides.clear();
            if (uid != null) {
                int session = accountGeneration;
                wiki.updateGuides(uid, null, Collections.emptySet(), (saved, failed) -> {
                    if (applyGuides(session, saved)) {
                        accountChanged();
                        if (wikiDetail != null) renderOnlineDetail();
                    }
                });
            }
        }
        account.connect(uid);
        if (!detailOpen()) scheduleOnline(800);
        accountChanged();
    }

    void disconnect() {
        searchHandler.removeCallbacks(delayedSearch);
        searchQueued = false;
        account.disconnect();
    }

    boolean pending() {
        return account.pending();
    }

    boolean detailOpen() {
        return city != null || wikiDetail != null;
    }

    boolean placeOpen() {
        return place != null || wikiDetail != null && !wikiDetail.isCity();
    }

    boolean back() {
        if (wikiDetail != null) {
            WikiCatalog.Item parent = findWikiItem(wikiParent);
            if (parent == null) {
                dismissDetail();
            } else {
                openOnline(parent, null);
                details.post(() -> details.scrollTo(0, cityScroll));
            }
        } else if (place != null) {
            place = null;
            renderDetail();
            details.post(() -> details.scrollTo(0, cityScroll));
        } else if (city != null) {
            dismissDetail();
        } else if (savedOpen()) {
            leaveSaved();
        } else {
            return false;
        }
        navigationChanged.run();
        if (!detailOpen()) scheduleOnline(800);
        return true;
    }

    void dismissDetail() {
        city = null;
        place = null;
        wikiDetail = null;
        wikiParent = null;
        restoreWikiId = null;
    }

    void save(Bundle state) {
        state.putInt("catalog.tab", selectedTab);
        state.putInt("catalog.category", category);
        state.putStringArrayList("catalog.expanded", new ArrayList<>(expanded));
        state.putString("catalog.wiki", wikiDetail == null ? restoreWikiId : wikiDetail.id);
        state.putString("catalog.wikiParent", wikiParent);
        state.putString("catalog.city", city == null ? null : city.id);
        state.putString("catalog.place", place == null ? null : place.id);
        state.putInt("catalog.cityScroll", cityScroll);
    }

    void restore(Bundle state) {
        selectedTab = state.getInt("catalog.tab") == SAVED ? SAVED : ALL;
        category = state.getInt("catalog.category");
        ArrayList<String> openGroups = state.getStringArrayList("catalog.expanded");
        if (openGroups != null) expanded.addAll(openGroups);
        restoreWikiId = state.getString("catalog.wiki");
        wikiParent = state.getString("catalog.wikiParent");
        city = data.city(state.getString("catalog.city"));
        cityScroll = state.getInt("catalog.cityScroll");
        if (city != null) {
            for (TravelCatalog.Place item : city.places) {
                if (item.id.equals(state.getString("catalog.place"))) place = item;
            }
            renderDetail();
        }
        renderList();
    }

    private void accountChanged() {
        restoreFavorites(false);
        pruneGuides();
        renderList();
        if (detailOpen()) {
            renderFavorite();
            maybeSaveGuide();
        }
    }

    boolean savedOpen() { return selectedTab == SAVED; }

    void openSaved() {
        selectedTab = SAVED;
        dismissDetail();
        hideSearchKeyboard();
        restoreFavorites(false);
        renderList();
        navigationChanged.run();
    }

    void leaveSaved() {
        if (!savedOpen()) return;
        selectedTab = ALL;
        renderList();
    }

    private void renderList() {
        LinearLayout categories = activity.findViewById(R.id.guide_categories);
        for (int i = 0; i < categories.getChildCount(); i++) categories.getChildAt(i).setSelected(category == i);
        visible(R.id.guide_search_area, !savedOpen());
        visible(R.id.catalog_photo_credits, !savedOpen());
        LinearLayout results = activity.findViewById(R.id.catalog_results);
        results.removeAllViews();
        TextView info = activity.findViewById(R.id.catalog_status);
        TextView action = activity.findViewById(R.id.catalog_action);
        action.setVisibility(View.GONE);
        visible(R.id.catalog_loading, false);
        status(info, 0);
        if (savedOpen()) {
            visible(R.id.wiki_catalog_loading, false);
            visible(R.id.wiki_catalog_status, false);
            visible(R.id.wiki_catalog_retry, false);
            ((LinearLayout) activity.findViewById(R.id.wiki_results)).removeAllViews();
            renderGroups(results, info, action);
            return;
        }
        boolean online = renderOnlineList();
        String query = query();
        List<TravelCatalog.City> matches = new ArrayList<>();
        for (TravelCatalog.City item : data.cities) {
            if (!cityCategory(item.id)) continue;
            if (TravelCatalog.contains(query, activity.getString(item.title), activity.getString(item.region))) matches.add(item);
        }
        android.content.res.Configuration config = activity.getResources().getConfiguration();
        boolean normal = query.isEmpty() && category == 0;
        LinearLayout row = null;
        for (int i = 0; i < matches.size(); i++) {
            TravelCatalog.City item = matches.get(i);
            if (i == 1 && normal && config.screenWidthDp >= 360 && config.fontScale <= 1.2f) {
                row = new LinearLayout(activity);
                results.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            addCard(row != null && (i == 1 || i == 2) ? row : results, item.photo, activity.getString(item.title),
                    activity.getString(item.region), activity.getString(item.summary), i == 0 && normal, () -> open(item, null));
        }
        boolean foundPlace = false;
        if (!query.isEmpty()) for (TravelCatalog.City parent : data.cities) {
            if (!cityCategory(parent.id)) continue;
            for (TravelCatalog.Place item : parent.places) {
                if (!TravelCatalog.contains(query, item.title, item.address)) continue;
                if (!foundPlace) heading(results, R.string.catalog_results_places);
                foundPlace = true;
                addCard(results, item.photo, item.title, activity.getString(parent.title), item.summary, false, () -> open(parent, item));
            }
        }
        if (matches.isEmpty() && !online && !foundPlace) status(info, R.string.catalog_no_results);
        if (dataError && info.getVisibility() != View.VISIBLE) status(info, R.string.catalog_data_error);
    }

    private boolean cityCategory(String id) {
        switch (category) {
            case 1: case 4: return id.equals("sochi");
            case 2: return id.equals("kazan") || id.equals("nizhny_novgorod") || id.equals("kislovodsk");
            case 3: return id.equals("sochi") || id.equals("kislovodsk");
            case 5: return id.equals("kislovodsk");
            default: return true;
        }
    }

    private Set<String> savedCities() {
        Set<String> result = new HashSet<>();
        for (String id : account.favorites) {
            if (data.city(id) != null || id.startsWith("wiki_c_")) result.add(id);
            else result.add(parentId(id));
        }
        result.remove(null);
        return result;
    }

    private String parentId(String id) {
        if (account.parents.containsKey(id)) return account.parents.get(id);
        for (TravelCatalog.City parent : data.cities) {
            for (TravelCatalog.Place item : parent.places) if (id.equals(item.id)) return parent.id;
        }
        WikiCatalog.Item item = wikiItems.get(id);
        return item == null || item.parentId.isEmpty() ? null : item.parentId;
    }

    private String cityTitle(String id) {
        TravelCatalog.City bundled = data.city(id);
        if (bundled != null) return activity.getString(bundled.title);
        WikiCatalog.Item item = findWikiItem(id);
        if (item != null) return item.title;
        for (Map.Entry<String, String> parent : account.parents.entrySet()) {
            if (id.equals(parent.getValue()) && account.parentTitles.containsKey(parent.getKey()))
                return account.parentTitles.get(parent.getKey());
        }
        return account.titles.getOrDefault(id, "Сохранённый город");
    }

    private void renderGroups(LinearLayout results, TextView info, TextView action) {
        if (!account.signedIn()) {
            status(info, R.string.catalog_favorite_guest);
            action(action, R.string.auth_login, login);
            return;
        }
        if (!account.ready && !account.favoriteError) visible(R.id.catalog_loading, true);
        else if (account.favoriteError) action(action, R.string.profile_retry, this::retry);
        status(info, favoriteMessage());
        if (restoringFavorites) visible(R.id.catalog_loading, true);
        if (account.ready && account.favorites.isEmpty() && info.getVisibility() != View.VISIBLE)
            status(info, R.string.catalog_favorite_empty);
        Map<String, List<String>> groups = new java.util.TreeMap<>(
                java.util.Comparator.comparing(this::cityTitle).thenComparing(java.util.Comparator.naturalOrder()));
        for (String id : savedCities()) groups.put(id, new ArrayList<>());
        List<String> orphan = new ArrayList<>();
        for (String id : account.favorites) {
            if (data.city(id) != null || id.startsWith("wiki_c_")) continue;
            String parent = parentId(id);
            if (parent == null) orphan.add(id);
            else groups.computeIfAbsent(parent, key -> new ArrayList<>()).add(id);
        }
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            String id = entry.getKey();
            LinearLayout panel = TripUi.panel(results);
            String title = cityTitle(id);
            boolean open = expanded.contains(id);
            LinearLayout header = TripUi.row(panel);
            TravelCatalog.City city = data.city(id);
            if (city != null && city.photo != 0 && activity.getResources().getConfiguration().fontScale <= 1.3f) {
                ImageView thumb = new ImageView(activity);
                thumb.setImageResource(city.photo);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackgroundResource(R.drawable.travel_card);
                thumb.setClipToOutline(true);
                thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                int size = TripUi.size(activity, R.dimen.travel_touch_target);
                LinearLayout.LayoutParams image = new LinearLayout.LayoutParams(size, size);
                image.setMarginEnd(TripUi.size(activity, R.dimen.space_8));
                header.addView(thumb, image);
            }
            TextView expand = TripUi.action(header, title + (open ? "  ▴" : "  ▾"), R.layout.item_travel_row, () -> {
                if (!expanded.add(id)) expanded.remove(id);
                renderList();
            });
            TripUi.weight(expand);
            String label = account.favorites.contains(id) ? "Город сохранён отдельно" : "Добавлен вместе с местами";
            OfflineGuides.Guide guide = guides.get(id);
            if (guide != null && guide.complete || data.city(id) != null) label += " · Доступен офлайн";
            TripUi.text(panel, label, R.style.TextAppearance_TravelApp_Meta);
            if (!open) continue;
            TripUi.gap(panel, R.dimen.space_8);
            WikiCatalog.Item remote = findWikiItem(id);
            if (city != null || remote != null) TripUi.action(panel, "Открыть путеводитель", R.layout.item_travel_tonal, () -> {
                if (city != null) open(city, null);
                else openOnline(remote, null);
            });
            else if (WikiCatalog.isWikiId(id)) TripUi.button(panel, "Загрузить карточку", false, () -> restoreFavorites(true));
            for (String place : entry.getValue()) savedPlace(panel, place);
            if (account.favorites.contains(id)) TripUi.button(panel, "Убрать отметку с города", false, () ->
                    TripUi.confirm(activity, "Убрать город из избранного? Сохранённые места останутся.", "Убрать",
                            () -> account.remove(id)));
        }
        if (!orphan.isEmpty()) {
            LinearLayout panel = TripUi.panel(results);
            TripUi.text(panel, "Места без города", R.style.TextAppearance_TravelApp_Section);
            for (String id : orphan) savedPlace(panel, id);
        }
    }

    private void savedPlace(LinearLayout group, String id) {
        for (TravelCatalog.City city : data.cities) for (TravelCatalog.Place place : city.places) {
            if (!id.equals(place.id)) continue;
            TripUi.gap(group, R.dimen.space_6);
            TripUi.action(group, place.title, R.layout.item_travel_row, () -> open(city, place));
            return;
        }
        WikiCatalog.Item item = findWikiItem(id);
        TripUi.gap(group, R.dimen.space_6);
        TripUi.action(group, item == null ? account.titles.getOrDefault(id, "Карточка недоступна") : item.title,
                R.layout.item_travel_row, () -> {
                    if (item != null) openOnline(item, parentId(id));
                    else removeUnavailableFavorite(id);
                });
    }

    private void open(TravelCatalog.City city, TravelCatalog.Place place) {
        hideSearchKeyboard();
        if (this.city == city && this.place == null && place != null) {
            cityScroll = details.getScrollY();
        } else {
            cityScroll = 0;
        }
        wikiDetail = null;
        wikiParent = null;
        this.city = city;
        this.place = place;
        renderDetail();
        navigationChanged.run();
        details.scrollTo(0, 0);
    }

    private void renderDetail() {
        clearOnlineDetails();
        ImageView photo = activity.findViewById(R.id.destination_photo);
        photo.setTag(null);
        int image = place == null ? city.photo : place.photo;
        photo.setVisibility(image == 0 ? View.GONE : View.VISIBLE);
        photo.setImageResource(image);
        text(R.id.destination_title, place == null ? activity.getString(city.title) : place.title);
        text(R.id.destination_region, place == null ? activity.getString(city.region) : place.address);
        visible(R.id.destination_region, place == null || !place.address.isEmpty());
        text(R.id.destination_summary, place == null ? activity.getString(city.summary) : place.summary);
        LinearLayout places = activity.findViewById(R.id.destination_places);
        places.removeAllViews();
        activity.findViewById(R.id.place_actions).setVisibility(View.VISIBLE);
        activity.findViewById(R.id.place_map).setVisibility(View.VISIBLE);
        ((TextView) activity.findViewById(R.id.place_website)).setText(R.string.place_details);
        if (place == null) {
            com.google.firebase.firestore.GeoPoint point = TripData.cityPoint(city.id);
            visible(R.id.place_map, point != null);
            activity.findViewById(R.id.place_map).setOnClickListener(v -> {
                if (point != null) openMap(point.getLatitude(), point.getLongitude());
            });
            ((TextView) activity.findViewById(R.id.place_website)).setText("В интернете");
            activity.findViewById(R.id.place_website).setOnClickListener(v -> openLink(
                    Uri.parse("https://ru.wikipedia.org/wiki/").buildUpon().appendPath(activity.getString(city.title)).build()));
            if (!city.places.isEmpty()) heading(places, R.string.catalog_places_title);
            for (TravelCatalog.Place item : city.places) {
                addCard(places, item.photo, item.title, item.address, item.summary, false, () -> open(city, item));
            }
        } else {
            TravelCatalog.Place item = place;
            activity.findViewById(R.id.place_map).setOnClickListener(v -> openMap(item.lat, item.lon));
            activity.findViewById(R.id.place_website).setOnClickListener(v ->
                    TripUi.alert(activity).setTitle(R.string.place_details)
                            .setItems(new String[]{activity.getString(R.string.place_copy),
                                            activity.getString(R.string.place_website)},
                                    (dialog, index) -> {
                                        if (index == 0) copyAddress(item.title, item.address);
                                        else openLink(Uri.parse(item.website));
                                    }).show());
        }
        renderFavorite();
    }

    private void toggleDetailFavorite() {
        String id = favoriteId();
        if (id == null) return;
        if (!account.signedIn()) {
            TripUi.alert(activity).setMessage(R.string.catalog_favorite_guest)
                    .setNegativeButton(R.string.journal_cancel, null)
                    .setPositiveButton(R.string.auth_login, (d, w) -> login.run()).show();
        } else if (account.favorites.contains(id)) {
            TripUi.confirm(activity, placeOpen() ? "Убрать место из избранного?"
                    : "Убрать отметку с города? Сохранённые места останутся.", "Убрать", () -> account.remove(id));
        } else if (!placeOpen()) {
            account.add(id, cityTitle(id), null, null);
            if (wikiDetail != null) saveGuide(id);
        } else if (place != null && city != null) {
            account.add(id, place.title, city.id, activity.getString(city.title));
        } else if (wikiDetail != null) {
            String parent = wikiParent != null ? wikiParent : parentId(id);
            if (parent == null) {
                selectFavoriteCity(wikiDetail);
            } else {
                account.add(id, wikiDetail.title, parent, cityTitle(parent));
                if (parent.startsWith("wiki_c_") && guides.get(parent) == null) saveGuide(parent);
            }
        }
    }

    private void selectFavoriteCity(WikiCatalog.Item item) {
        LinearLayout form = TripUi.form(activity);
        EditText name = TripUi.field(form, "Город", "", android.text.InputType.TYPE_CLASS_TEXT, 100);
        LinearLayout matches = TripUi.column(activity);
        form.addView(matches);
        JournalPicker picker = new JournalPicker(name, matches, false, accountUid);
        TripUi.dialog(activity, "Город для избранного места", form, () -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Укажите город"); return false; }
            TripData.Selection selected = picker.selected();
            String parent = selected == null ? "manual_" + java.util.UUID.nameUUIDFromBytes(
                    searchKey(title).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "") : selected.id;
            account.add(item.id, item.title, parent, title);
            if (parent.startsWith("wiki_c_") && guides.get(parent) == null) saveGuide(parent);
            return true;
        });
    }

    private void renderFavorite() {
        TextView button = activity.findViewById(R.id.destination_save);
        String favorite = favoriteId();
        button.setVisibility(favorite == null ? View.GONE : View.VISIBLE);
        button.setText(account.favorites.contains(favorite) ? R.string.catalog_favorite_remove : R.string.catalog_favorite_add);
        boolean marked = account.favorites.contains(favorite);
        button.setSelected(marked);
        if (button instanceof com.google.android.material.button.MaterialButton) {
            ((com.google.android.material.button.MaterialButton) button).setIconResource(
                    marked ? R.drawable.ic_favorite_filled : R.drawable.ic_favorite_outline);
        }
        if (!marked && favorite != null && !placeOpen() && savedCities().contains(favorite)) button.setText("Сохранить город отдельно");
        button.setEnabled(!account.signedIn() || account.ready);
        TextView info = activity.findViewById(R.id.destination_status);
        status(info, favorite == null ? 0 : wikiDetail == null && dataError ? R.string.catalog_data_error : favoriteMessage());
        int offline = 0;
        boolean saved = favorite != null && (account.favorites.contains(favorite) || savedCities().contains(favorite));
        if (saved && wikiDetail == null && place == null && !dataError) offline = R.string.guide_available;
        if (favorite != null && wikiDetail != null && wikiDetail.isCity()
                && (saved || savingGuides.contains(favorite))) {
            OfflineGuides.Guide guide = guides.get(favorite);
            if (guide != null && guide.complete) offline = R.string.guide_available;
            else if (savingGuides.contains(favorite)) offline = R.string.guide_saving;
            else if (guide != null) offline = R.string.guide_partial;
            else if (failedGuides.contains(favorite)) offline = R.string.guide_failed;
        }
        status(activity.findViewById(R.id.destination_offline_status), offline);
        visible(R.id.destination_offline_retry, saved && (offline == R.string.guide_partial || offline == R.string.guide_failed));
    }

    private int favoriteMessage() {
        if (account.favoriteWriteError) return R.string.catalog_favorite_write_error;
        if (account.favoriteError) return R.string.catalog_favorite_error;
        if (account.pending()) return R.string.catalog_pending;
        if (account.cached) return account.favorites.isEmpty() ? R.string.catalog_uncached : R.string.catalog_cached;
        if (account.signedIn() && !account.ready) return R.string.auth_loading;
        return 0;
    }

    private void retry() {
        account.disconnect();
        connect(com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser());
    }

    private View addCard(LinearLayout list, int image, String title, String subtitle, String summary,
            boolean hero, Runnable open) {
        View card = activity.getLayoutInflater().inflate(R.layout.item_destination, list, false);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) card.getLayoutParams();
        params.bottomMargin = size(R.dimen.space_16);
        if (list.getOrientation() == LinearLayout.HORIZONTAL) {
            params.width = 0;
            params.weight = 1;
            if (list.getChildCount() != 0) params.setMarginStart(size(R.dimen.space_10));
        }
        list.addView(card, params);
        ImageView photo = card.findViewById(R.id.card_photo);
        photo.setVisibility(image == 0 ? View.GONE : View.VISIBLE);
        photo.setImageResource(image);
        TextView heading = card.findViewById(R.id.card_title);
        if (hero) {
            photo.getLayoutParams().height = size(R.dimen.travel_photo_hero);
            heading.setTextAppearance(R.style.TextAppearance_TravelApp_DetailTitle);
        }
        heading.setText(title);
        TextView region = card.findViewById(R.id.card_region);
        region.setText(subtitle);
        region.setVisibility(subtitle.isEmpty() ? View.GONE : View.VISIBLE);
        TextView copy = card.findViewById(R.id.card_summary);
        copy.setText(summary);
        copy.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        ViewCompat.setScreenReaderFocusable(card, true);
        card.setOnClickListener(v -> open.run());
        return card;
    }

    private void heading(LinearLayout container, int id) {
        TextView heading = new TextView(activity);
        heading.setTextAppearance(R.style.TextAppearance_TravelApp_Section);
        heading.setText(id);
        heading.setPadding(0, size(R.dimen.space_8), 0, size(R.dimen.space_12));
        ViewCompat.setAccessibilityHeading(heading, true);
        container.addView(heading);
    }

    private void showCredits() {
        LinearLayout content = dialogContent();
        TextView credits = new TextView(activity);
        credits.setTextAppearance(R.style.TextAppearance_TravelApp_Body);
        try (java.util.Scanner reader = new java.util.Scanner(
                activity.getResources().openRawResource(R.raw.travel_photo_credits), "UTF-8")) {
            reader.useDelimiter("\\A");
            credits.setText(reader.hasNext() ? reader.next() : "");
        }
        android.text.util.Linkify.addLinks(credits, android.text.util.Linkify.WEB_URLS);
        content.addView(credits);
        TripUi.alert(activity).setTitle(R.string.catalog_photo_credits)
                .setView(scroll(content)).setPositiveButton(android.R.string.ok, null).show();
    }

    private LinearLayout dialogContent() {
        LinearLayout body = new LinearLayout(activity);
        body.setPadding(size(R.dimen.space_24), size(R.dimen.space_12), size(R.dimen.space_24), 0);
        body.setOrientation(LinearLayout.VERTICAL);
        return body;
    }

    private ScrollView scroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        return scroll;
    }

    private void action(TextView view, int title, Runnable run) {
        view.setText(title);
        view.setVisibility(View.VISIBLE);
        view.setOnClickListener(v -> run.run());
    }

    private void status(TextView view, int message) {
        view.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) view.setText(message);
    }

    private int size(int res) { return activity.getResources().getDimensionPixelSize(res); }
    private void text(int id, String value) { ((TextView) activity.findViewById(id)).setText(value); }

    private String query() { return search.getText().toString().trim(); }

    private boolean onlineSearchAvailable() { return !savedOpen() && category == 0 && query().length() >= 2; }

    private boolean hasLocalCity(String query) {
        for (TravelCatalog.City item : data.cities) {
            if (activity.getString(item.title).equalsIgnoreCase(query)) return true;
        }
        return false;
    }

    private String favoriteId() {
        return wikiDetail != null ? wikiDetail.id : place != null ? place.id : city != null ? city.id : null;
    }

    private boolean renderOnlineList() {
        LinearLayout results = activity.findViewById(R.id.wiki_results);
        results.removeAllViews();
        TextView message = activity.findViewById(R.id.wiki_catalog_status);
        TextView button = activity.findViewById(R.id.wiki_catalog_retry);
        status(message, 0);
        button.setVisibility(View.GONE);
        button.setEnabled(true);
        visible(R.id.wiki_catalog_loading, false);
        if (!onlineSearchAvailable()) return false;
        String query = query();
        String key = searchKey(query);
        Set<String> cachedResult = recentSearches.get(key);
        boolean current = key.equals(searchedOnline);
        if (searchQueued || current && wikiSearching) {
            status(message, R.string.wiki_searching);
            visible(R.id.wiki_catalog_loading, true);
        } else if (current && wikiSearchFailed) {
            status(message, R.string.wiki_search_error);
            action(button, R.string.profile_retry, () -> searchOnline(true));
        }
        int shown = 0;
        List<WikiCatalog.Item> ordered = new ArrayList<>();
        if (cachedResult != null || current) {
            for (String id : cachedResult == null ? onlineResults : cachedResult) {
                WikiCatalog.Item item = wikiItems.get(id);
                if (item != null) ordered.add(item);
            }
        }
        Map<String, WikiCatalog.Item> available = new LinkedHashMap<>(wikiItems);
        if (account.signedIn()) {
            for (OfflineGuides.Guide guide : guides.values()) {
                for (WikiCatalog.Item item : guide.items) available.put(item.id, item);
            }
        }
        for (WikiCatalog.Item item : available.values()) {
            if (TravelCatalog.contains(query, item.title) && ordered.stream().noneMatch(entry -> entry.id.equals(item.id))) {
                ordered.add(item);
            }
        }
        for (WikiCatalog.Item item : ordered) {
            if (category != 0 || hasLocalMatch(item.title) || shown >= 10) continue;
            if (shown++ == 0) heading(results, R.string.wiki_cities);
            addWikiCard(results, item, null);
        }
        if (cachedResult != null && shown == 0 && !hasLocalMatch(query) && category == 0) status(message, R.string.wiki_no_results);
        return category == 0 && (shown > 0 || !hasLocalMatch(query));
    }

    private String searchKey(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " ");
    }

    private boolean hasLocalMatch(String query) {
        if (hasLocalCity(query)) return true;
        String key = searchKey(query);
        for (TravelCatalog.City item : data.cities) {
            for (TravelCatalog.Place attraction : item.places) {
                if (key.equals(searchKey(attraction.title))) return true;
            }
        }
        return false;
    }

    private void scheduleOnline(long delay) {
        searchHandler.removeCallbacks(delayedSearch);
        String key = searchKey(query());
        searchQueued = onlineSearchAvailable() && !hasLocalMatch(query())
                && recentSearches.get(key) == null && !(key.equals(searchedOnline) && (wikiSearching || wikiSearchFailed));
        if (searchQueued) searchHandler.postDelayed(delayedSearch, delay);
    }

    private void searchOnline(boolean retry) {
        searchQueued = false;
        if (!onlineSearchAvailable() || !search.isShown() || detailOpen()) return;
        if (wikiSearching) return; // the current request will schedule the newer query on completion
        String request = query();
        String key = searchKey(request);
        if (!retry && (recentSearches.get(key) != null || hasLocalMatch(request))) return;
        long remaining = nextSearchAt - SystemClock.elapsedRealtime();
        if (remaining > 0) {
            if (retry) wikiSearchFailed = false;
            scheduleOnline(remaining);
            return;
        }
        searchedOnline = key;
        wikiSearching = true;
        wikiSearchFailed = false;
        onlineResults = Collections.emptySet();
        nextSearchAt = SystemClock.elapsedRealtime() + 1800;
        renderList();
        Set<String> found = new java.util.LinkedHashSet<>();
        wiki.request(source -> {
            for (WikiCatalog.Item item : source.search(request)) found.add(item.id);
        }, (cache, failed) -> {
            if (!updateWikiCache(cache)) return;
            onlineResults = found;
            wikiSearchFailed = failed;
            wikiSearching = false;
            if (!failed) recentSearches.put(key, found);
            if (!key.equals(searchKey(query()))) scheduleOnline(800);
            renderList();
        });
    }

    private void restoreFavorites(boolean retry) {
        if (restoringFavorites || !account.ready || selectedTab != SAVED && !retry) return;
        Set<String> missing = new HashSet<>();
        Set<String> desired = savedCities();
        desired.addAll(account.favorites);
        for (String id : desired) {
            if (WikiCatalog.isWikiId(id) && findWikiItem(id) == null
                    && (retry || !attemptedFavorites.contains(id))) missing.add(id);
        }
        if (missing.isEmpty()) return;
        attemptedFavorites.addAll(missing);
        restoringFavorites = true;
        int session = accountGeneration;
        wiki.request(source -> source.restoreFavorites(missing), (cache, failed) -> {
            if (!updateWikiCache(cache)) return;
            if (session == accountGeneration) restoringFavorites = false;
            renderList();
        });
        if (retry) renderList();
    }

    private boolean updateWikiCache(List<WikiCatalog.Item> entries) {
        if (activity.isDestroyed()) return false;
        wikiItems.clear();
        for (WikiCatalog.Item item : entries) wikiItems.put(item.id, item);
        return true;
    }

    private void restoreWikiDetails() {
        if (restoreWikiId == null) return;
        WikiCatalog.Item item = findWikiItem(restoreWikiId);
        if (item != null) openOnline(item, wikiParent);
    }

    private void addWikiCard(LinearLayout list, WikiCatalog.Item item, String parent) {
        String context = item.isCity() ? item.region : item.address;
        View tile = addCard(list, 0, item.title, context, shortSummary(item.summary, 135), false, () -> openOnline(item, parent));
        wiki.bindPhoto(tile.findViewById(R.id.card_photo), item);
    }

    private void openOnline(WikiCatalog.Item item, String parent) {
        hideSearchKeyboard();
        city = null;
        place = null;
        restoreWikiId = null;
        if (parent != null && wikiDetail != null && parent.equals(wikiDetail.id)) cityScroll = details.getScrollY();
        wikiDetail = item;
        wikiParent = parent;
        renderOnlineDetail();
        navigationChanged.run();
        details.scrollTo(0, 0);
        maybeSaveGuide();
        OfflineGuides.Guide saved = guides.get(item.id);
        if (item.isCity() && (saved == null || !saved.complete)
                && !failedNearby.contains(item.id) && !savingGuides.contains(item.id)) loadNearby(item);
    }

    private void loadNearby(WikiCatalog.Item item) {
        if (!item.hasCoordinates() || !loadingNearby.add(item.id)) return;
        failedNearby.remove(item.id);
        renderOnlineDetail();
        wiki.request(source -> source.loadNearby(item), (cache, failed) -> {
            if (!updateWikiCache(cache)) return;
            loadingNearby.remove(item.id);
            if (failed) failedNearby.add(item.id);
            if (wikiDetail != null && item.id.equals(wikiDetail.id)) {
                WikiCatalog.Item updated = findWikiItem(item.id);
                if (updated != null) wikiDetail = updated;
                renderOnlineDetail();
            }
        });
    }

    private void renderOnlineDetail() {
        WikiCatalog.Item item = wikiDetail;
        if (item == null) return;
        clearOnlineDetails();
        wiki.bindPhoto(activity.findViewById(R.id.destination_photo), item);
        text(R.id.destination_title, item.title);
        text(R.id.destination_region, item.isCity() ? item.region
                : item.address.isEmpty() ? activity.getString(R.string.wiki_no_address) : item.address);
        visible(R.id.destination_region, !item.isCity() || !item.region.isEmpty());
        text(R.id.destination_summary, item.summary.isEmpty()
                ? activity.getString(R.string.wiki_summary_empty) : shortSummary(item.summary, 225));
        visible(R.id.place_actions, true);
        visible(R.id.place_map, item.hasCoordinates());
        activity.findViewById(R.id.place_map).setOnClickListener(v -> openMap(item.lat, item.lon));
        TextView source = activity.findViewById(R.id.place_website);
        source.setText(item.isCity() ? R.string.wiki_open_article : R.string.place_details);
                source.setOnClickListener(v -> {
            if (item.isCity()) openLink(Uri.parse(item.article()));
            else showWikiSources(item);
        });
        visible(R.id.destination_sources, true);
        activity.findViewById(R.id.destination_sources).setOnClickListener(v -> showWikiSources(item));
        LinearLayout places = activity.findViewById(R.id.destination_places);
        places.removeAllViews();
        if (item.isCity()) {
            int shown = 0;
            for (String id : item.nearbyIds) {
                WikiCatalog.Item attraction = findWikiItem(id);
                if (attraction == null) continue;
                if (shown++ == 0) heading(places, R.string.catalog_places_title);
                addWikiCard(places, attraction, item.id);
            }
            boolean loading = loadingNearby.contains(item.id);
            boolean failed = failedNearby.contains(item.id);
            visible(R.id.wiki_detail_loading, loading && shown == 0);
            visible(R.id.wiki_retry_places, failed);
            status(activity.findViewById(R.id.wiki_detail_status), failed ? R.string.wiki_places_failed
                    : loading && shown == 0 ? R.string.wiki_loading_places : shown == 0 ? R.string.wiki_places_empty : 0);
        }
        String credit = item.summary.isEmpty() ? "" : activity.getString(R.string.wiki_short_credit);
        if (!item.photoUrl.isEmpty()) {
            String image = activity.getString(R.string.wiki_image_credit, item.photoAuthor.isEmpty()
                    ? activity.getString(R.string.wiki_commons) : item.photoAuthor, item.photoLicense);
            credit = credit.isEmpty() ? image : activity.getString(R.string.wiki_combined_credit, credit, image);
        }
        text(R.id.wiki_credit, credit);
        visible(R.id.wiki_credit, !credit.isEmpty());
        renderFavorite();
    }

    private void clearOnlineDetails() {
        for (int id : new int[]{R.id.destination_sources, R.id.wiki_detail_loading, R.id.wiki_detail_status,
                R.id.wiki_retry_places, R.id.wiki_credit}) {
            visible(id, false);
        }
    }

    static String shortSummary(String input, int limit) {
        String text = input.trim().replaceAll("\\s+", " ");
        if (text.length() <= limit) return text;
        java.text.BreakIterator sentences = java.text.BreakIterator.getSentenceInstance(new Locale("ru"));
        sentences.setText(text);
        int sentence = sentences.preceding(limit + 1);
        if (sentence >= limit / 3) return text.substring(0, sentence).trim();
        int word = text.lastIndexOf(' ', limit - 1);
        return text.substring(0, word > 0 ? word : limit - 1).trim() + "…";
    }

    private WikiCatalog.Item findWikiItem(String id) {
        WikiCatalog.Item cached = wikiItems.get(id);
        if (id == null || !account.signedIn()) return cached;
        for (Map.Entry<String, OfflineGuides.Guide> entry : guides.entrySet()) {
            if (account.ready && !savedCities().contains(entry.getKey())) continue;
            for (WikiCatalog.Item item : entry.getValue().items) {
                if (id.equals(item.id) && (entry.getValue().complete || cached == null
                        || item.savedPhoto != null && item.photoUrl.equals(cached.photoUrl))) return item;
            }
        }
        return cached;
    }

    private void maybeSaveGuide() {
        if (!guidesReady || wikiDetail == null || !wikiDetail.isCity() || !savedCities().contains(wikiDetail.id)
                || guides.containsKey(wikiDetail.id) || attemptedGuides.contains(wikiDetail.id)) return;
        saveGuide(wikiDetail.id);
    }

    private void saveGuide(String id) {
        if (accountUid == null || !savingGuides.add(id)) return;
        attemptedGuides.add(id);
        failedGuides.remove(id);
        renderFavorite();
        int session = accountGeneration;
        wiki.updateGuides(accountUid, id, Collections.emptySet(), (saved, failed) -> {
            if (!applyGuides(session, saved)) return;
            savingGuides.remove(id);
            if (failed) failedGuides.add(id);
            pruneGuides();
            renderList();
            if (wikiDetail != null) renderOnlineDetail();
        });
    }

    private boolean applyGuides(int session, Map<String, OfflineGuides.Guide> saved) {
        if (activity.isDestroyed() || session != accountGeneration) return false;
        guides = saved;
        guidesReady = true;
        restoreWikiDetails();
        if (wikiDetail != null) {
            WikiCatalog.Item item = findWikiItem(wikiDetail.id);
            if (item != null) wikiDetail = item;
        }
        return true;
    }

    private void pruneGuides() {
        if (accountUid == null || !account.ready || account.cached || account.pending()) return;
        Set<String> removed = new HashSet<>(guides.keySet());
        removed.removeAll(savedCities());
        removed.removeAll(pruningGuides);
        removed.removeAll(savingGuides);
        if (removed.isEmpty()) return;
        pruningGuides.addAll(removed);
        int session = accountGeneration;
        wiki.updateGuides(accountUid, null, removed, (saved, failed) -> {
            if (!applyGuides(session, saved)) return;
            pruningGuides.removeAll(removed);
            renderList();
        });
    }

    private void removeUnavailableFavorite(String id) {
        TripUi.alert(activity).setMessage(R.string.wiki_saved_missing)
                .setNegativeButton(R.string.journal_cancel, null)
                .setPositiveButton(R.string.catalog_favorite_remove, (d, w) -> {
                    if (account.signedIn() && account.favorites.contains(id)) account.remove(id);
                }).show();
    }

    private void showWikiSources(WikiCatalog.Item item) {
        List<String> labels = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        if (!item.address.isEmpty()) {
            labels.add(activity.getString(R.string.place_copy));
            urls.add("");
        }
        labels.add(activity.getString(R.string.wiki_open_article));
        urls.add(item.article());
        labels.add(activity.getString(R.string.wiki_text_license));
        urls.add("https://creativecommons.org/licenses/by-sa/4.0/");
        if (!item.photoPage.isEmpty()) {
            labels.add(activity.getString(R.string.wiki_image_source));
            urls.add(item.photoPage);
        }
        if (item.licenseUrl.startsWith("https://creativecommons.org/")
                || item.licenseUrl.startsWith("http://creativecommons.org/")) {
            labels.add(activity.getString(R.string.wiki_image_license));
            urls.add(item.licenseUrl);
        }
        TripUi.alert(activity).setTitle(R.string.place_details)
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    String target = urls.get(index);
                    if (target.isEmpty()) copyAddress(item.title, item.address);
                    else openLink(Uri.parse(target));
                }).show();
    }

    private void copyAddress(String title, String address) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(title, address));
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(activity, R.string.place_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void openMap(double lat, double lon) {
        String point = lon + "," + lat;
        openLink(Uri.parse("https://yandex.ru/maps/").buildUpon().appendQueryParameter("ll", point)
                .appendQueryParameter("pt", point).appendQueryParameter("z", "17").build());
    }

    private void visible(int id, boolean show) {
        activity.findViewById(id).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void hideSearchKeyboard() {
        WindowCompat.getInsetsController(activity.getWindow(), search).hide(WindowInsetsCompat.Type.ime());
        search.clearFocus();
    }

    private void openLink(Uri uri) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException exception) {
            Toast.makeText(activity, R.string.place_link_error, Toast.LENGTH_SHORT).show();
        }
    }
}
