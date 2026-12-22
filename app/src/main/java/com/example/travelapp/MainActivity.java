package com.example.travelapp;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.google.android.gms.tasks.Task;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Source;

public class MainActivity extends AppCompatActivity {
    private static final String STATE_TAB = "travel.tab";

    private final OnBackPressedCallback localBack = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            navigateBack();
        }
    };

    private Tab activeTab = Tab.EXPLORE;
    private CatalogScreen catalog;
    private boolean checkingSignOut;
    private View appBar;
    private View bottomBar;
    private View navigateUp;
    private TextView appBarTitle;
    private FirebaseAuth auth;
    private TripsHome trips;
    private int profileRequest;
    private boolean showEmail;
    private String emailOwner;
    private boolean started;
    private static Task<Void> cacheCleanup;
    private final FirebaseAuth.AuthStateListener authState = ignored -> {
        FirebaseUser current = isSigningOut() ? null : auth.getCurrentUser();
        catalog.connect(current);
        TripNotifications.watch(this, current == null ? null : current.getUid());
        if (activeTab == Tab.TRIPS) trips.connect(current);
        renderProfile();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_main);
        boolean compact = TripUi.compact(this);
        if (compact || getResources().getConfiguration().fontScale > 1.5f) {
            ((android.widget.LinearLayout) findViewById(R.id.place_actions))
                    .setOrientation(android.widget.LinearLayout.VERTICAL);
        }
        if (compact) {
            android.widget.LinearLayout book = findViewById(R.id.profile_book);
            book.setOrientation(android.widget.LinearLayout.VERTICAL);
            View words = findViewById(R.id.profile_book_words);
            android.widget.LinearLayout.LayoutParams layout =
                    (android.widget.LinearLayout.LayoutParams) words.getLayoutParams();
            layout.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            layout.weight = 0;
            layout.setMarginStart(0);
            layout.topMargin = getResources().getDimensionPixelSize(R.dimen.space_12);
            words.setLayoutParams(layout);
        }
        TravelInsets.apply(getWindow(), findViewById(R.id.main), false);
        auth = FirebaseAuth.getInstance();
        trips = new TripsHome(this, () -> openAccount(null));

        appBar = findViewById(R.id.app_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        navigateUp = findViewById(R.id.navigate_up);
        appBarTitle = findViewById(R.id.app_bar_title);
        catalog = new CatalogScreen(this, this::renderNavigation, () -> openAccount(null));

        for (Tab tab : Tab.values()) {
            View button = findViewById(tab.navigationId);
            ((ImageView) button.findViewById(R.id.nav_icon)).setImageResource(tab.icon);
            ((TextView) button.findViewById(R.id.nav_label)).setText(tab.label);
            button.setContentDescription(getString(tab.label));
            ViewCompat.setAccessibilityDelegate(button, new AccessibilityDelegateCompat() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.Button");
                }
            });
            button.setOnClickListener(v -> showTab(tab));
        }
        findViewById(R.id.open_explore).setOnClickListener(v -> showTab(Tab.EXPLORE));
        navigateUp.setOnClickListener(v -> navigateBack());
        getOnBackPressedDispatcher().addCallback(this, localBack);

        bindEmptyState(R.id.trips_empty_state, R.drawable.ic_travel_bag,
                R.string.trips_empty, R.string.trips_hint);
        bindEmptyState(R.id.profile_empty_state, R.drawable.ic_travel_person,
                R.string.profile_empty, R.string.profile_hint);
        findViewById(R.id.profile_login).setOnClickListener(v -> openAccount(null));
        findViewById(R.id.profile_register).setOnClickListener(v -> openAccount(AccountActivity.START_REGISTER));
        findViewById(R.id.profile_verify).setOnClickListener(v -> openAccount(AccountActivity.START_CONTINUE));
        findViewById(R.id.profile_setup).setOnClickListener(v -> openAccount(AccountActivity.START_CONTINUE));
        findViewById(R.id.profile_retry).setOnClickListener(v -> renderProfile());
        findViewById(R.id.profile_menu).setOnClickListener(v -> profileMenu());
        findViewById(R.id.profile_favorites).setOnClickListener(v -> catalog.openSaved());
        findViewById(R.id.profile_lookup).setOnClickListener(v -> openPassport("lookup"));
        findViewById(R.id.profile_email_toggle).setOnClickListener(v -> {
            showEmail = !showEmail;
            renderEmail(auth.getCurrentUser());
        });
        findViewById(R.id.profile_passport).setOnClickListener(v -> startActivity(new Intent(this, PassportActivity.class)));
        if (savedInstanceState != null) {
            activeTab = Tab.values()[savedInstanceState.getInt(STATE_TAB, Tab.EXPLORE.ordinal())];
            catalog.restore(savedInstanceState);
        }
        renderNavigation();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        auth.addAuthStateListener(authState);
        if (isSigningOut()) observeCacheCleanup(cacheCleanup);
    }

    @Override
    protected void onStop() {
        started = false;
        profileRequest++;
        auth.removeAuthStateListener(authState);
        catalog.disconnect();
        trips.disconnect();
        super.onStop();
    }

    private void openAccount(String start) {
        if (isSigningOut()) return;
        if (cacheCleanup != null && !cacheCleanup.isSuccessful()) {
            clearAccountCache();
            return;
        }
        Intent intent = new Intent(this, AccountActivity.class);
        if (start != null) {
            intent.putExtra(AccountActivity.EXTRA_START, start);
        }
        startActivity(intent);
    }

    private void renderProfile() {
        int request = ++profileRequest;
        FirebaseUser user = auth.getCurrentUser();
        boolean member = user != null && !isSigningOut();
        profileVisible(R.id.profile_guest, !member);
        profileVisible(R.id.profile_member, member);
        findViewById(R.id.profile_login).setEnabled(!isSigningOut());
        findViewById(R.id.profile_register).setEnabled(!isSigningOut());
        profileVisible(R.id.profile_handle, false);
        profileVisible(R.id.profile_retry, false);
        profileVisible(R.id.profile_setup, false);
        profileVisible(R.id.profile_feedback, false);
        renderEmail(member ? user : null);
        profileVisible(R.id.profile_stats, false);
        if (!member) return;
        profileText(R.id.profile_verification,
                user.isEmailVerified() ? R.string.profile_mail_verified : R.string.profile_mail_unverified);
        profileVisible(R.id.profile_verify, !user.isEmailVerified());
        if (!started || activeTab != Tab.PROFILE) {
            return;
        }
        profileText(R.id.profile_feedback, R.string.profile_wait);
        profileVisible(R.id.profile_feedback, true);
        String uid = user.getUid();
        PassportHistory.read(uid, history -> {
            FirebaseUser current = auth.getCurrentUser();
            if (history == null || request != profileRequest || !started || isDestroyed()
                    || current == null || !uid.equals(current.getUid())) return;
            setProfileCount(R.id.profile_trip_count, history.trips);
            setProfileCount(R.id.profile_city_count, history.cities.size());
            setProfileCount(R.id.profile_place_count, history.places.size());
            profileVisible(R.id.profile_stats, !history.incomplete);
        });
        AccountProfile.document(uid).get(Source.DEFAULT).addOnCompleteListener(result -> {
            FirebaseUser current = auth.getCurrentUser();
            if (request != profileRequest || !started || isDestroyed()
                    || current == null || !uid.equals(current.getUid())) return;
            if (!result.isSuccessful()) {
                showProfileError();
                return;
            }
            DocumentSnapshot snapshot = result.getResult();
            String handle = snapshot.getString("handle");
            if (handle != null) {
                ((TextView) findViewById(R.id.profile_handle)).setText(getString(R.string.profile_handle, handle));
                profileVisible(R.id.profile_handle, true);
                profileVisible(R.id.profile_feedback, false);
            } else if (snapshot.getMetadata().isFromCache()) {
                showProfileError();
            } else {
                profileVisible(R.id.profile_feedback, false);
                profileVisible(R.id.profile_setup, current.isEmailVerified());
            }
        });
    }

    private void setProfileCount(int id, int value) {
        ((TextView) findViewById(id)).setText(java.text.NumberFormat.getIntegerInstance().format(value));
    }

    private void renderEmail(FirebaseUser user) {
        String uid = user == null ? null : user.getUid();
        if (!java.util.Objects.equals(uid, emailOwner)) showEmail = false;
        emailOwner = uid;
        ((TextView) findViewById(R.id.profile_email)).setText(showEmail && user != null ? user.getEmail() : "");
        profileVisible(R.id.profile_email, showEmail && user != null);
        profileText(R.id.profile_email_toggle, showEmail ? R.string.profile_hide_email : R.string.profile_show_email);
    }

    private void openPassport(String option) {
        startActivity(new Intent(this, PassportActivity.class).putExtra(option, true));
    }

    private void profileMenu() {
        FirebaseUser current = auth.getCurrentUser();
        if (current == null || isSigningOut()) return;
        String[] options = {"Публичность паспорта", "Уведомления", "Управление аккаунтом", "Выйти"};
        TripUi.alert(this).setTitle(R.string.profile_settings).setItems(options, (dialog, index) -> {
            switch (index) {
                case 0: openPassport("publicity"); break;
                case 1: TripNotifications.show(this, current.getUid()); break;
                case 2: manageAccount(current); break;
                case 3: confirmSignOut(); break;
                default: break;
            }
        }).show();
    }

    private void manageAccount(FirebaseUser user) {
        if (user.getEmail() == null) return;
        TripUi.alert(this).setTitle("Управление аккаунтом")
                .setItems(new String[] {"Письмо для смены пароля"}, (dialog, index) ->
                        auth.sendPasswordResetEmail(user.getEmail()).addOnCompleteListener(this, result ->
                                android.widget.Toast.makeText(this, result.isSuccessful()
                                        ? "Письмо для смены пароля отправлено"
                                        : "Не удалось отправить письмо. Попробуйте позже.",
                                        android.widget.Toast.LENGTH_LONG).show()))
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == TripNotifications.REQUEST) TripNotifications.refresh();
    }

    private void showProfileError() {
        profileText(R.id.profile_feedback, R.string.profile_load_error);
        profileVisible(R.id.profile_retry, true);
    }

    private void profileVisible(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void profileText(int id, int textId) {
        ((TextView) findViewById(id)).setText(textId);
    }

    private void confirmSignOut() {
        FirebaseUser current = auth.getCurrentUser();
        if (isSigningOut() || checkingSignOut || current == null) return;
        checkingSignOut = true;
        Task<Void> waiting = FirebaseFirestore.getInstance().waitForPendingWrites();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            checkingSignOut = false;
            FirebaseUser user = auth.getCurrentUser();
            if (!started || isDestroyed() || user == null || !current.getUid().equals(user.getUid())) return;
            boolean unsynced = catalog.pending() || !waiting.isSuccessful();
            TripUi.alert(this)
                    .setTitle(R.string.profile_sign_out_title)
                    .setMessage(unsynced ? R.string.catalog_unsynced_signout : R.string.profile_sign_out_message)
                    .setNegativeButton(R.string.profile_stay, null)
                    .setPositiveButton(unsynced ? R.string.catalog_discard_signout : R.string.profile_sign_out_action,
                            (dialog, button) -> clearAccountCache())
                    .show();
        }, 400);
    }

    private boolean isSigningOut() {
        return cacheCleanup != null && !cacheCleanup.isComplete();
    }

    private void clearAccountCache() {
        catalog.connect(null);
        trips.disconnect();
        TripNotifications.watch(this, null);
        auth.signOut();
        FirebaseFirestore db = FirebaseFirestore.getInstance();
        cacheCleanup = db.terminate().onSuccessTask(ignored -> db.clearPersistence());
        renderProfile();
        observeCacheCleanup(cacheCleanup);
    }

    private void observeCacheCleanup(Task<Void> cleanup) {
        cleanup.addOnCompleteListener(this, result -> {
            renderProfile();
            if (!result.isSuccessful()) {
                TripUi.alert(this)
                        .setMessage(R.string.profile_sign_out_error)
                        .setPositiveButton(R.string.profile_retry, (dialog, button) -> clearAccountCache())
                        .setNegativeButton(R.string.journal_cancel, null)
                        .show();
            }
        });
    }

    private void bindEmptyState(int viewId, int icon, int title, int message) {
        View state = findViewById(viewId);
        ((ImageView) state.findViewById(R.id.empty_icon)).setImageResource(icon);
        ((TextView) state.findViewById(R.id.empty_title)).setText(title);
        ((TextView) state.findViewById(R.id.empty_message)).setText(message);
    }

    private void showTab(Tab tab) {
        catalog.leaveSaved();
        activeTab = tab;
        if (tab == Tab.TRIPS && started) trips.connect(isSigningOut() ? null : auth.getCurrentUser());
        else if (tab != Tab.TRIPS) trips.disconnect();
        catalog.dismissDetail();
        renderNavigation();
        if (started && tab == Tab.PROFILE) renderProfile();
    }

    private void navigateBack() {
        if (!catalog.back()) showTab(Tab.EXPLORE);
    }

    private void renderNavigation() {
        boolean detail = catalog.detailOpen();
        boolean saved = catalog.savedOpen();
        boolean child = detail || saved;
        Tab visible = saved ? Tab.EXPLORE : activeTab;
        int maxWidth = getResources().getDimensionPixelSize(!child && visible == Tab.EXPLORE
                ? R.dimen.travel_content_max_width : R.dimen.travel_workspace_width);
        limitWidth(appBar, maxWidth);
        limitWidth(findViewById(R.id.screens), maxWidth);
        for (Tab tab : Tab.values()) {
            findViewById(tab.screenId).setVisibility(!detail && visible == tab ? View.VISIBLE : View.GONE);
            findViewById(tab.navigationId).setSelected(activeTab == tab);
        }
        View destinationScreen = findViewById(R.id.screen_destination);
        destinationScreen.setVisibility(detail ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(child ? View.GONE : View.VISIBLE);
        navigateUp.setVisibility(child ? View.VISIBLE : View.GONE);
        int startPadding = getResources().getDimensionPixelSize(child ? R.dimen.space_8 : R.dimen.space_20);
        appBar.setPaddingRelative(startPadding, 0, appBar.getPaddingEnd(), 0);
        appBarTitle.setText(detail ? R.string.guide_title : saved ? R.string.profile_favorites : activeTab.barTitle);
        localBack.setEnabled(child || activeTab != Tab.EXPLORE);
        View pane = detail ? destinationScreen : findViewById(visible.screenId);
        ViewCompat.setAccessibilityPaneTitle(pane, getString(detail
                ? catalog.placeOpen() ? R.string.catalog_places_title : R.string.guide_title : saved ? R.string.profile_favorites : activeTab.label));
    }

    private void limitWidth(View view, int maxWidth) {
        androidx.constraintlayout.widget.ConstraintLayout.LayoutParams params =
                (androidx.constraintlayout.widget.ConstraintLayout.LayoutParams) view.getLayoutParams();
        if (params.matchConstraintMaxWidth != maxWidth) {
            params.matchConstraintMaxWidth = maxWidth;
            view.setLayoutParams(params);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt(STATE_TAB, activeTab.ordinal());
        catalog.save(outState);
        super.onSaveInstanceState(outState);
    }

    private enum Tab {
        EXPLORE(R.id.nav_explore, R.id.screen_explore, R.string.tab_explore,
                R.string.guide_title, R.drawable.ic_travel_compass),
        TRIPS(R.id.nav_trips, R.id.screen_trips, R.string.tab_trips,
                R.string.trip_title, R.drawable.ic_travel_bag),
        PROFILE(R.id.nav_profile, R.id.screen_profile, R.string.tab_profile,
                R.string.profile_my_title, R.drawable.ic_travel_person);

        final int navigationId;
        final int screenId;
        final int label;
        final int barTitle;
        final int icon;

        Tab(int navigationId, int screenId, int label, int barTitle, int icon) {
            this.navigationId = navigationId;
            this.screenId = screenId;
            this.label = label;
            this.barTitle = barTitle;
            this.icon = icon;
        }
    }

}
