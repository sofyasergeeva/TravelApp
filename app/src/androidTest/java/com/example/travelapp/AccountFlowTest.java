package com.example.travelapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import static org.junit.Assert.assertNull;

import android.content.Context;
import android.app.Activity;
import android.app.Instrumentation;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import android.os.SystemClock;
import android.text.method.PasswordTransformationMethod;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.Source;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Scanner;
import java.util.concurrent.ExecutionException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class AccountFlowTest {
    private static final Instrumentation INSTRUMENTATION = InstrumentationRegistry.getInstrumentation();
    private static final String PROJECT = "demo-travelapp";
    private static final String FIRST_PASSWORD = "Local-first-8!";
    private static final String SECOND_PASSWORD = "Local-changed-9!";

    @Test
    public void passwordVisibilityInLoginAndRegistration() {
        assertNull("Run this form test without an account signed in",
                FirebaseAuth.getInstance().getCurrentUser());
        try (ActivityScenario<AccountActivity> scenario = ActivityScenario.launch(AccountActivity.class)) {
            type(R.id.auth_password, FIRST_PASSWORD);
            checkPasswordToggle(R.id.auth_password_input, R.id.auth_password);

            togglePassword(R.id.auth_password_input);
            action(R.id.auth_secondary);
            waitForView(R.id.auth_repeat_password, View::isEnabled);
            waitForMaskedPassword(R.id.auth_password);
            type(R.id.auth_password, FIRST_PASSWORD);
            type(R.id.auth_repeat_password, SECOND_PASSWORD);
            checkPasswordToggle(R.id.auth_password_input, R.id.auth_password);
            checkPasswordToggle(R.id.auth_repeat_password_input, R.id.auth_repeat_password);

            togglePassword(R.id.auth_password_input);
            togglePassword(R.id.auth_repeat_password_input);
            scenario.recreate();
            waitForMaskedPassword(R.id.auth_password);
            waitForMaskedPassword(R.id.auth_repeat_password);
        }
    }

    @Test
    public void registrationRequiresMatchingPasswordsAndSendsVerification() throws Exception {
        runAccountFlow(true);
    }

    @Test
    public void registerVerifyReserveHandleRestoreSessionAndResetPassword() throws Exception {
        runAccountFlow(false);
    }

    private static FirebaseApp startLocalFirebase(Context context) {
        FirebaseApp original = FirebaseApp.initializeApp(context);
        assertNotNull(original);
        assertNull("Run this emulator test without a production user signed in",
                FirebaseAuth.getInstance(original).getCurrentUser());
        original.delete();
        FirebaseOptions options = new FirebaseOptions.Builder()
                .setProjectId(PROJECT)
                .setApplicationId("1:123456789:android:0123456789abcdef")
                .setApiKey("fake-key-for-local-emulator")
                .build();
        FirebaseApp testApp = FirebaseApp.initializeApp(context, options);
        assertNotNull(testApp);
        FirebaseAuth auth = FirebaseAuth.getInstance(testApp);
        auth.useEmulator("127.0.0.1", 9099);
        FirebaseFirestore.getInstance(testApp).useEmulator("127.0.0.1", 8080);
        return testApp;
    }

    private void runAccountFlow(boolean registrationOnly) throws Exception {
        Context context = INSTRUMENTATION.getTargetContext();
        FirebaseApp testApp = startLocalFirebase(context);
        FirebaseAuth auth = FirebaseAuth.getInstance(testApp);
        auth.signOut();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "ui-" + suffix + "@example.test";
        String handle = "ui_" + suffix;

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.findViewById(R.id.nav_profile).performClick());
            action(R.id.profile_register);
            type(R.id.auth_email, "bad-address");
            type(R.id.auth_password, FIRST_PASSWORD);
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_invalid_email));

            type(R.id.auth_email, email);
            type(R.id.auth_repeat_password, "different-password");
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_password_mismatch));
            assertNull(auth.getCurrentUser());

            checkPasswordToggle(R.id.auth_repeat_password_input, R.id.auth_repeat_password);
            type(R.id.auth_repeat_password, FIRST_PASSWORD);
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_verify_sent));
            if (registrationOnly) {
                assertNotNull(mailCode(email, "VERIFY_EMAIL"));
                return;
            }
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_verify_wait));
            Tasks.await(auth.applyActionCode(mailCode(email, "VERIFY_EMAIL")), 10, TimeUnit.SECONDS);
            action(R.id.auth_primary);
            waitText(R.id.auth_title, context.getString(R.string.auth_handle_title));
            type(R.id.auth_handle, "!");
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_handle_format));
            type(R.id.auth_handle, "@" + handle.toUpperCase(java.util.Locale.ROOT));
            action(R.id.auth_primary);
            waitText(R.id.profile_handle, "@" + handle);
            waitText(R.id.profile_verification, context.getString(R.string.profile_mail_verified));

            scenario.recreate();
            waitText(R.id.profile_handle, "@" + handle);
            action(R.id.profile_menu);
            confirmDialog("Выйти");
            confirmDialog(context.getString(R.string.profile_sign_out_action));
            waitForView(R.id.profile_login, View::isEnabled);
            assertNull(auth.getCurrentUser());

            // Signing out terminates and clears the old Firestore client. Bind the new client to the test emulator.
            FirebaseFirestore.getInstance(testApp).useEmulator("127.0.0.1", 8080);
            action(R.id.profile_login);
            type(R.id.auth_email, email);
            type(R.id.auth_password, "invalid secret");
            action(R.id.auth_primary);
            waitText(R.id.auth_feedback, context.getString(R.string.auth_bad_credentials));

            action(R.id.auth_aux);
            action(R.id.auth_primary);
            waitText(R.id.auth_description, context.getString(R.string.auth_reset_sent));
            Tasks.await(auth.confirmPasswordReset(mailCode(email, "PASSWORD_RESET"), SECOND_PASSWORD),
                    10, TimeUnit.SECONDS);
            action(R.id.auth_primary);
            type(R.id.auth_password, SECOND_PASSWORD);
            action(R.id.auth_primary);
            waitText(R.id.profile_handle, "@" + handle);
        } finally {
            stopLocalFirebase(testApp);
        }
    }

    @Test
    public void catalogSearchAndFavoritesSynchronizeForTheirOwner() throws Exception {
        Context context = INSTRUMENTATION.getTargetContext();
        FirebaseApp app = startLocalFirebase(context);
        FirebaseAuth auth = FirebaseAuth.getInstance(app);
        FirebaseFirestore db = FirebaseFirestore.getInstance(app);
        String run = UUID.randomUUID().toString().substring(0, 8);
        String email = "catalog-" + run + "@example.test";
        FirebaseApp fresh = FirebaseApp.initializeApp(context, app.getOptions(), "catalog-" + run);
        FirebaseAuth freshAuth = FirebaseAuth.getInstance(fresh);
        freshAuth.useEmulator("127.0.0.1", 9099);
        FirebaseFirestore freshDb = FirebaseFirestore.getInstance(fresh);
        freshDb.useEmulator("127.0.0.1", 8080);
        try (ActivityScenario<MainActivity> ignored = ActivityScenario.launch(MainActivity.class)) {
            TravelCatalog catalog = new TravelCatalog();
            catalog.loadPlaces(context);
            assertEquals(4, catalog.cities.size());
            assertEquals(12, catalog.cities.stream().mapToInt(city -> city.places.size()).sum());
            assertTrue(catalog.cities.stream().flatMap(city -> city.places.stream()).allMatch(place -> place.photo != 0));
            TravelCatalog.Filters filters = new TravelCatalog.Filters();
            assertEquals("kislovodsk", catalog.matches(context, "", filters, Collections.singletonList("hiking"),
                    "active", true).stream().filter(match -> !match.city.interests.contains("sea")).findFirst().get().city.id);
            filters.interest = "sea";
            filters.month = 7;
            filters.party = "family";
            filters.withChildren = true;
            assertEquals("sochi", catalog.matches(context, "", filters, Collections.emptyList(), "any", false).get(0).city.id);
            filters.month = 1;
            assertTrue(catalog.matches(context, "", filters, Collections.emptyList(), "any", false).isEmpty());

            action(R.id.nav_profile);
            action(R.id.profile_favorites);
            waitText(R.id.catalog_status, context.getString(R.string.catalog_favorite_guest));
            action(R.id.navigate_up);
            action(R.id.nav_explore);
            type(R.id.catalog_search, "нет такого места");
            waitText(R.id.catalog_status, context.getString(R.string.catalog_no_results));
            type(R.id.catalog_search, "нарзанная галерея");
            openTile("Нарзанная галерея");
            waitText(R.id.destination_title, "Нарзанная галерея");
            waitForView(R.id.destination_photo, view -> ((android.widget.ImageView) view).getDrawable() != null);
            action(R.id.navigate_up);
            waitText(R.id.destination_title, context.getString(R.string.city_kisl));
            action(R.id.navigate_up);
            type(R.id.catalog_search, "казань");

            String uid = Tasks.await(auth.createUserWithEmailAndPassword(email, FIRST_PASSWORD),
                    10, TimeUnit.SECONDS).getUser().getUid();
            com.google.firebase.firestore.DocumentReference favorite = db.document("users/" + uid + "/favorites/kazan");
            openTile(context.getString(R.string.city_kazan));
            waitForView(R.id.destination_save, View::isEnabled);
            Tasks.await(db.disableNetwork(), 10, TimeUnit.SECONDS);
            action(R.id.destination_save);
            waitText(R.id.destination_save, context.getString(R.string.catalog_favorite_remove));
            waitText(R.id.destination_status, context.getString(R.string.catalog_pending));
            assertTrue(Tasks.await(favorite.get(Source.CACHE), 10, TimeUnit.SECONDS).getMetadata().hasPendingWrites());

            Tasks.await(db.enableNetwork(), 10, TimeUnit.SECONDS);
            Tasks.await(db.waitForPendingWrites(), 10, TimeUnit.SECONDS);
            assertTrue(Tasks.await(favorite.get(Source.SERVER), 10, TimeUnit.SECONDS).exists());
            String otherEmail = "other-" + run + "@example.test";
            Tasks.await(freshAuth.createUserWithEmailAndPassword(otherEmail, FIRST_PASSWORD), 10, TimeUnit.SECONDS);
            try {
                Tasks.await(freshDb.collection("users/" + uid + "/favorites").get(Source.SERVER), 10, TimeUnit.SECONDS);
                fail("Another account must not read favorites");
            } catch (ExecutionException error) {
                assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                        ((FirebaseFirestoreException) error.getCause()).getCode());
            }
            freshAuth.signOut();
            Tasks.await(freshAuth.signInWithEmailAndPassword(email, FIRST_PASSWORD), 10, TimeUnit.SECONDS);
            assertTrue(Tasks.await(freshDb.document(favorite.getPath()).get(Source.SERVER), 10, TimeUnit.SECONDS).exists());

            action(R.id.navigate_up);
            action(R.id.nav_profile);
            action(R.id.profile_favorites);
            screenLabel(R.id.catalog_results, context.getString(R.string.city_kazan) + "  ▾", true);
            screenLabel(R.id.catalog_results, "Открыть путеводитель", true);
            action(R.id.destination_save);
            confirmDialog("Убрать");
            waitText(R.id.destination_save, context.getString(R.string.catalog_favorite_add));
            Tasks.await(db.waitForPendingWrites(), 10, TimeUnit.SECONDS);
            assertFalse(Tasks.await(freshDb.document(favorite.getPath()).get(Source.SERVER), 10, TimeUnit.SECONDS).exists());
            action(R.id.navigate_up);
            waitText(R.id.catalog_status, context.getString(R.string.catalog_favorite_empty));

            auth.signOut();
            Tasks.await(auth.signInWithEmailAndPassword(otherEmail, FIRST_PASSWORD), 10, TimeUnit.SECONDS);
            waitText(R.id.catalog_status, context.getString(R.string.catalog_favorite_empty));
        } finally {
            try {
                stopLocalFirebase(fresh);
            } finally {
                stopLocalFirebase(app);
            }
        }
    }

    @Test
    public void longTitleAndOfflineGuideStayReadable() throws Exception {
        Context context = INSTRUMENTATION.getTargetContext();
        INSTRUMENTATION.runOnMainSync(() -> {
            Context themed = new android.view.ContextThemeWrapper(context, R.style.Theme_TravelApp);
            View page = android.view.LayoutInflater.from(themed).inflate(R.layout.screen_destination, null);
            TextView title = page.findViewById(R.id.destination_title);
            title.setText("Оренбургский областной драматический театр имени М. Горького");
            title.measure(View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            title.layout(0, 0, title.getMeasuredWidth(), title.getMeasuredHeight());
            android.text.Layout lines = title.getLayout();
            assertTrue(lines.getLineCount() >= 3);
            android.graphics.Paint.FontMetricsInt font = title.getPaint().getFontMetricsInt();
            for (int line = 1; line < lines.getLineCount(); line++) {
                assertTrue(lines.getLineBaseline(line) - lines.getLineBaseline(line - 1) >= font.descent - font.ascent);
            }
        });
        assertFalse(WikiCatalog.isTouristPhotoName("File:Coat of Arms of Orsk.jpg"));
        assertFalse(WikiCatalog.isTouristPhotoName("File:Флаг Орска.svg"));
        assertTrue(WikiCatalog.isTouristPhotoName("File:Orsk city panorama.jpg"));

        java.io.File root = new java.io.File(context.getCacheDir(), "guide-qa-" + UUID.randomUUID());
        java.io.File transientCache = new java.io.File(root, "transient");
        java.io.File durable = new java.io.File(root, "durable");
        assertTrue(transientCache.mkdirs());
        WikiCatalog source = new WikiCatalog(transientCache);
        OfflineGuides offline = new OfflineGuides(durable);
        String photoUrl = "https://upload.wikimedia.org/fixture.jpg";
        JSONObject city = new JSONObject().put("id", "wiki_c_101").put("page", 101)
                .put("title", "Орск").put("summary", "Описание города").put("photosResolved", true)
                .put("nearby", new JSONArray().put("wiki_p_102")).put("photo", photoUrl);
        JSONObject attraction = new JSONObject().put("id", "wiki_p_102").put("page", 102)
                .put("title", "Театр").put("photosResolved", true);
        java.io.File photo = new java.io.File(transientCache,
                "wiki_c_101_" + Integer.toHexString(photoUrl.hashCode()) + ".img");
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(photo)) {
            android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888);
            try {
                assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, output));
            } finally {
                image.recycle();
            }
        }
        offline.save("owner", "wiki_c_101", java.util.Arrays.asList(city, attraction), false, source);
        assertFalse(offline.read("owner").get("wiki_c_101").complete);
        try (java.io.FileOutputStream cacheFile = new java.io.FileOutputStream(
                new java.io.File(transientCache, "items.json"))) {
            cacheFile.write(new JSONArray().put(city).put(attraction).toString()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        source.saveOfflineGuide("owner", "wiki_c_101", offline);
        assertTrue(photo.delete());
        OfflineGuides.Guide guide = new OfflineGuides(durable).read("owner").get("wiki_c_101");
        assertTrue(guide.complete);
        assertEquals(2, guide.items.size());
        assertTrue(guide.items.get(0).savedPhoto.isFile());
        assertTrue(offline.read("other").isEmpty());
        offline.remove("owner", "wiki_c_101");
        assertTrue(offline.read("owner").isEmpty());
    }

    @Test
    public void automaticWikiSearchShowsCompactOrskDetails() throws Exception {
        assumeTrue("Set wikiLive=true to access the public Wikimedia APIs",
                "true".equals(InstrumentationRegistry.getArguments().getString("wikiLive")));
        try (ActivityScenario<MainActivity> ignored = ActivityScenario.launch(MainActivity.class)) {
            type(R.id.catalog_search, "Орск");
            openTile(R.id.wiki_results, "Орск", 60000);
            waitText(R.id.destination_title, "Орск");
            waitForView(R.id.destination_summary, view -> ((TextView) view).length() <= 225);
            waitForView(R.id.place_website, View::isEnabled);
            WikiCatalog.Item orsk = new WikiCatalog(INSTRUMENTATION.getTargetContext()).snapshot().stream()
                    .filter(item -> item.isCity() && item.title.equals("Орск")).findFirst()
                    .orElseThrow(() -> new AssertionError("City not found in the search cache"));
            if (!orsk.photoPage.isEmpty()) {
                assertTrue(WikiCatalog.isTouristPhotoName(android.net.Uri.parse(orsk.photoPage).getLastPathSegment()));
            }
        }
    }

    @Test
    public void liveWikiCatalogSearchFavoritesAndPersistentCache() throws Exception {
        boolean fixture = "true".equals(InstrumentationRegistry.getArguments().getString("wikiFixture"));
        assumeTrue("Set wikiLive=true to access the public Wikimedia APIs",
                fixture || "true".equals(InstrumentationRegistry.getArguments().getString("wikiLive")));
        Context context = INSTRUMENTATION.getTargetContext();
        FirebaseApp app = startLocalFirebase(context);
        if (fixture) seedWikiGuide(context);
        FirebaseAuth auth = FirebaseAuth.getInstance(app);
        FirebaseFirestore db = FirebaseFirestore.getInstance(app);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            type(R.id.catalog_search, "Тула");
            openTile(R.id.wiki_results, "Тула", 45000);
            waitText(R.id.destination_title, "Тула");
            waitForView(R.id.destination_summary, view -> ((TextView) view).length() > 40);

            openTile(R.id.destination_places, "Тульский государственный музей оружия", 60000);
            waitForView(R.id.place_map, View::isEnabled);

            String run = UUID.randomUUID().toString().substring(0, 8);
            String uid = Tasks.await(auth.createUserWithEmailAndPassword("wiki-" + run + "@example.test", FIRST_PASSWORD),
                    10, TimeUnit.SECONDS).getUser().getUid();
            action(R.id.destination_save);
            waitText(R.id.destination_save, context.getString(R.string.catalog_favorite_remove));
            Tasks.await(db.waitForPendingWrites(), 10, TimeUnit.SECONDS);
            assertTrue(Tasks.await(db.document("users/" + uid + "/favorites/wiki_p_1011215").get(Source.SERVER),
                    10, TimeUnit.SECONDS).exists());

            action(R.id.navigate_up);
            action(R.id.destination_save);
            waitText(R.id.destination_save, context.getString(R.string.catalog_favorite_remove));
            Tasks.await(db.waitForPendingWrites(), 10, TimeUnit.SECONDS);
            assertTrue(Tasks.await(db.document("users/" + uid + "/favorites/wiki_c_24028").get(Source.SERVER),
                    10, TimeUnit.SECONDS).exists());
            waitForView(R.id.destination_offline_status, view -> {
                CharSequence label = ((TextView) view).getText();
                return label.toString().equals(context.getString(R.string.guide_available))
                        || label.toString().equals(context.getString(R.string.guide_partial));
            }, 90000);
            OfflineGuides.Guide savedGuide = new OfflineGuides(new java.io.File(
                    context.getNoBackupFilesDir(), "saved-guides")).read(uid).get("wiki_c_24028");
            assertNotNull(savedGuide);
            assertTrue(savedGuide.items.stream().anyMatch(item -> item.id.equals("wiki_p_1011215")));

            WikiCatalog reloaded = new WikiCatalog(context);
            java.util.List<WikiCatalog.Item> cache = reloaded.snapshot();
            WikiCatalog.Item city = cache.stream().filter(item -> item.id.equals("wiki_c_24028")).findFirst()
                    .orElseThrow(() -> new AssertionError("City not found in the disk cache"));
            assertTrue(city.hasCoordinates());
            assertTrue(city.nearbyIds.contains("wiki_p_1011215"));
            WikiCatalog.Item attraction = cache.stream().filter(item -> item.id.equals("wiki_p_1011215"))
                    .findFirst().orElseThrow(() -> new AssertionError("Attraction not found in the disk cache"));
            assertEquals(TravelCatalog.Environment.INDOOR, attraction.environment);
            assertTrue(attraction.hasCoordinates());

            if (!fixture) {
                assertFalse(attraction.photoLicense.isEmpty());
                java.io.File photo = reloaded.photoFile(attraction);
                assertNotNull(photo);
                assertTrue(photo.length() > 0);
                assertEquals(photo, new WikiCatalog(context).cachedPhoto(attraction));

                WikiCatalog cleanCatalog = new WikiCatalog(new java.io.File(context.getCacheDir(), "wiki-qa-" + run));
                cleanCatalog.restoreFavorites(new java.util.HashSet<>(java.util.Arrays.asList("wiki_c_24028", "wiki_p_1011215")));
                assertEquals(2, cleanCatalog.snapshot().size());
                assertTrue(cleanCatalog.snapshot().stream().anyMatch(item -> item.title.equals("Тула")));
            } else {
                assertTrue(savedGuide.complete);
            }
            scenario.recreate();
            waitText(R.id.destination_title, "Тула");
            action(R.id.navigate_up);
            type(R.id.catalog_search, "");
            action(R.id.nav_profile);
            action(R.id.profile_favorites);
            screenLabel(R.id.catalog_results, "Тула  ▾", true);
            screenLabel(R.id.catalog_results, "Тульский государственный музей оружия", true);
            waitForView(R.id.destination_save, View::isEnabled);
            action(R.id.destination_save);
            confirmDialog("Убрать");
            waitText(R.id.destination_save, context.getString(R.string.catalog_favorite_add));
            Tasks.await(db.waitForPendingWrites(), 10, TimeUnit.SECONDS);
            assertFalse(Tasks.await(db.document("users/" + uid + "/favorites/wiki_p_1011215").get(Source.SERVER),
                    10, TimeUnit.SECONDS).exists());
        } finally {
            stopLocalFirebase(app);
        }
    }

    @Test
    public void denialOfNotificationPermissionLeavesTripsUsable() throws Exception {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33);
        Context context = INSTRUMENTATION.getTargetContext();
        FirebaseApp app = startLocalFirebase(context);
        String run = UUID.randomUUID().toString().substring(0, 8);
        try {
            FirebaseAuth auth = FirebaseAuth.getInstance(app);
            String uid = await(auth.createUserWithEmailAndPassword("reminder-" + run + "@example.test", FIRST_PASSWORD))
                    .getUser().getUid();
            long tomorrow = TripData.today() + 1;
            await(TripData.trips(uid).document("weekend").set(TripData.values("destination", "Казань",
                    "startDate", TripData.stamp(tomorrow), "endDate", TripData.stamp(tomorrow + 2),
                    "party", "couple", "withChildren", false, "completed", false)));
            try (ActivityScenario<MainActivity> ignored = ActivityScenario.launch(MainActivity.class)) {
                action(R.id.nav_profile);
                action(R.id.profile_menu);
                confirmDialog("Уведомления");
                confirmDialog("За день до начала поездки");
                confirmDialog(context.getString(R.string.catalog_save));

                long deadline = SystemClock.elapsedRealtime() + 5000;
                boolean declined = false;
                while (SystemClock.elapsedRealtime() < deadline && !declined) {
                    AccessibilityNodeInfo root = INSTRUMENTATION.getUiAutomation().getRootInActiveWindow();
                    if (root != null) {
                        for (String controller : new String[] {"com.android.permissioncontroller", "com.google.android.permissioncontroller"}) {
                            for (AccessibilityNodeInfo button : root.findAccessibilityNodeInfosByViewId(
                                    controller + ":id/permission_deny_button")) {
                                declined |= button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                            }
                        }
                    }
                    if (!declined) SystemClock.sleep(120);
                }
                assertTrue("Android permission prompt was not dismissed", declined);
                assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS));
                DocumentSnapshot settings = await(FirebaseFirestore.getInstance(app)
                        .document("users/" + uid + "/settings/notifications").get(Source.SERVER));
                assertEquals(Boolean.TRUE, settings.getBoolean("before"));
                action(R.id.nav_trips);
                screenLabel(R.id.trip_rows, "Казань", true);
                plannerLabel("Казань", false);
            }
        } finally {
            stopLocalFirebase(app);
        }
    }

    private static void seedWikiGuide(Context context) throws Exception {
        java.io.File directory = new java.io.File(context.getCacheDir(), "wiki-catalog-v1");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        JSONObject city = new JSONObject().put("id", "wiki_c_24028").put("page", 24028)
                .put("title", "Тула").put("summary", "Исторический город с кремлём и музеями в центре России.")
                .put("lat", 54.193).put("lon", 37.618).put("photosResolved", true)
                .put("nearby", new JSONArray().put("wiki_p_1011215"))
                .put("nearbyAt", System.currentTimeMillis());
        JSONObject attraction = new JSONObject().put("id", "wiki_p_1011215").put("page", 1011215)
                .put("title", "Тульский государственный музей оружия").put("setting", "INDOOR")
                .put("lat", 54.207).put("lon", 37.611).put("photosResolved", true);
        try (java.io.FileOutputStream file = new java.io.FileOutputStream(new java.io.File(directory, "items.json"))) {
            file.write(new JSONArray().put(city).put(attraction).toString()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @Test
    public void tripWorksOfflineAndRestoresWithoutLeakingPrivateData() throws Exception {
        Context context = INSTRUMENTATION.getTargetContext();
        FirebaseApp owner = startLocalFirebase(context);
        String run = UUID.randomUUID().toString().substring(0, 8);
        FirebaseApp other = FirebaseApp.initializeApp(context, owner.getOptions(), "trip-qa-" + run);
        FirebaseAuth auth = FirebaseAuth.getInstance(owner);
        FirebaseFirestore db = FirebaseFirestore.getInstance(owner);
        FirebaseAuth otherAuth = FirebaseAuth.getInstance(other);
        FirebaseFirestore otherDb = FirebaseFirestore.getInstance(other);
        otherAuth.useEmulator("127.0.0.1", 9099);
        otherDb.useEmulator("127.0.0.1", 8080);
        String ownerEmail = "trip-" + run + "@example.test";
        String handle = "trip_" + run;
        String destination = "Учебная поездка " + run;
        try {
            com.google.firebase.auth.FirebaseUser user = await(auth.createUserWithEmailAndPassword(ownerEmail, FIRST_PASSWORD)).getUser();
            assertNotNull(user);
            String uid = user.getUid();
            await(AccountProfile.reserveHandle(uid, handle));

            try (ActivityScenario<TripActivity> ignored =
                         ActivityScenario.launch(TripActivity.open(context, null))) {
                fillDialogField(destination);
                plannerLabel("Создать поездку", true);
                waitForView(R.id.travel_page_body, root -> {
                    ArrayList<View> nodes = new ArrayList<>();
                    root.findViewsWithText(nodes, destination, View.FIND_VIEWS_WITH_TEXT);
                    return !nodes.isEmpty();
                });
            }
            await(db.waitForPendingWrites());
            com.google.firebase.firestore.QuerySnapshot created =
                    await(db.collection("users/" + uid + "/trips").get(Source.SERVER));
            assertEquals(1, created.size());
            com.google.firebase.firestore.DocumentReference trip = created.getDocuments().get(0).getReference();
            assertTrue(await(trip.collection("checklist").get(Source.SERVER)).isEmpty());
            denied(trip.update("budget", -100L));

            await(db.disableNetwork());
            com.google.firebase.firestore.DocumentReference stop = trip.collection("stops").document("museum");
            com.google.firebase.firestore.DocumentReference expense = trip.collection("expenses").document("tickets");
            com.google.firebase.firestore.DocumentReference day = trip.collection("days").document(TripData.iso(TripData.today()));
            com.google.android.gms.tasks.Task<Void> edits = db.batch().update(trip, TripData.values("budget", 400000L,
                    "note", "Встреча в 10:00"))
                    .set(stop, TripData.values("title", "Музей", "placeId", "narzan", "day", 1,
                            "visited", true, "position", 0L, "note", "Вход со двора", "environment", "indoor"))
                    .set(expense, TripData.values("title", "Билеты", "amount", 89050L, "date", TripData.stamp(TripData.today())))
                    .set(day, TripData.values("steps", 3500L, "extra", 1050L, "note", "Прогулка"))
                    .commit();
            assertFalse(edits.isComplete());
            assertEquals("Встреча в 10:00", await(trip.get(Source.CACHE)).getString("note"));
            assertTrue(await(expense.get(Source.CACHE)).getMetadata().hasPendingWrites());

            try (ActivityScenario<TripActivity> ignored =
                         ActivityScenario.launch(TripActivity.open(context, trip.getId()))) {
                plannerLabel("Музей", false);
                plannerLabel("Потрачено " + TripData.money(90100) + " из " + TripData.money(400000), false);
                plannerLabel("Итоги дня", false);
            }

            await(db.enableNetwork());
            await(edits);
            com.google.firebase.firestore.DocumentReference photo = trip.collection("photos").document("0");
            com.google.firebase.firestore.Blob thumbnail = com.google.firebase.firestore.Blob.fromBytes(new byte[] {1, 2, 3});
            denied(photo.set(TripData.values("stopId", "museum", "image", thumbnail)));
            await(db.batch().set(photo, TripData.values("stopId", "museum", "image", thumbnail))
                    .update(stop, "photoSlot", "0").commit());
            denied(photo.update("image", com.google.firebase.firestore.Blob.fromBytes(new byte[204801])));
            denied(photo.delete());
            await(trip.update("completed", true));
            try (ActivityScenario<PassportActivity> ignored = ActivityScenario.launch(PassportActivity.class)) {
                plannerLabel(destination, false);
                plannerLabel("Музей", false);
            }
            await(otherAuth.createUserWithEmailAndPassword("other-trip-" + run + "@example.test", FIRST_PASSWORD));
            denied(otherDb.document(trip.getPath()).get(Source.SERVER));
            denied(otherDb.document(expense.getPath()).get(Source.SERVER));
            denied(otherDb.document(day.getPath()).get(Source.SERVER));
            denied(otherDb.document(photo.getPath()).get(Source.SERVER));
            denied(otherDb.document(stop.getPath()).update("visited", false));
            denied(otherDb.collection("passports").get(Source.SERVER));

            com.google.firebase.firestore.DocumentReference passport = db.collection("passports").document(handle);
            java.util.Map<String, Object> publication = TripData.values("destinationIds", Collections.singletonList("kazan"),
                    "placeIds", Collections.singletonList("narzan"));
            denied(passport.set(publication));
            await(user.sendEmailVerification());
            await(auth.applyActionCode(mailCode(ownerEmail, "VERIFY_EMAIL")));
            await(user.reload());
            await(user.getIdToken(true));
            denied(passport.set(TripData.values("destinationIds", Collections.singletonList("kazan"),
                    "placeIds", Collections.emptyList(), "note", "Встреча в 10:00")));
            await(passport.set(publication));
            assertEquals(publication, await(otherDb.document(passport.getPath()).get(Source.SERVER)).getData());
            await(passport.delete());
            assertFalse(await(otherDb.document(passport.getPath()).get(Source.SERVER)).exists());

            otherAuth.signOut();
            await(otherAuth.signInWithEmailAndPassword(ownerEmail, FIRST_PASSWORD));
            DocumentSnapshot restored = await(otherDb.document(trip.getPath()).get(Source.SERVER));
            assertEquals(400000L, TripData.number(restored, "budget"));
            assertEquals(Boolean.TRUE, restored.getBoolean("completed"));
            assertEquals(89050L, TripData.number(await(otherDb.document(expense.getPath()).get(Source.SERVER)), "amount"));
            assertEquals(Boolean.TRUE, await(otherDb.document(stop.getPath()).get(Source.SERVER)).getBoolean("visited"));
            assertEquals(3500L, TripData.number(await(otherDb.document(day.getPath()).get(Source.SERVER)), "steps"));
            assertEquals(thumbnail, await(otherDb.document(photo.getPath()).get(Source.SERVER)).getBlob("image"));
            await(photo.update("image", com.google.firebase.firestore.Blob.fromBytes(new byte[] {4, 5, 6})));
            await(db.batch().delete(photo).update(stop, "photoSlot", null).commit());
            assertFalse(await(otherDb.document(photo.getPath()).get(Source.SERVER)).exists());
            assertFalse(TripData.parseMoney("-1", false) > 0);
        } finally {
            try { stopLocalFirebase(other); }
            finally { stopLocalFirebase(owner); }
        }
    }

    private static <T> T await(com.google.android.gms.tasks.Task<T> task) throws Exception {
        return Tasks.await(task, 18, TimeUnit.SECONDS);
    }

    private static void denied(com.google.android.gms.tasks.Task<?> task) throws Exception {
        try {
            await(task);
            fail("Expected server to deny this operation");
        } catch (ExecutionException error) {
            assertTrue(error.getCause() instanceof FirebaseFirestoreException);
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    ((FirebaseFirestoreException) error.getCause()).getCode());
        }
    }

    private static void plannerLabel(String label, boolean click) {
        screenLabel(R.id.travel_page_body, label, click);
    }

    private static void screenLabel(int rootId, String label, boolean click) {
        waitForView(rootId, root -> {
            ArrayList<View> nodes = new ArrayList<>();
            root.findViewsWithText(nodes, label, View.FIND_VIEWS_WITH_TEXT);
            for (View node : nodes) {
                if (!(node instanceof TextView) || !label.contentEquals(((TextView) node).getText()) || !node.isShown()) continue;
                if (!click) return true;
                for (View target = node; target != root && target != null;
                        target = target.getParent() instanceof View ? (View) target.getParent() : null) {
                    if (target.isClickable() && target.performClick()) return true;
                }
            }
            return false;
        });
    }

    private static void fillDialogField(String text) {
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < deadline) {
            AccessibilityNodeInfo root = INSTRUMENTATION.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                java.util.ArrayDeque<AccessibilityNodeInfo> nodes = new java.util.ArrayDeque<>();
                nodes.add(root);
                while (!nodes.isEmpty()) {
                    AccessibilityNodeInfo next = nodes.removeFirst();
                    if (next.isEditable()) {
                        android.os.Bundle arguments = new android.os.Bundle();
                        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                        if (next.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT.getId(), arguments)) return;
                    }
                    for (int i = 0; i < next.getChildCount(); i++) {
                        AccessibilityNodeInfo child = next.getChild(i);
                        if (child != null) nodes.add(child);
                    }
                }
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("Trip form was not editable");
    }

    private static void openTile(String title) {
        openTile(R.id.catalog_results, title, 12000);
    }

    private static void openTile(int container, String title, long timeoutMs) {
        waitForView(container, list -> {
            ArrayList<View> matches = new ArrayList<>();
            list.findViewsWithText(matches, title, View.FIND_VIEWS_WITH_TEXT);
            for (View text : matches) {
                if (text.getId() == R.id.card_title && title.contentEquals(((TextView) text).getText())) {
                    return ((View) text.getParent().getParent()).performClick();
                }
            }
            return false;
        }, timeoutMs);
    }

    private static void stopLocalFirebase(FirebaseApp app) throws Exception {
        FirebaseAuth.getInstance(app).signOut();
        FirebaseFirestore db = FirebaseFirestore.getInstance(app);
        try {
            Tasks.await(db.terminate(), 10, TimeUnit.SECONDS);
            Tasks.await(db.clearPersistence(), 10, TimeUnit.SECONDS);
        } finally {
            app.delete();
        }
    }

    private static void checkPasswordToggle(int group, int field) {
        waitForMaskedPassword(field);
        togglePassword(group);
        waitForView(field, view -> ((TextView) view).getTransformationMethod() == null);
        togglePassword(group);
        waitForMaskedPassword(field);
    }

    private static void togglePassword(int group) {
        waitForView(group, view -> {
            View toggle = view.findViewById(com.google.android.material.R.id.text_input_end_icon);
            return toggle.isShown() && toggle.isEnabled() && toggle.performClick();
        });
    }

    private static void waitForMaskedPassword(int field) {
        waitForView(field, view ->
                ((TextView) view).getTransformationMethod() instanceof PasswordTransformationMethod);
    }

    private static void action(int id) {
        waitForView(id, view -> view.isEnabled() && view.performClick());
    }

    private static void type(int id, String value) {
        waitForView(id, view -> {
            ((TextView) view).setText(value);
            return true;
        });
    }

    private static void waitText(int id, String value) {
        waitForView(id, view -> value.contentEquals(((TextView) view).getText()));
    }

    private static void waitForView(int id, java.util.function.Predicate<View> check) {
        waitForView(id, check, 12000);
    }

    private static void waitForView(int id, java.util.function.Predicate<View> check, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        boolean[] passed = {false};
        do {
            INSTRUMENTATION.runOnMainSync(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    View view = activity.findViewById(id);
                    if (view != null && view.isShown() && check.test(view)) {
                        passed[0] = true;
                        break;
                    }
                }
            });
            if (passed[0]) return;
            SystemClock.sleep(150);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Unexpected view state: "
                + INSTRUMENTATION.getTargetContext().getResources().getResourceEntryName(id));
    }

    private static void confirmDialog(String buttonText) {
        android.app.UiAutomation automation = INSTRUMENTATION.getUiAutomation();
        android.accessibilityservice.AccessibilityServiceInfo info = automation.getServiceInfo();
        if (info != null) {
            info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            automation.setServiceInfo(info);
        }
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (SystemClock.elapsedRealtime() < deadline) {
            List<AccessibilityNodeInfo> roots = new ArrayList<>();
            for (android.view.accessibility.AccessibilityWindowInfo window : automation.getWindows()) {
                if (window.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null) roots.add(root);
            }
            AccessibilityNodeInfo current = automation.getRootInActiveWindow();
            if (current != null) roots.add(current);
            for (AccessibilityNodeInfo root : roots) {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(buttonText)) {
                    if (node.getText() == null || !buttonText.equalsIgnoreCase(node.getText().toString())
                            || !node.isVisibleToUser()) continue;
                    android.graphics.Rect bounds = new android.graphics.Rect();
                    node.getBoundsInScreen(bounds);
                    if (bounds.isEmpty()) continue;
                    long now = SystemClock.uptimeMillis();
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(now, now,
                            android.view.MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY(), 0);
                    android.view.MotionEvent up = android.view.MotionEvent.obtain(now, now + 30,
                            android.view.MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY(), 0);
                    down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    try {
                        if (automation.injectInputEvent(down, true) && automation.injectInputEvent(up, true)) return;
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                }
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("Dialog action was unavailable: " + buttonText);
    }

    private static String mailCode(String email, String type) throws Exception {
        URL endpoint = new URL("http://127.0.0.1:9099/emulator/v1/projects/" + PROJECT + "/oobCodes");
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try (Scanner response = new Scanner(connection.getInputStream(), "UTF-8")) {
            JSONArray codes = new JSONObject(response.useDelimiter("\\A").next()).getJSONArray("oobCodes");
            for (int i = 0; i < codes.length(); i++) {
                JSONObject code = codes.getJSONObject(i);
                if (email.equals(code.getString("email")) && type.equals(code.getString("requestType"))) {
                    return code.getString("oobCode");
                }
            }
        } finally {
            connection.disconnect();
        }
        throw new AssertionError("Auth Emulator did not generate " + type);
    }
}
