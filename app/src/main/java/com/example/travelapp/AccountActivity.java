package com.example.travelapp;

import android.os.Bundle;
import android.text.method.PasswordTransformationMethod;
import android.util.Patterns;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.android.material.button.MaterialButton;
import com.google.firebase.FirebaseNetworkException;
import com.google.firebase.FirebaseTooManyRequestsException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.Source;

public class AccountActivity extends AppCompatActivity {
    static final String EXTRA_START = "account.start";
    static final String START_REGISTER = "register";
    static final String START_CONTINUE = "continue";
    private static final String STATE_MODE = "account.mode";

    private enum Mode { LOGIN, REGISTER, VERIFY, RESET, RESET_SENT, HANDLE }

    private FirebaseAuth auth;
    private Mode mode;
    private EditText email;
    private EditText password;
    private EditText repeatPassword;
    private EditText handle;
    private TextView title;
    private TextView description;
    private TextView help;
    private TextView feedback;
    private MaterialButton primary;
    private MaterialButton secondary;
    private MaterialButton auxiliary;
    private boolean busy;
    private final FirebaseAuth.AuthStateListener authState = ignored -> {
        if (!busy && auth.getCurrentUser() != null
                && (mode == Mode.LOGIN || mode == Mode.REGISTER)) {
            continueAccount();
        } else if (!busy && auth.getCurrentUser() == null
                && (mode == Mode.VERIFY || mode == Mode.HANDLE)) {
            show(Mode.LOGIN);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_account);
        TravelInsets.apply(getWindow(), findViewById(R.id.account_root), true);
        auth = FirebaseAuth.getInstance();
        auth.setLanguageCode("ru");
        email = findViewById(R.id.auth_email);
        password = findViewById(R.id.auth_password);
        repeatPassword = findViewById(R.id.auth_repeat_password);
        handle = findViewById(R.id.auth_handle);
        title = findViewById(R.id.auth_title);
        description = findViewById(R.id.auth_description);
        help = findViewById(R.id.auth_help);
        feedback = findViewById(R.id.auth_feedback);
        primary = findViewById(R.id.auth_primary);
        secondary = findViewById(R.id.auth_secondary);
        auxiliary = findViewById(R.id.auth_aux);
        primary.setOnClickListener(v -> submit());
        secondary.setOnClickListener(v -> secondaryAction());
        auxiliary.setOnClickListener(v -> show(Mode.RESET));
        findViewById(R.id.account_back).setOnClickListener(v -> navigateBack());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                navigateBack();
            }
        });
        for (EditText field : new EditText[]{email, password, repeatPassword, handle}) {
            field.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE && action != EditorInfo.IME_ACTION_NEXT) {
                    return false;
                }
                if (action == EditorInfo.IME_ACTION_NEXT) {
                    (view == email ? password : repeatPassword).requestFocus();
                } else {
                    submit();
                }
                return true;
            });
        }
        String start = getIntent().getStringExtra(EXTRA_START);
        if (state != null) {
            show(Mode.valueOf(state.getString(STATE_MODE, Mode.LOGIN.name())));
        } else if (START_CONTINUE.equals(start) && auth.getCurrentUser() != null) {
            show(Mode.VERIFY);
            continueAccount();
        } else {
            show(START_REGISTER.equals(start) ? Mode.REGISTER : Mode.LOGIN);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        auth.addAuthStateListener(authState);
    }

    @Override
    protected void onStop() {
        auth.removeAuthStateListener(authState);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putString(STATE_MODE, mode.name());
        super.onSaveInstanceState(outState);
    }

    private void show(Mode next) {
        mode = next;
        FirebaseUser user = auth.getCurrentUser();
        boolean credentials = next == Mode.LOGIN || next == Mode.REGISTER;
        showIf(R.id.auth_email_group, credentials || next == Mode.RESET);
        showIf(R.id.auth_field_gap, credentials);
        showIf(R.id.auth_password_group, credentials);
        showIf(R.id.auth_repeat_password_group, next == Mode.REGISTER);
        showIf(R.id.auth_handle_group, next == Mode.HANDLE);
        email.setImeOptions(credentials ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE);
        password.setImeOptions(next == Mode.REGISTER ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE);
        password.setTransformationMethod(PasswordTransformationMethod.getInstance());
        if (next != Mode.REGISTER) {
            repeatPassword.setTransformationMethod(PasswordTransformationMethod.getInstance());
            repeatPassword.setText("");
        }
        if (!credentials) {
            password.setText("");
        }
        email.setError(null);
        handle.setError(null);
        auxiliary.setVisibility(next == Mode.LOGIN ? View.VISIBLE : View.GONE);
        feedback.setVisibility(View.GONE);
        description.setVisibility(View.GONE);
        help.setVisibility(View.GONE);
        secondary.setVisibility(View.VISIBLE);
        switch (next) {
            case LOGIN:
                headings(R.string.auth_login_title, R.string.auth_login, R.string.auth_register);
                break;
            case REGISTER:
                headings(R.string.auth_register_title, R.string.auth_register_title, R.string.auth_have_account);
                showText(help, R.string.auth_password_length);
                break;
            case VERIFY:
                headings(R.string.auth_check_mail, R.string.auth_verify_check, R.string.auth_verify_resend);
                description.setText(getString(R.string.auth_verify_info, user == null ? "" : user.getEmail()));
                description.setVisibility(View.VISIBLE);
                break;
            case RESET:
                headings(R.string.auth_reset_title, R.string.auth_send_link, R.string.auth_back_login);
                showText(description, R.string.auth_reset_hint);
                break;
            case RESET_SENT:
                headings(R.string.auth_check_mail, R.string.auth_back_login, 0);
                showText(description, R.string.auth_reset_sent);
                break;
            case HANDLE:
                headings(R.string.auth_handle_title, R.string.auth_handle_social, 0);
                showText(description, R.string.auth_handle_info);
                showText(help, R.string.auth_handle_format);
                break;
        }
    }

    private void headings(int titleId, int primaryId, int secondaryId) {
        title.setText(titleId);
        primary.setText(primaryId);
        if (secondaryId != 0) {
            secondary.setText(secondaryId);
        } else {
            secondary.setVisibility(View.GONE);
        }
    }

    private void navigateBack() {
        if (busy) {
            return;
        }
        if (mode == Mode.REGISTER || mode == Mode.RESET || mode == Mode.RESET_SENT) {
            password.setText("");
            show(Mode.LOGIN);
        } else {
            finish();
        }
    }

    private void secondaryAction() {
        switch (mode) {
            case LOGIN:
                password.setText("");
                show(Mode.REGISTER);
                break;
            case REGISTER:
            case RESET:
                password.setText("");
                show(Mode.LOGIN);
                break;
            case VERIFY:
                FirebaseUser user = auth.getCurrentUser();
                if (user != null) {
                    setBusy(true);
                    user.sendEmailVerification().addOnCompleteListener(result -> {
                        if (!endBusy()) return;
                        if (result.isSuccessful()) {
                            report(R.string.auth_verify_sent, false);
                        } else {
                            report(errorMessage(result.getException()), true);
                        }
                    });
                }
                break;
            default:
                break;
        }
    }

    private void submit() {
        if (busy) {
            return;
        }
        switch (mode) {
            case LOGIN:
            case REGISTER:
                signInOrRegister();
                break;
            case RESET:
                resetPassword();
                break;
            case RESET_SENT:
                show(Mode.LOGIN);
                break;
            case VERIFY:
                refreshVerification();
                break;
            case HANDLE:
                saveHandle();
                break;
        }
    }

    private void signInOrRegister() {
        String address = validatedEmail();
        if (address == null) return;
        String secret = password.getText().toString();
        boolean registration = mode == Mode.REGISTER;
        if (secret.isEmpty() || (registration && secret.length() < 8)) {
            password.requestFocus();
            report(secret.isEmpty() ? R.string.auth_empty_password : R.string.auth_password_length, true);
            return;
        }
        if (registration && !secret.contentEquals(repeatPassword.getText())) {
            repeatPassword.requestFocus();
            report(R.string.auth_password_mismatch, true);
            return;
        }
        setBusy(true);
        if (registration) {
            auth.createUserWithEmailAndPassword(address, secret)
                    .onSuccessTask(result -> {
                        FirebaseUser user = result.getUser();
                        return user == null ? Tasks.forException(new IllegalStateException()) : user.sendEmailVerification();
                    })
                    .addOnCompleteListener(result -> {
                        if (!endBusy()) return;
                        password.setText("");
                        if (auth.getCurrentUser() != null) {
                            show(Mode.VERIFY);
                            report(result.isSuccessful() ? R.string.auth_verify_sent
                                    : errorMessage(result.getException()), !result.isSuccessful());
                        } else {
                            report(errorMessage(result.getException()), true);
                        }
                    });
        } else {
            auth.signInWithEmailAndPassword(address, secret).addOnCompleteListener(result -> {
                if (!endBusy()) return;
                if (result.isSuccessful()) {
                    password.setText("");
                    continueAccount();
                } else {
                    report(errorMessage(result.getException()), true);
                }
            });
        }
    }

    private void resetPassword() {
        String address = validatedEmail();
        if (address == null) return;
        setBusy(true);
        auth.sendPasswordResetEmail(address).addOnCompleteListener(result -> {
            if (!endBusy()) return;
            if (result.isSuccessful() || result.getException() instanceof FirebaseAuthInvalidUserException) {
                show(Mode.RESET_SENT);
            } else {
                report(errorMessage(result.getException()), true);
            }
        });
    }

    private void refreshVerification() {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null) {
            show(Mode.LOGIN);
            return;
        }
        setBusy(true);
        user.reload().onSuccessTask(ignored -> user.isEmailVerified()
                ? user.getIdToken(true) : Tasks.forResult(null))
                .addOnCompleteListener(result -> {
                    if (!endBusy()) return;
                    if (!result.isSuccessful()) {
                        report(errorMessage(result.getException()), true);
                    } else if (user.isEmailVerified()) {
                        continueAccount();
                    } else {
                        report(R.string.auth_verify_wait, true);
                    }
                });
    }

    private void continueAccount() {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null) {
            show(Mode.LOGIN);
        } else if (!user.isEmailVerified()) {
            show(Mode.VERIFY);
        } else {
            setBusy(true);
            AccountProfile.document(user.getUid()).get(Source.SERVER).addOnCompleteListener(result -> {
                if (!endBusy()) return;
                if (!result.isSuccessful() || result.getResult().exists()) {
                    // The profile screen owns cached reads, offline feedback and retries.
                    finish();
                } else {
                    show(Mode.HANDLE);
                }
            });
        }
    }

    private void saveHandle() {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null || !user.isEmailVerified()) {
            continueAccount();
            return;
        }
        String value = AccountProfile.normalizeHandle(handle.getText().toString());
        if (!AccountProfile.validHandle(value)) {
            fieldError(handle, R.string.auth_handle_format);
            return;
        }
        setBusy(true);
        AccountProfile.reserveHandle(user.getUid(), value).addOnCompleteListener(result -> {
            if (!endBusy()) return;
            if (result.isSuccessful()) {
                finish();
            } else if (result.getException() instanceof FirebaseFirestoreException
                    && ((FirebaseFirestoreException) result.getException()).getCode()
                    == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                fieldError(handle, R.string.auth_handle_unavailable);
            } else {
                report(errorMessage(result.getException()), true);
            }
        });
    }

    private String validatedEmail() {
        String value = email.getText().toString().trim();
        if (value.length() > 254 || !Patterns.EMAIL_ADDRESS.matcher(value).matches()) {
            fieldError(email, R.string.auth_invalid_email);
            return null;
        }
        return value;
    }

    private void fieldError(EditText field, int message) {
        field.requestFocus();
        field.setError(getString(message));
        report(message, true);
    }

    private void setBusy(boolean value) {
        busy = value;
        showIf(R.id.auth_progress, value);
        primary.setEnabled(!value);
        secondary.setEnabled(!value);
        auxiliary.setEnabled(!value);
        email.setEnabled(!value);
        findViewById(R.id.auth_password_input).setEnabled(!value);
        findViewById(R.id.auth_repeat_password_input).setEnabled(!value);
        handle.setEnabled(!value);
        findViewById(R.id.account_back).setEnabled(!value);
        if (value) {
            feedback.setVisibility(View.GONE);
            WindowCompat.getInsetsController(getWindow(), email).hide(WindowInsetsCompat.Type.ime());
        }
    }

    private boolean endBusy() {
        if (isFinishing() || isDestroyed()) return false;
        setBusy(false);
        return true;
    }

    private void showIf(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void showText(TextView view, int id) {
        view.setText(id);
        view.setVisibility(View.VISIBLE);
    }

    private void report(int id, boolean error) {
        feedback.setTextColor(ContextCompat.getColor(this, error ? R.color.travel_error : R.color.travel_brand_dark));
        showText(feedback, id);
    }

    private static int errorMessage(Exception error) {
        if (error instanceof FirebaseNetworkException) return R.string.auth_offline;
        if (error instanceof FirebaseTooManyRequestsException) return R.string.auth_rate_limited;
        if (error instanceof FirebaseFirestoreException
                && ((FirebaseFirestoreException) error).getCode()
                == FirebaseFirestoreException.Code.UNAVAILABLE) return R.string.auth_offline;
        if (error instanceof FirebaseAuthException) {
            switch (((FirebaseAuthException) error).getErrorCode()) {
                case "ERROR_INVALID_CREDENTIAL":
                case "ERROR_INVALID_LOGIN_CREDENTIALS":
                case "ERROR_WRONG_PASSWORD":
                case "ERROR_USER_NOT_FOUND":
                case "ERROR_USER_DISABLED":
                    return R.string.auth_bad_credentials;
                case "ERROR_EMAIL_ALREADY_IN_USE":
                    return R.string.auth_email_in_use;
                case "ERROR_WEAK_PASSWORD":
                    return R.string.auth_weak_password;
                case "ERROR_TOO_MANY_REQUESTS":
                    return R.string.auth_rate_limited;
                default:
                    break;
            }
        }
        return R.string.auth_failed;
    }
}
