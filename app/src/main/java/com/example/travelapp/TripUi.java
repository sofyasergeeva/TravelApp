package com.example.travelapp;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.AppCompatEditText;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;

import java.util.Arrays;

final class TripUi {
    static LinearLayout page(AppCompatActivity activity, String title) {
        WindowCompat.enableEdgeToEdge(activity.getWindow());
        activity.setContentView(R.layout.activity_travel_page);
        TravelInsets.apply(activity.getWindow(), activity.findViewById(R.id.travel_page), true);
        activity.findViewById(R.id.travel_page_back).setOnClickListener(v -> activity.finish());
        ((TextView) activity.findViewById(R.id.travel_page_title)).setText(title);
        return activity.findViewById(R.id.travel_page_body);
    }

    static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    static LinearLayout panel(LinearLayout parent) {
        return panel(parent, R.drawable.travel_framed_panel);
    }

    static LinearLayout panel(LinearLayout parent, int background) {
        LinearLayout view = column(parent.getContext());
        int dp = size(parent.getContext(), R.dimen.space_16);
        view.setPadding(dp, dp, dp, dp);
        view.setBackgroundResource(background);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = size(parent.getContext(), R.dimen.space_12);
        parent.addView(view, lp);
        return view;
    }

    static TextView text(LinearLayout parent, String value, int appearance) {
        TextView view = new TextView(parent.getContext());
        view.setTextAppearance(appearance);
        view.setText(value);
        int gap = size(parent.getContext(), R.dimen.space_4);
        view.setPadding(0, gap, 0, gap);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    static TextView heading(LinearLayout parent, String value) {
        TextView text = text(parent, value, R.style.TextAppearance_TravelApp_ActivityTitle);
        ViewCompat.setAccessibilityHeading(text, true);
        return text;
    }

    static TextView button(LinearLayout parent, String label, boolean primary, Runnable click) {
        return action(parent, label, primary ? R.layout.item_travel_primary : R.layout.item_travel_action, click);
    }

    static TextView action(LinearLayout parent, String label, int layout, Runnable click) {
        TextView view = (TextView) LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
        view.setText(label);
        view.setOnClickListener(v -> click.run());
        parent.addView(view);
        return view;
    }

    static void link(View view, Runnable click) {
        view.setFocusable(true);
        view.setOnClickListener(v -> click.run());
        android.util.TypedValue value = new android.util.TypedValue();
        view.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        if (value.resourceId != 0) view.setForeground(ContextCompat.getDrawable(view.getContext(), value.resourceId));
    }

    static LinearLayout form(Context context) {
        LinearLayout view = column(context);
        int padding = size(context, R.dimen.space_20);
        view.setPadding(padding, 0, padding, size(context, R.dimen.space_12));
        return view;
    }

    static ScrollView scroll(LinearLayout form) {
        ScrollView scroll = new ScrollView(form.getContext());
        scroll.addView(form);
        return scroll;
    }

    static EditText field(LinearLayout form, String label, String value, int type, int maxLength) {
        Context context = form.getContext();
        AppCompatEditText input = new AppCompatEditText(context);
        input.setId(View.generateViewId());
        TextView title = text(form, label, R.style.TextAppearance_TravelApp_FormLabel);
        title.setLabelFor(input.getId());
        input.setTextAppearance(R.style.TextAppearance_TravelApp_Body);
        input.setInputType(type);
        input.setSingleLine((type & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(maxLength) });
        input.setText(value);
        input.setTextColor(ContextCompat.getColor(context, R.color.travel_ink));
        input.setBackgroundResource(R.drawable.travel_input);
        int pad = size(context, R.dimen.space_12);
        input.setPadding(pad, pad, pad, pad);
        input.setMinHeight(size(context, R.dimen.travel_touch_target));
        if ((type & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) input.setMinLines(3);
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(-1, -2);
        field.bottomMargin = size(context, R.dimen.space_12);
        form.addView(input, field);
        return input;
    }

    static Spinner choice(LinearLayout form, String label, String[] values, int selection) {
        Context context = form.getContext();
        Spinner spinner = new androidx.appcompat.widget.AppCompatSpinner(context);
        spinner.setId(View.generateViewId());
        if (!label.isEmpty()) text(form, label, R.style.TextAppearance_TravelApp_Label).setLabelFor(spinner.getId());
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context, R.layout.item_travel_choice, Arrays.asList(values));
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, Math.min(values.length - 1, selection)));
        spinner.setMinimumHeight(size(context, R.dimen.travel_touch_target));
        spinner.setBackgroundResource(R.drawable.travel_input);
        LinearLayout.LayoutParams choice = new LinearLayout.LayoutParams(-1, -2);
        choice.bottomMargin = size(context, R.dimen.space_12);
        form.addView(spinner, choice);
        return spinner;
    }

    interface Submit { boolean save(); }

    static void dialog(Context context, String title, LinearLayout form, Submit save) {
        AlertDialog dialog = alert(context).setTitle(title).setView(scroll(form))
                .setNegativeButton(R.string.journal_cancel, null).setPositiveButton(R.string.catalog_save, null).create();
        dialog.setOnShowListener(ignored -> {
            if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (save.save()) dialog.dismiss();
            });
        });
        form.setTag(dialog);
        dialog.show();
    }

    static void closeForm(LinearLayout form) {
        Object dialog = form.getTag();
        if (dialog instanceof AlertDialog) ((AlertDialog) dialog).dismiss();
    }

    static void confirm(Context context, String title, String action, Runnable accepted) {
        alert(context).setTitle(title).setNegativeButton(R.string.journal_cancel, null)
                .setPositiveButton(action, (dialog, button) -> accepted.run()).show();
    }

    static LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(parent.getContext());
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    static void weight(View view) {
        LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) view.getLayoutParams();
        layout.width = 0;
        layout.weight = 1;
        view.setLayoutParams(layout);
    }

    static void gap(LinearLayout parent, int dimension) {
        parent.addView(new android.widget.Space(parent.getContext()),
                new LinearLayout.LayoutParams(1, size(parent.getContext(), dimension)));
    }

    static View icon(LinearLayout row, int drawable, String label, Runnable click) {
        android.widget.ImageView view = new androidx.appcompat.widget.AppCompatImageView(row.getContext());
        int side = size(row.getContext(), label == null ? R.dimen.travel_icon_size : R.dimen.travel_touch_target);
        view.setImageResource(drawable);
        view.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        row.addView(view, new LinearLayout.LayoutParams(side, side));
        if (label == null) view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        else {
            view.setContentDescription(label);
            ViewCompat.setTooltipText(view, label);
            link(view, click);
            ViewCompat.setAccessibilityDelegate(view, new androidx.core.view.AccessibilityDelegateCompat() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,
                        androidx.core.view.accessibility.AccessibilityNodeInfoCompat info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.ImageButton");
                }
            });
        }
        return view;
    }

    static AlertDialog.Builder alert(Context context) {
        return new com.google.android.material.dialog.MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_TravelApp_Dialog);
    }

    static void confirmDanger(Context context, String title, String action, Runnable accepted) {
        AlertDialog confirm = alert(context).setTitle(title).setNegativeButton(R.string.journal_cancel, null)
                .setPositiveButton(action, (dialog, button) -> accepted.run()).show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ContextCompat.getColor(context, R.color.travel_error));
    }

    static boolean compact(Context context) {
        android.content.res.Configuration config = context.getResources().getConfiguration();
        return config.screenWidthDp < 350 || (config.screenWidthDp < 600 && config.fontScale > 1.3f);
    }

    static int size(Context context, int res) { return context.getResources().getDimensionPixelSize(res); }

    private TripUi() {}
}
