package org.budgetplanner.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PICK_DATA = 501;
    private static final int TEAL = 0xff187563, DARK = 0xff193a40, INK = 0xff172b38,
            MUTED = 0xff61757c, BG = 0xfff3f6f8, MINT = 0xffe1f0e9, BORDER = 0xffd5e0e3,
            WHITE = Color.WHITE, RED = 0xffa43f42;
    private static final String DATA_KEY = "budget-working", BASE_KEY = "budget-base", URI_KEY = "budget-uri";
    private static final String[] FONTS = {
            "Segoe UI","Arial","Calibri","Aptos","Verdana","Tahoma","Georgia","Times New Roman","Consolas",
            "Baskerville Old Face","Blackadder ITC","Bookman Old Style","Bradley Hand ITC","Brush Script MT",
            "Comic Sans MS","Cooper Black","Curlz MT","Edwardian Script ITC","Gabriola","Garamond","Harrington",
            "Ink Free","Kristen ITC","Lucida Calligraphy","Monotype Corsiva","Old English Text MT","Papyrus","Pristina",
            "Segoe Print","Segoe Script","Viner Hand ITC","Vivaldi"
    };

    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<String, Typeface> fonts = new HashMap<>();
    private AppUpdates updates;
    private JSONObject data, base, conflict;
    private Uri driveUri;
    private String page = "bills";
    private boolean syncing, resumed, linking;
    private int dialogs, generation, scrollDirection;
    private String status = "Connect Google Drive";
    private ScrollView scroll;
    private TextView statusView;
    private LinearLayout root;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (resumed) {
                sync(false);
                handler.postDelayed(this, 6000);
            }
        }
    };
    private final Runnable delayedSync = () -> sync(false);
    private final Runnable scrollDrag = new Runnable() {
        @Override public void run() {
            if (scroll != null && scrollDirection != 0) {
                scroll.scrollBy(0, dp(13) * scrollDirection);
                handler.postDelayed(this, 45);
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR |
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        prefs = getSharedPreferences("budget-planner", MODE_PRIVATE);
        updates = new AppUpdates(this, prefs, io);
        page = prefs.getString("page", "bills");
        if (!page.equals("bills") && !page.equals("income")) page = "bills";
        try {
            String saved = prefs.getString(DATA_KEY, null), known = prefs.getString(BASE_KEY, null);
            if (saved != null) data = BudgetData.parse(saved);
            if (known != null) base = BudgetData.parse(known);
        } catch (Exception error) { status = "Could not read saved budget. Reconnect Drive."; }
        String uri = prefs.getString(URI_KEY, null);
        driveUri = uri == null ? null : Uri.parse(uri);
        if (data != null) status = pending() ? "Phone edits saved • waiting for Drive" : "Saved on phone";
        render(false);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        io.shutdown();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        render(true);
    }

    private boolean pending() { return data != null && !BudgetData.same(data, base); }

    private boolean store(JSONObject local, JSONObject known, Uri uri) {
        SharedPreferences.Editor edit = prefs.edit();
        if (local == null) edit.remove(DATA_KEY); else edit.putString(DATA_KEY, local.toString());
        if (known == null) edit.remove(BASE_KEY); else edit.putString(BASE_KEY, known.toString());
        if (uri == null) edit.remove(URI_KEY); else edit.putString(URI_KEY, uri.toString());
        return edit.commit();
    }

    private void status(String message) {
        status = message;
        if (statusView != null) statusView.setText(message);
    }

    void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private void connectDrive() {
        if (syncing || linking) { toast("Drive synchronization is in progress."); return; }
        new AlertDialog.Builder(this).setTitle("Connect Budget Planner")
                .setMessage("In the file picker, choose Google Drive, choose your own Google account, and select your budget-data.json. Allow read and write access once to sync with your desktop.")
                .setPositiveButton("Choose Drive file", (d,w) -> {
                    try { DriveAccess.choose(this, PICK_DATA, true); }
                    catch (Exception error) { toast("Could not open file picker."); }
                }).setNegativeButton("Later", null).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (updates.result(request, result, intent)) return;
        if (request != PICK_DATA || result != RESULT_OK || intent == null || intent.getData() == null) return;
        final Uri selected = intent.getData();
        if (!DriveAccess.isDriveUri(selected)) { toast("Select budget-data.json inside Google Drive."); return; }
        try {
            int rights = intent.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(selected, rights);
        } catch (SecurityException ignored) {}
        if (!DriveAccess.hasGrant(getContentResolver(), selected, true)) {
            new AlertDialog.Builder(this).setTitle("Drive write access required")
                    .setMessage("Choose the original budget-data.json in Google Drive with read and write access. This connection is needed to save changes from the phone.")
                    .setPositiveButton("Try again", (d,w) -> connectDrive()).setNegativeButton("Later", null).show();
            return;
        }
        linking = true;
        status("Connecting to Drive…");
        io.execute(() -> {
            try {
                if (!"budget-data.json".equals(DriveAccess.fileName(getContentResolver(), selected)))
                    throw new IOException("Select budget-data.json in your Budget Planner folder.");
                JSONObject remote = DriveAccess.readBudget(getContentResolver(), selected);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    linking = false;
                    if (pending() && !BudgetData.same(base, remote) && !BudgetData.same(data, remote)) {
                        conflict = remote;
                        driveUri = selected;
                        if (!store(data, base, driveUri)) status("Could not save Drive connection");
                        else status("Both devices changed • tap Reload from Drive");
                        render(true);
                        return;
                    }
                    JSONObject next = pending() && BudgetData.same(base, remote) ? data : remote;
                    if (!store(next, remote, selected)) { status("Could not save Drive connection"); return; }
                    data = next;
                    base = remote;
                    driveUri = selected;
                    generation++;
                    conflict = null;
                    status(pending() ? "Phone edits saved • syncing" : "Connected to Google Drive");
                    render(false);
                    sync(false);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    linking = false;
                    if (isDestroyed()) return;
                    status("Could not connect to Drive");
                    new AlertDialog.Builder(this).setTitle("Drive connection failed")
                            .setMessage(String.valueOf(error.getMessage()))
                            .setPositiveButton("Choose file again", (d,w) -> connectDrive()).setNegativeButton("Close", null).show();
                });
            }
        });
    }

    private void reload() {
        if (conflict != null) { resolveConflict(); return; }
        if (!DriveAccess.hasGrant(getContentResolver(), driveUri, true)) { connectDrive(); return; }
        sync(true);
    }

    private void resolveConflict() {
        if (syncing || conflict == null) return;
        new AlertDialog.Builder(this).setTitle("Both devices have changes")
                .setMessage("Your phone edits are saved locally, and Drive has changed since the previous sync. Choose which copy you want to keep.")
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Use Drive copy", (d,w) -> confirm("Discard phone edits?",
                        "Reload the latest saved Drive budget and discard the pending phone changes.", () -> {
                            if (conflict == null) return;
                            if (!store(conflict, conflict, driveUri)) { status("Could not save budget"); return; }
                            data = base = conflict;
                            conflict = null;
                            generation++;
                            status("Reloaded from Drive");
                            render(true);
                            sync(false);
                        }))
                .setPositiveButton("Use phone copy", (d,w) -> confirm("Replace Drive copy?",
                        "Replace the changed Drive budget with the saved phone copy. This will discard the other device's conflicting changes.", () -> {
                            if (conflict == null) return;
                            if (!store(data, conflict, driveUri)) { status("Could not save budget"); return; }
                            base = conflict;
                            conflict = null;
                            generation++;
                            sync(true);
                        })).show();
    }

    private void sync(boolean report) {
        if (syncing || linking || (!report && dialogs > 0)) return;
        if (conflict != null) { if (report) resolveConflict(); return; }
        if (!DriveAccess.hasGrant(getContentResolver(), driveUri, true)) {
            if (report) connectDrive();
            else if (data != null) status("Saved on phone • reconnect Drive");
            return;
        }
        final JSONObject local, known;
        try {
            local = data == null ? null : BudgetData.parse(data.toString());
            known = base == null ? null : BudgetData.parse(base.toString());
        } catch (Exception e) { status("Could not read local budget"); return; }
        final Uri uri = driveUri;
        final int requestGeneration = generation;
        final boolean writing = local != null && !BudgetData.same(local, known);
        syncing = true;
        if (writing || report || data == null) status(writing ? "Syncing phone edits…" : "Checking Google Drive…");
        io.execute(() -> {
            try {
                JSONObject remote = DriveAccess.readBudget(getContentResolver(), uri);
                boolean conflictFound = false;
                boolean uploaded = false;
                if (writing) {
                    if (BudgetData.same(remote, local)) uploaded = true;
                    else if (!BudgetData.same(remote, known)) conflictFound = true;
                    else {
                        JSONObject latest = DriveAccess.readBudget(getContentResolver(), uri);
                        if (!BudgetData.same(latest, remote)) {
                            remote = latest;
                            conflictFound = true;
                        } else {
                            DriveAccess.writeBudget(getContentResolver(), uri, local);
                            JSONObject readBack = DriveAccess.readBudget(getContentResolver(), uri);
                            if (!BudgetData.same(readBack, local)) {
                                if (BudgetData.same(readBack, known))
                                    throw new IOException("Drive has not confirmed the save.");
                                remote = readBack;
                                conflictFound = true;
                            } else {
                                remote = readBack;
                                uploaded = true;
                            }
                        }
                    }
                }
                final JSONObject result = remote;
                final boolean collided = conflictFound, wrote = uploaded;
                runOnUiThread(() -> {
                    syncing = false;
                    if (isDestroyed() || requestGeneration != generation) return;
                    boolean editedDuringRead = !BudgetData.same(data, local);
                    if (collided || (!wrote && editedDuringRead && !BudgetData.same(result, known))) {
                        conflict = result;
                        status("Both devices changed • tap Reload from Drive");
                        if (report) resolveConflict();
                        return;
                    }
                    JSONObject next = editedDuringRead ? data : result;
                    boolean changed = !BudgetData.same(data, next);
                    if (!store(next, result, uri)) { status("Could not save phone cache • will retry"); return; }
                    data = next;
                    base = result;
                    status(pending() ? "Phone edits saved • waiting for Drive" : "Saved to Google Drive");
                    if (changed) render(true);
                    if (pending()) scheduleSync();
                    if (report && !pending()) toast("Budget is current.");
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    syncing = false;
                    if (isDestroyed()) return;
                    status(pending() ? "Phone edits saved • Drive sync pending" : "Drive unavailable • using saved budget");
                    if (report) new AlertDialog.Builder(this).setTitle("Drive sync pending")
                            .setMessage("Your phone copy is safe. " + String.valueOf(error.getMessage()))
                            .setNegativeButton("Close", null).setPositiveButton("Reconnect", (d,w) -> connectDrive()).show();
                });
            }
        });
    }

    private void scheduleSync() {
        handler.removeCallbacks(delayedSync);
        handler.postDelayed(delayedSync, 450);
    }

    private interface Mutation { boolean apply(JSONObject next) throws Exception; }

    private void mutate(Mutation change) {
        if (data == null) return;
        try {
            JSONObject next = BudgetData.parse(data.toString());
            if (!change.apply(next)) return;
            BudgetData.parse(next.toString());
            if (!store(next, base, driveUri)) throw new IOException("Could not save budget on phone.");
            data = next;
            status(conflict != null ? "Both devices changed • tap Reload from Drive" : "Phone edits saved • syncing");
            render(true);
            scheduleSync();
        } catch (Exception error) {
            new AlertDialog.Builder(this).setTitle("Could not change budget")
                    .setMessage(String.valueOf(error.getMessage())).setPositiveButton("OK", null).show();
        }
    }

    private int dp(float value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    private int size() { return data == null ? 10 : Math.max(9, Math.min(16, data.optJSONObject("settings").optInt("fontSize", 10))); }
    private String family() { return data == null ? "Segoe UI" : data.optJSONObject("settings").optString("font", "Segoe UI"); }

    private Typeface typeface(String family) {
        if (fonts.containsKey(family)) return fonts.get(family);
        String asset = null, androidFamily = "sans-serif";
        switch (family) {
            case "Calibri": case "Aptos": asset = "Carlito"; break;
            case "Segoe UI": androidFamily = "sans-serif"; break;
            case "Arial": case "Tahoma": androidFamily = "sans-serif-condensed"; break;
            case "Verdana": androidFamily = "sans-serif-medium"; break;
            case "Georgia": case "Bookman Old Style": asset = "Lora"; break;
            case "Times New Roman": androidFamily = "serif"; break;
            case "Consolas": asset = "DMMono"; break;
            case "Baskerville Old Face": asset = "PlayfairDisplay"; break;
            case "Garamond": case "Gabriola": case "Papyrus": asset = "CormorantGaramond"; break;
            case "Cooper Black": case "Harrington": case "Kristen ITC": asset = "Fraunces"; break;
            case "Comic Sans MS": case "Curlz MT": asset = "Nunito"; break;
            case "Ink Free": case "Bradley Hand ITC": case "Segoe Print": asset = "Caveat"; break;
            case "Old English Text MT": case "Blackadder ITC": asset = "BodoniModa"; break;
            default: androidFamily = "cursive"; break;
        }
        Typeface value;
        try { value = asset == null ? Typeface.create(androidFamily, Typeface.NORMAL) :
                Typeface.createFromAsset(getAssets(), "fonts/" + asset + ".ttf"); }
        catch (Exception e) { value = Typeface.DEFAULT; }
        fonts.put(family, value);
        return value;
    }

    private TextView text(String value, int extra, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size() + 4 + extra);
        view.setTypeface(typeface(family()), bold ? Typeface.BOLD : Typeface.NORMAL);
        return view;
    }

    private TextView amountText(long cents, int color) {
        String value = BudgetData.money(cents);
        TextView amount = text(value, 0, color, true);
        amount.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        amount.setPadding(dp(4), 0, 0, 0);
        // Script fonts can extend past their measured advance. Leave extra drawing
        // space at the end so the last digit is visible beside the row controls.
        int width = (int)Math.ceil(amount.getPaint().measureText(value));
        amount.setMinWidth(width + amount.getPaddingLeft() + dp(7));
        return amount;
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        if (stroke != 0) bg.setStroke(dp(1), stroke);
        return bg;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void add(LinearLayout layout, View view, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        layout.addView(view, lp);
    }

    private void grow(LinearLayout layout, View view) {
        layout.addView(view, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    private Button button(String name, int color, int foreground, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(name);
        button.setTextColor(foreground);
        button.setTextSize(size() + 3);
        button.setTypeface(typeface(family()), Typeface.BOLD);
        button.setMinHeight(dp(42));
        button.setMinimumHeight(dp(42));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), dp(5), dp(12), dp(5));
        button.setBackground(shape(color, 8, color == WHITE ? BORDER : 0));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void pad(View view, int n) { view.setPadding(dp(n), dp(n), dp(n), dp(n)); }

    private void render(boolean preserveScroll) {
        int previous = preserveScroll && scroll != null ? scroll.getScrollY() : 0;
        root = column();
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets system = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(system.left, system.top, system.right, system.bottom);
            } else v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();

        LinearLayout top = column();
        top.setPadding(dp(14), dp(10), dp(14), dp(8));
        top.setBackgroundColor(DARK);
        LinearLayout titleRow = horizontal();
        TextView title = text("Budget Planner", 5, WHITE, true);
        grow(titleRow, title);
        Button update = button("Update", MINT, DARK, () -> updates.check());
        update.setOnLongClickListener(v -> { updates.choose(); return true; });
        titleRow.addView(update);
        add(top, titleRow, 0);
        statusView = text(status, -1, 0xffcbe0dc, false);
        add(top, statusView, 4);
        LinearLayout actions = horizontal();
        Button reload = button("Reload from Drive", WHITE, DARK, this::reload);
        reload.setOnLongClickListener(v -> { connectDrive(); return true; });
        grow(actions, reload);
        View gap = new View(this);
        actions.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        grow(actions, button("Appearance", WHITE, DARK, this::appearance));
        add(top, actions, 8);
        add(root, top, 0);

        if (data == null) {
            scroll = null;
            LinearLayout panel = column();
            pad(panel, 24);
            TextView heading = text("Connect your budget", 6, INK, true);
            add(panel, heading, 14);
            add(panel, text("Open your private budget from Google Drive to start editing and syncing with your computer.", 0, MUTED, false), 12);
            add(panel, button("Connect Google Drive", TEAL, WHITE, this::connectDrive), 20);
            add(root, panel, 0);
            return;
        }

        LinearLayout tabs = horizontal();
        tabs.setPadding(dp(14), dp(10), dp(14), dp(4));
        grow(tabs, button("Bills", page.equals("bills") ? TEAL : WHITE, page.equals("bills") ? WHITE : DARK,
                () -> changePage("bills")));
        View spacer = new View(this);
        tabs.addView(spacer, new LinearLayout.LayoutParams(dp(8), 1));
        grow(tabs, button("Income", page.equals("income") ? TEAL : WHITE, page.equals("income") ? WHITE : DARK,
                () -> changePage("income")));
        add(root, tabs, 0);

        scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(14), dp(4), dp(14), dp(18));
        LinearLayout body = column();
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        try {
            JSONArray groups = BudgetData.groups(data, page);
            LinearLayout summary = column();
            pad(summary, 14);
            summary.setBackground(shape(MINT, 12, 0xffbeddd1));
            boolean bills = page.equals("bills");
            add(summary, text(bills ? "Total Bills" : "Total Income", 0, TEAL, true), 0);
            add(summary, text(BudgetData.money(BudgetData.pageTotal(groups)), 11, DARK, true), 3);
            if (page.equals("bills")) {
                for (Map.Entry<String, Long> entry : BudgetData.accountTotals(groups).entrySet()) {
                    LinearLayout line = horizontal();
                    grow(line, text(entry.getKey(), 0, DARK, false));
                    line.addView(amountText(entry.getValue(), DARK));
                    add(summary, line, 4);
                }
            }
            add(body, summary, 4);
            add(body, button("+ Add category", TEAL, WHITE, () -> groupDialog(null)), 10);
            for (JSONObject group : BudgetData.objects(groups)) add(body, groupCard(group), 8);
            if (groups.length() == 0) add(body, text("Add your first category.", 0, MUTED, false), 18);
        } catch (Exception error) {
            add(body, text("Could not display budget: " + error.getMessage(), 0, RED, false), 10);
        }
        if (previous > 0) scroll.post(() -> { if (scroll != null) scroll.scrollTo(0, previous); });
    }

    private void changePage(String next) {
        if (page.equals(next)) return;
        page = next;
        prefs.edit().putString("page", page).apply();
        render(false);
    }

    private LinearLayout groupCard(JSONObject group) throws Exception {
        String groupId = group.getString("id");
        LinearLayout outer = column();
        View above = marker(), below = marker();
        add(outer, above, 0);
        LinearLayout card = column();
        pad(card, 10);
        card.setBackground(shape(WHITE, 12, BORDER));
        LinearLayout header = horizontal();
        header.addView(grip(new DragItem(true, groupId, null, page),
                group.optString("name")), new LinearLayout.LayoutParams(dp(34), dp(48)));
        LinearLayout details = column();
        TextView title = text(group.getString("name"), 2, INK, true);
        title.setContentDescription("Rename category " + group.getString("name"));
        title.setOnClickListener(v -> groupDialog(groupId));
        add(details, title, 0);
        add(details, text(BudgetData.money(BudgetData.groupTotal(group)), 1, TEAL, true), 3);
        CheckBox exclude = new CheckBox(this);
        exclude.setText(page.equals("bills") ? "Exclude from Total Bills" : "Exclude from Total Income");
        exclude.setTextColor(INK);
        exclude.setTextSize(size() + 3);
        exclude.setTypeface(typeface(family()));
        exclude.setButtonTintList(ColorStateList.valueOf(TEAL));
        exclude.setChecked(group.optBoolean("excludeFromTotal"));
        exclude.setOnCheckedChangeListener((button, checked) -> mutate(next -> {
            JSONObject category = findGroup(next, groupId);
            if (category == null || category.optBoolean("excludeFromTotal") == checked) return false;
            category.put("excludeFromTotal", checked);
            return true;
        }));
        add(details, exclude, 2);
        grow(header, details);
        header.addView(deleteButton("Delete category", () -> deleteGroup(groupId)));
        add(card, header, 0);
        add(card, button("+ Add entry", MINT, DARK, () -> entryDialog(groupId, null)), 7);
        JSONArray entries = group.getJSONArray("rows");
        for (JSONObject entry : BudgetData.objects(entries)) add(card, entryRow(groupId, entry), 4);
        if (entries.length() == 0) {
            TextView empty = text("No entries yet. Add one or drag one here.", -1, MUTED, false);
            pad(empty, 9);
            add(card, empty, 3);
        }
        add(outer, card, 0);
        add(outer, below, 0);
        dropTarget(outer, above, below, groupId, null);
        return outer;
    }

    private LinearLayout entryRow(String groupId, JSONObject entry) throws Exception {
        String rowId = entry.getString("id"), name = entry.optString("name");
        LinearLayout outer = column();
        View above = marker(), below = marker();
        add(outer, above, 0);
        LinearLayout line = horizontal();
        int color = parseColor(entry.optString("color"));
        line.setBackground(shape(readableColor(color), 7, BORDER));
        line.setPadding(dp(3), dp(4), dp(3), dp(4));
        line.addView(grip(new DragItem(false, groupId, rowId, page),
                        (name.isEmpty() ? "New entry" : name) + "  " + BudgetData.money(entry.getLong("amountCents"))),
                new LinearLayout.LayoutParams(dp(32), dp(54)));

        LinearLayout details = column();
        LinearLayout first = horizontal();
        grow(first, text(name.isEmpty() ? "New entry" : name, 0, Color.BLACK, true));
        first.addView(amountText(entry.getLong("amountCents"), Color.BLACK));
        add(details, first, 0);
        String method = page.equals("bills") ? entry.optString("method") : "";
        String due = entry.optString("due");
        String note = method;
        if (!due.isEmpty()) note += (note.isEmpty() ? "" : "  •  ") + (page.equals("bills") ? "Due " : "Received ") + due;
        if (!note.isEmpty()) add(details, text(note, -1, Color.BLACK, false), 3);
        details.setPadding(dp(2), dp(5), dp(2), dp(5));
        details.setOnClickListener(v -> entryDialog(groupId, rowId));
        details.setContentDescription("Edit " + name + ", " + BudgetData.money(entry.optLong("amountCents")));
        grow(line, details);
        TextView swatch = text("●", 2, Color.BLACK, true);
        swatch.setGravity(Gravity.CENTER);
        swatch.setBackground(shape(color, 7, 0xff9cb3ad));
        swatch.setContentDescription("Choose color for " + name);
        swatch.setOnClickListener(v -> chooseColor(color, chosen -> mutate(next -> {
            JSONObject row = findRow(next, groupId, rowId);
            if (row == null) return false;
            row.put("color", hex(chosen));
            return true;
        })));
        LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(dp(36), dp(36));
        swatchParams.setMargins(dp(4), 0, 0, 0);
        line.addView(swatch, swatchParams);
        line.addView(deleteButton("Delete line " + name, () -> deleteRow(groupId, rowId)));
        add(outer, line, 0);
        add(outer, below, 0);
        dropTarget(outer, above, below, groupId, rowId);
        return outer;
    }

    private Button deleteButton(String description, Runnable action) {
        Button delete = button("×", WHITE, RED, action);
        delete.setContentDescription(description);
        delete.setTextSize(size() + 12);
        delete.setPadding(dp(6), 0, dp(6), 0);
        delete.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        return delete;
    }

    private JSONObject findGroup(JSONObject value, String id) throws Exception {
        return BudgetData.find(BudgetData.groups(value, page), id);
    }

    private JSONObject findRow(JSONObject value, String groupId, String rowId) throws Exception {
        JSONObject group = findGroup(value, groupId);
        return group == null ? null : BudgetData.find(group.getJSONArray("rows"), rowId);
    }

    private void confirm(String title, String message, Runnable yes) {
        AlertDialog prompt = new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("No", null).setPositiveButton("Yes", (d,w) -> yes.run()).create();
        showTracked(prompt);
        prompt.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private void deleteGroup(String id) {
        try {
            JSONObject group = findGroup(data, id);
            if (group == null) return;
            confirm("Delete category", "Are you sure you want to delete the category “" + group.getString("name") +
                    "” and its " + group.getJSONArray("rows").length() + " entries?",
                    () -> mutate(next -> BudgetData.delete(BudgetData.groups(next, page), id)));
        } catch (Exception e) { toast("Category unavailable."); }
    }

    private void deleteRow(String groupId, String rowId) {
        try {
            JSONObject row = findRow(data, groupId, rowId);
            if (row == null) return;
            confirm("Delete line", "Are you sure you want to delete the line “" + row.optString("name") + "”?",
                    () -> mutate(next -> {
                        JSONObject group = findGroup(next, groupId);
                        return group != null && BudgetData.delete(group.getJSONArray("rows"), rowId);
                    }));
        } catch (Exception e) { toast("Entry unavailable."); }
    }

    private void showTracked(AlertDialog dialog) {
        dialogs++;
        dialog.setOnDismissListener(d -> {
            dialogs = Math.max(0, dialogs - 1);
            if (pending()) scheduleSync();
        });
        dialog.show();
    }

    private EditText field(LinearLayout panel, String label, String initial, int inputType) {
        add(panel, text(label, -1, MUTED, true), 9);
        EditText edit = new EditText(this);
        edit.setText(initial);
        edit.setTextSize(size() + 5);
        edit.setTypeface(typeface(family()));
        edit.setTextColor(Color.BLACK);
        edit.setHintTextColor(MUTED);
        edit.setSelectAllOnFocus(false);
        edit.setSingleLine(true);
        edit.setInputType(inputType);
        edit.setTypeface(typeface(family()));
        edit.setBackgroundTintList(ColorStateList.valueOf(TEAL));
        add(panel, edit, 0);
        return edit;
    }

    private LinearLayout form() {
        LinearLayout panel = column();
        panel.setPadding(dp(20), dp(2), dp(20), dp(12));
        return panel;
    }

    private ScrollView formScroll(LinearLayout panel) {
        ScrollView view = new ScrollView(this);
        view.addView(panel);
        return view;
    }

    private void groupDialog(String id) {
        try {
            JSONObject found = id == null ? null : findGroup(data, id);
            if (id != null && found == null) return;
            LinearLayout panel = form();
            EditText name = field(panel, "Category name", found == null ? "" : found.getString("name"),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(id == null ? "Add category" : "Rename category")
                    .setView(formScroll(panel)).setNegativeButton("Cancel", null).setPositiveButton("Done", null).create();
            showTracked(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = name.getText().toString().trim();
                if (value.isEmpty()) { name.setError("Enter a category name"); return; }
                mutate(next -> {
                    if (id == null) { BudgetData.groups(next, page).put(BudgetData.newGroup(value)); return true; }
                    JSONObject group = findGroup(next, id);
                    if (group == null) return false;
                    if (value.equals(group.getString("name"))) return false;
                    group.put("name", value);
                    return true;
                });
                dialog.dismiss();
            });
        } catch (Exception e) { toast("Category unavailable."); }
    }

    private void entryDialog(String groupId, String rowId) {
        try {
            JSONObject existing = rowId == null ? BudgetData.newRow() : findRow(data, groupId, rowId);
            if (existing == null) return;
            LinearLayout panel = form();
            boolean bill = page.equals("bills");
            EditText name = field(panel, bill ? "Name" : "Source", existing.optString("name"),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            EditText amount = field(panel, "Amount ($)", BigDecimal.valueOf(existing.optLong("amountCents"), 2).toPlainString(),
                    InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            EditText method = bill ? field(panel, "Payment method", existing.optString("method"),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS) : null;
            if (method != null) method.setHint("Checking Auto, Spending, Visa Online");
            EditText due = field(panel, bill ? "Due" : "Received", existing.optString("due"),
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            due.setHint("Day, month, or schedule");
            int[] currentColor = {parseColor(existing.optString("color"))};
            Button color = button("Choose color", readableColor(currentColor[0]), Color.BLACK, () -> {});
            color.setOnClickListener(v -> chooseColor(currentColor[0], selected -> {
                currentColor[0] = selected;
                color.setBackground(shape(readableColor(selected), 8, BORDER));
            }));
            add(panel, color, 12);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(rowId == null ? "Add entry" : "Edit entry")
                    .setView(formScroll(panel)).setNegativeButton("Cancel", null).setPositiveButton("Done", null).create();
            showTracked(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String label = name.getText().toString().trim();
                if (label.isEmpty()) { name.setError("Enter a name"); return; }
                final long cents;
                try { cents = BudgetData.amount(amount.getText().toString()); }
                catch (Exception error) { amount.setError("Enter a valid nonnegative amount"); return; }
                mutate(next -> {
                    JSONObject group = findGroup(next, groupId);
                    if (group == null) return false;
                    JSONObject entry = rowId == null ? BudgetData.newRow() : BudgetData.find(group.getJSONArray("rows"), rowId);
                    if (entry == null) return false;
                    entry.put("name", label).put("amountCents", cents)
                            .put("due", due.getText().toString().trim()).put("color", hex(currentColor[0]));
                    if (method != null) entry.put("method", method.getText().toString().trim());
                    if (rowId == null) group.getJSONArray("rows").put(entry);
                    return true;
                });
                dialog.dismiss();
            });
        } catch (Exception e) { toast("Entry unavailable."); }
    }

    private static int parseColor(String value) {
        try { return value != null && value.matches("#[0-9a-fA-F]{6}") ? Color.parseColor(value) : Color.WHITE; }
        catch (Exception ignored) { return Color.WHITE; }
    }

    private static String hex(int color) { return String.format(java.util.Locale.US, "#%06x", color & 0xffffff); }

    private static int readableColor(int color) {
        double brightness = .2126 * Color.red(color) + .7152 * Color.green(color) + .0722 * Color.blue(color);
        if (brightness >= 145) return color;
        return Color.rgb((int)(Color.red(color)*.4+153), (int)(Color.green(color)*.4+153),
                (int)(Color.blue(color)*.4+153));
    }

    private interface ColorChoice { void picked(int color); }

    private void chooseColor(int initial, ColorChoice callback) {
        LinearLayout panel = form();
        EditText custom = field(panel, "Custom color (hex)", hex(initial), InputType.TYPE_CLASS_TEXT);
        String[] palette = {"#ffffff","#f6d4db","#f5c9b4","#fde6a8","#e9d6a8","#d8edc9","#bfe5dc","#cde3fa","#ded4f3","#dbe1e7","#e0bbb2","#6ca9ad"};
        for (int i = 0; i < palette.length; i += 4) {
            LinearLayout row = horizontal();
            for (int j = i; j < i + 4; j++) {
                final String value = palette[j];
                Button swatch = button("●", parseColor(value), Color.BLACK, () -> custom.setText(value));
                swatch.setContentDescription("Color " + value);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                row.addView(swatch, lp);
            }
            add(panel, row, 2);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Row color").setView(panel)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create();
        showTracked(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = custom.getText().toString().trim();
            if (!value.startsWith("#")) value = "#" + value;
            if (!value.matches("#[0-9a-fA-F]{6}")) { custom.setError("Use six hex digits"); return; }
            callback.picked(parseColor(value));
            dialog.dismiss();
        });
    }

    private void appearance() {
        if (data == null) { toast("Connect your budget first."); return; }
        LinearLayout panel = form();
        add(panel, text("Font family", 0, MUTED, true), 6);
        Spinner picker = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, FONTS) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView)super.getView(position, convertView, parent);
                view.setTypeface(typeface(FONTS[position])); view.setTextColor(INK); view.setTextSize(size()+5);
                return view;
            }
            @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView)super.getDropDownView(position, convertView, parent);
                view.setTypeface(typeface(FONTS[position])); view.setTextColor(INK); view.setTextSize(size()+5);
                view.setMinHeight(dp(44));
                return view;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        picker.setSelection(Math.max(0, Arrays.asList(FONTS).indexOf(family())));
        add(panel, picker, 6);
        add(panel, text("Desktop fonts use similar mobile typefaces when the original font is unavailable on Android.", -2, MUTED, false), 6);
        add(panel, text("Font size", 0, MUTED, true), 12);
        LinearLayout sizeControls = horizontal();
        TextView value = text(size() + " pt", 2, INK, true);
        value.setGravity(Gravity.CENTER);
        sizeControls.addView(button("−", MINT, DARK, () -> modifySize(-1, value)));
        grow(sizeControls, value);
        sizeControls.addView(button("+", MINT, DARK, () -> modifySize(1, value)));
        add(panel, sizeControls, 6);
        picker.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                String chosen = FONTS[position];
                if (!chosen.equals(family())) mutate(next -> {
                    next.getJSONObject("settings").put("font", chosen);
                    return true;
                });
                value.setTypeface(typeface(family()), Typeface.BOLD);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Appearance").setView(panel)
                .setPositiveButton("Done", null).create();
        showTracked(dialog);
    }

    private void modifySize(int delta, TextView label) {
        int nextSize = Math.max(9, Math.min(16, size() + delta));
        if (nextSize == size()) return;
        mutate(next -> { next.getJSONObject("settings").put("fontSize", nextSize); return true; });
        label.setText(size() + " pt");
        label.setTextSize(size() + 6);
    }

    private static final class DragItem {
        final boolean group;
        final String groupId, rowId, page;
        DragItem(boolean group, String groupId, String rowId, String page) {
            this.group = group; this.groupId = groupId; this.rowId = rowId; this.page = page;
        }
    }

    private TextView grip(DragItem item, String caption) {
        TextView handle = text("⋮⋮", 6, MUTED, true);
        handle.setGravity(Gravity.CENTER);
        handle.setContentDescription("Press and hold to reorder " + caption);
        handle.setOnLongClickListener(view -> {
            TextView preview = text(caption, 0, WHITE, true);
            pad(preview, 12);
            preview.setMaxWidth(dp(270));
            preview.setBackground(shape(TEAL, 8, 0xffb5e0d0));
            preview.measure(View.MeasureSpec.makeMeasureSpec(dp(270), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            preview.layout(0, 0, preview.getMeasuredWidth(), preview.getMeasuredHeight());
            return view.startDragAndDrop(ClipData.newPlainText("Budget Planner", ""),
                    new View.DragShadowBuilder(preview), item, 0);
        });
        return handle;
    }

    private View marker() {
        View marker = new View(this);
        marker.setBackground(shape(TEAL, 3, 0xffc5ffe9));
        marker.setVisibility(View.INVISIBLE);
        marker.setMinimumHeight(dp(5));
        return marker;
    }

    private void dropTarget(View target, View above, View below, String groupId, String rowId) {
        target.setOnDragListener((view,event) -> {
            Object local = event.getLocalState();
            if (!(local instanceof DragItem)) return false;
            DragItem item = (DragItem)local;
            if (!page.equals(item.page) || (rowId != null && item.group)) return false;
            boolean after = rowId == null && !item.group || event.getY() >= view.getHeight()/2f;
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED: return true;
                case DragEvent.ACTION_DRAG_ENTERED: case DragEvent.ACTION_DRAG_LOCATION:
                    above.setVisibility(after ? View.INVISIBLE : View.VISIBLE);
                    below.setVisibility(after ? View.VISIBLE : View.INVISIBLE);
                    autoScroll(view, event.getY());
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    above.setVisibility(View.INVISIBLE); below.setVisibility(View.INVISIBLE);
                    stopDragScroll();
                    return true;
                case DragEvent.ACTION_DROP:
                    above.setVisibility(View.INVISIBLE); below.setVisibility(View.INVISIBLE);
                    stopDragScroll();
                    final boolean insertAfter = after;
                    handler.post(() -> mutate(next -> item.group ?
                            BudgetData.moveGroup(next, item.page, item.groupId, groupId, insertAfter) :
                            BudgetData.moveRow(next, item.page, item.groupId, item.rowId, groupId, rowId, insertAfter)));
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    above.setVisibility(View.INVISIBLE); below.setVisibility(View.INVISIBLE);
                    stopDragScroll();
                    return true;
            }
            return true;
        });
    }

    private void autoScroll(View target, float localY) {
        if (scroll == null) return;
        int[] location = new int[2];
        target.getLocationOnScreen(location);
        float y = location[1] + localY;
        Rect bounds = new Rect();
        scroll.getGlobalVisibleRect(bounds);
        int direction = y < bounds.top + dp(34) ? -1 : y > bounds.bottom - dp(34) ? 1 : 0;
        if (direction == scrollDirection) return;
        stopDragScroll();
        scrollDirection = direction;
        if (direction != 0) handler.post(scrollDrag);
    }

    private void stopDragScroll() {
        scrollDirection = 0;
        handler.removeCallbacks(scrollDrag);
    }
}
