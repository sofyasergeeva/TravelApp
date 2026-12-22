package com.example.travelapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.Source;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class FirebaseCloudTest {
    private static final String PROJECT = "travelapp-sofya";

    @Test
    public void restoreSyncedDataAndDenyAccessFromAnotherAccount() throws Exception {
        requireCloudOptIn();
        String run = UUID.randomUUID().toString();
        try (Client a = new Client("cloud-a-" + run); Client b = new Client("cloud-b-" + run);
             Client fresh = new Client("cloud-fresh-" + run)) {
            a.register("travelapp-test-a-" + run + "@example.com");
            b.register("travelapp-test-b-" + run + "@example.com");
            DocumentReference favorite = a.db.document("users/" + a.uid() + "/favorites/kazan");
            try {
                await(favorite.set(Collections.singletonMap("addedAt", Timestamp.now())));
                assertTrue(await(favorite.get(Source.SERVER)).exists());

                DocumentReference foreign = b.db.document(favorite.getPath());
                assertDenied(foreign.get(Source.SERVER));
                assertDenied(foreign.update("addedAt", Timestamp.now()));
                assertDenied(foreign.delete());
                assertDenied(fresh.db.document(favorite.getPath()).get(Source.SERVER));

                Timestamp updated = new Timestamp(1790000000L, 0);
                await(a.db.disableNetwork());
                Task<Void> queued = favorite.update("addedAt", updated);
                DocumentSnapshot cached = await(favorite.get(Source.CACHE));
                assertEquals(updated, cached.getTimestamp("addedAt"));
                assertTrue(cached.getMetadata().hasPendingWrites());
                assertFalse(queued.isComplete());
                await(a.db.enableNetwork());
                await(queued);
                await(a.db.waitForPendingWrites());
                assertFalse(await(favorite.get(Source.SERVER)).getMetadata().hasPendingWrites());

                String uid = a.uid();
                a.auth.signOut();
                assertNull(a.auth.getCurrentUser());
                a.signIn(a.email, a.password);
                assertEquals(uid, a.uid());

                fresh.signIn(a.email, a.password);
                DocumentSnapshot restored =
                        await(fresh.db.document(favorite.getPath()).get(Source.SERVER));
                assertEquals(updated, restored.getTimestamp("addedAt"));
                assertFalse(restored.getMetadata().isFromCache());
            } finally {
                await(a.db.enableNetwork());
                await(favorite.delete());
            }
        }
    }

    @Test
    public void deliverAndConfirmVerificationEmail() throws Exception {
        requireCloudOptIn();
        String email = InstrumentationRegistry.getArguments().getString("firebaseSmokeEmail");
        assumeTrue("Requires an authorized, unused test mailbox", email != null && !email.isEmpty());
        try (Client client = new Client("cloud-email-" + UUID.randomUUID())) {
            FirebaseUser user = client.register(email);
            assertFalse(user.isEmailVerified());
            await(user.sendEmailVerification());
            Log.i("TravelAppFirebaseTest", "Verification email request accepted; waiting for confirmation.");
            long deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3);
            do {
                Thread.sleep(4000);
                await(user.reload());
                if (user.isEmailVerified()) {
                    await(user.getIdToken(true));
                    return;
                }
            } while (SystemClock.elapsedRealtime() < deadline);
            fail("Verification was not confirmed before the test timed out");
        }
    }

    private static void requireCloudOptIn() {
        assumeTrue("Cloud smoke test requires explicit opt-in",
                "true".equals(InstrumentationRegistry.getArguments().getString("firebaseCloudSmoke")));
        assertEquals(PROJECT, FirebaseApp.getInstance().getOptions().getProjectId());
    }

    private static <T> T await(Task<T> task) throws Exception {
        return Tasks.await(task, 30, TimeUnit.SECONDS);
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
        private final String password = UUID.randomUUID() + "Aa7!";
        private String email;
        private boolean created;

        Client(String name) {
            app = FirebaseApp.initializeApp(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    FirebaseApp.getInstance().getOptions(), name);
            auth = FirebaseAuth.getInstance(app);
            db = FirebaseFirestore.getInstance(app);
        }

        FirebaseUser register(String address) throws Exception {
            FirebaseUser user = await(auth.createUserWithEmailAndPassword(address, password)).getUser();
            assertNotNull(user);
            email = address;
            created = true;
            return user;
        }

        void signIn(String address, String credential) throws Exception {
            await(auth.signInWithEmailAndPassword(address, credential));
        }

        String uid() {
            FirebaseUser user = auth.getCurrentUser();
            assertNotNull(user);
            return user.getUid();
        }

        @Override
        public void close() throws Exception {
            try {
                if (created) {
                    if (auth.getCurrentUser() == null) {
                        signIn(email, password);
                    }
                    await(auth.getCurrentUser().delete());
                }
            } finally {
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
}
