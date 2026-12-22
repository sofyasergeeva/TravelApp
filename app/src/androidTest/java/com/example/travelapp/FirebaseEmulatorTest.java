package com.example.travelapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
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
import java.util.Scanner;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class FirebaseEmulatorTest {
    private static final String PROJECT = "demo-travelapp";
    private static final String PASSWORD = "LocalTest-123!";

    @Test
    public void accountsSyncAndKeepPrivateDataIsolated() throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);
        try (Client a = new Client("a-" + run); Client b = new Client("b-" + run);
             Client fresh = new Client("fresh-" + run)) {
            String email = "a-" + run + "@example.test";
            FirebaseUser user = a.register(email);
            String uid = user.getUid();
            String handle = "a_" + run;
            String bUid = b.register("b-" + run + "@example.test").getUid();

            DocumentReference profile = a.db.document("users/" + uid);
            DocumentReference reservation = a.db.document("handles/" + handle);
            await(a.db.batch().set(profile, profile(handle))
                    .set(reservation, fields("uid", uid)).commit());

            DocumentReference favorite = a.db.document("users/" + uid + "/favorites/kazan");
            await(favorite.set(fields("addedAt", com.google.firebase.Timestamp.now())));
            assertTrue(await(favorite.get(Source.SERVER)).exists());

            DocumentReference trip = a.db.document("users/" + uid + "/trips/kazan");
            DocumentReference item = trip.collection("checklist").document("tickets");
            com.google.firebase.Timestamp date = com.google.firebase.Timestamp.now();
            await(a.db.batch().set(trip, fields("destination", "Казань", "startDate", date,
                    "endDate", date, "party", "family", "withChildren", true, "completed", false))
                    .set(item, fields("title", "Билеты", "done", false)).commit());
            assertDenied(b.db.document(item.getPath()).get(Source.SERVER));

            assertDenied(b.db.document(profile.getPath()).get(Source.SERVER));
            assertDenied(b.db.document(favorite.getPath()).get(Source.SERVER));
            assertDenied(b.db.document(profile.getPath()).update("pace", "active"));
            assertDenied(b.db.batch().set(b.db.document("users/" + bUid), profile(handle))
                    .set(b.db.document("handles/" + handle), fields("uid", bUid)).commit());
            assertDenied(a.db.document("passports/" + handle)
                    .set(fields("destinationIds", Arrays.asList("kazan"),
                            "placeIds", Collections.emptyList())));
            assertDenied(b.db.collection("passports").get(Source.SERVER));
            await(user.sendEmailVerification());
            await(a.auth.applyActionCode(verificationCode(email)));
            await(user.reload());
            assertTrue(user.isEmailVerified());
            await(user.getIdToken(true));
            DocumentReference publicPassport = a.db.document("passports/" + handle);
            await(publicPassport.set(fields("destinationIds", Arrays.asList("kazan"),
                    "placeIds", Collections.emptyList())));
            assertTrue(await(b.db.document(publicPassport.getPath()).get(Source.SERVER)).exists());
            assertDenied(b.db.document(publicPassport.getPath()).delete());
            assertDenied(publicPassport.update("email", email));
            await(publicPassport.delete());
            assertFalse(await(b.db.document(publicPassport.getPath()).get(Source.SERVER)).exists());

            a.auth.signOut();
            assertNull(a.auth.getCurrentUser());
            assertDenied(profile.get(Source.SERVER));
            assertEquals(uid, await(a.auth.signInWithEmailAndPassword(email, PASSWORD))
                    .getUser().getUid());

            await(a.db.disableNetwork());
            Task<Void> queued = a.db.batch().update(profile, "pace", "active")
                    .update(item, "done", true).commit();
            DocumentSnapshot cachedItem = await(item.get(Source.CACHE));
            assertEquals(Boolean.TRUE, cachedItem.getBoolean("done"));
            assertTrue(cachedItem.getMetadata().hasPendingWrites());
            DocumentSnapshot cached = await(profile.get(Source.CACHE));
            assertEquals("active", cached.getString("pace"));
            assertTrue(cached.getMetadata().hasPendingWrites());
            assertFalse(queued.isComplete());

            await(a.db.enableNetwork());
            await(queued);
            await(a.db.waitForPendingWrites());
            assertFalse(await(profile.get(Source.SERVER)).getMetadata().hasPendingWrites());

            assertEquals(uid, await(fresh.auth.signInWithEmailAndPassword(email, PASSWORD))
                    .getUser().getUid());
            DocumentSnapshot restored = await(fresh.db.document(profile.getPath()).get(Source.SERVER));
            assertEquals(handle, restored.getString("handle"));
            assertEquals("active", restored.getString("pace"));
            assertTrue(await(fresh.db.document(favorite.getPath()).get(Source.SERVER)).exists());
            assertEquals(Boolean.TRUE, await(fresh.db.document(item.getPath())
                    .get(Source.SERVER)).getBoolean("done"));
        }
    }

    private static String verificationCode(String email) throws Exception {
        URL endpoint = new URL("http://127.0.0.1:9099/emulator/v1/projects/" + PROJECT + "/oobCodes");
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try (Scanner response = new Scanner(connection.getInputStream(), "UTF-8")) {
            JSONArray codes = new JSONObject(response.useDelimiter("\\A").next()).getJSONArray("oobCodes");
            for (int index = 0; index < codes.length(); index++) {
                JSONObject code = codes.getJSONObject(index);
                if (email.equals(code.getString("email"))) {
                    return code.getString("oobCode");
                }
            }
        } finally {
            connection.disconnect();
        }
        throw new AssertionError("Auth Emulator did not generate a verification code");
    }

    private static Map<String, Object> profile(String handle) {
        return fields("handle", handle, "pace", "balanced", "interests",
                Arrays.asList("culture", "food"));
    }

    private static Map<String, Object> fields(Object... pairs) {
        Map<String, Object> values = new HashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            values.put((String) pairs[index], pairs[index + 1]);
        }
        return values;
    }

    private static <T> T await(Task<T> task) throws Exception {
        return Tasks.await(task, 20, TimeUnit.SECONDS);
    }

    private static void assertDenied(Task<?> task) throws Exception {
        try {
            await(task);
            fail("Expected Firestore PERMISSION_DENIED");
        } catch (ExecutionException error) {
            assertTrue(error.getCause() instanceof FirebaseFirestoreException);
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    ((FirebaseFirestoreException) error.getCause()).getCode());
        }
    }

    private static final class Client implements AutoCloseable {
        private final FirebaseApp app;
        private final FirebaseAuth auth;
        private final FirebaseFirestore db;

        Client(String name) {
            FirebaseOptions options = new FirebaseOptions.Builder()
                    .setProjectId(PROJECT)
                    .setApplicationId("1:123456789:android:0123456789abcdef")
                    .setApiKey("fake-key-for-local-emulator")
                    .build();
            app = FirebaseApp.initializeApp(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(), options, name);
            auth = FirebaseAuth.getInstance(app);
            auth.useEmulator("127.0.0.1", 9099);
            db = FirebaseFirestore.getInstance(app);
            db.useEmulator("127.0.0.1", 8080);
        }

        FirebaseUser register(String email) throws Exception {
            FirebaseUser user = await(auth.createUserWithEmailAndPassword(email, PASSWORD)).getUser();
            assertNotNull(user);
            return user;
        }

        @Override
        public void close() throws Exception {
            auth.signOut();
            try {
                await(db.terminate());
                await(db.clearPersistence());
            } finally {
                app.delete();
            }
        }
    }
}
