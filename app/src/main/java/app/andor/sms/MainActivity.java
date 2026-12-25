package app.andor.sms;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.app.NotificationManager;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.provider.Telephony;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.QuickContact;
import android.telephony.PhoneNumberUtils;
import android.telephony.SubscriptionManager;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.text.util.Linkify;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import android.icu.text.SimpleDateFormat;
import android.icu.util.ULocale;
import android.icu.util.TimeZone;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import static android.provider.Telephony.Sms.*;

public final class MainActivity extends Activity {
    private Appearance.Palette palette = Appearance.at(0);
    private Typeface vazir;
    private Typeface vazirBold;
    private static final int ROLE_REQUEST = 10;
    private static final int NOTIFICATION_REQUEST = 11;
    private static final int CONTACT_REQUEST = 12;
    private static final int CONTACT_PERMISSION = 13;
    private static final int SIM_PERMISSION = 14;
    private static final int LINE_NUMBER_PERMISSION = 15;
    private static final int HISTORY_BATCH = 60;
    private static final int UNREAD_BLUE = 0xff1955bd;
    private static final Locale PERSIAN = Locale.forLanguageTag("fa-IR");

    private enum Page { HOME, ADS, ARCHIVE, SEARCH, THREAD, COMPOSE, SETTINGS, PRIVACY }

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService contactsWork = Executors.newSingleThreadExecutor();
    private ContactsDirectory contacts;
    private final LruCache<Uri, Bitmap> photos = new LruCache<>(48);
    private boolean openPickerAfterContactsLoad;
    private MessageSize smsTextSize;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable reload = this::refresh;
    private final Runnable searchReload = () -> refresh(false);
    private final ContentObserver observer = new ContentObserver(ui) {
        @Override public void onChange(boolean selfChange) {
            ui.removeCallbacks(reload);
            ui.postDelayed(reload, 160);
        }
    };

    private SmsStore store;
    private FilterRules rules;
    private Page page = Page.HOME;
    private Page threadParent = Page.HOME;
    private Page composeParent = Page.HOME;
    private Page privacyParent = Page.HOME;
    private boolean requestingSmsRole;
    private long thread = -1;
    private String address = "";
    private LinearLayout root;
    private FrameLayout previewPanel;
    private UndoBar undoBar;
    private LinearLayout rows;
    private ScrollView scroll;
    private ListView previews;
    private ListView history;
    private HistoryAdapter historyAdapter;
    private Button olderHistory;
    private int historyLimit = HISTORY_BATCH;
    private int historyAnchorPosition = -1;
    private int historyAnchorTop;
    private PreviewAdapter previewAdapter;
    private TextView previewHint;
    private EditText recipient;
    private EditText draft;
    private EditText phrases;
    private EditText whitelist;
    private Switch optOut11;
    private Switch contactDisplay;
    private String draftText = "";
    private String draftPhrases;
    private String draftWhitelist;
    private Boolean draftOptOut11;
    private String searchQuery = "";
    private boolean searchByText;
    private long searchRevision;
    private long highlightedMessage = -1;
    private long expandedSimMessage = -1;
    private String expandedSimLabel;
    private boolean focusSearch;
    private boolean observing;
    private boolean resumed;
    private boolean wasDefault;
    private boolean notificationsAllowed;
    private boolean initialThreadScroll;
    private Button pauseButton;
    private PauseProgress pauseProgress;
    private TextView filterStatusView;
    private Button simButton;
    private TextView threadTitle;
    private ImageView threadPhoto;
    private Button threadContactButton;
    private final Runnable pauseTick = this::updatePause;
    private volatile int request;
    private SmsStore.HistoryMode historyMode;
    private boolean choosingHistory;
    private boolean savingHistory;
    private record ListAnchor(long key, int position, int top) {}
    private final EnumMap<Page, ListAnchor> listAnchors = new EnumMap<>(Page.class);
    private Page previewPage;
    private boolean previewLoaded;
    private final LinkedHashMap<Long, SmsStore.Message> selectedMessages = new LinkedHashMap<>();
    private Button deleteSelectedButton;
    private LinearLayout selectionBar;
    private boolean selectionMode;
    private boolean deletingSelection;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new SmsStore(this);
        historyMode = store.historyMode();
        rules = new FilterRules(this);
        vazir = getResources().getFont(R.font.vazir_regular);
        vazirBold = getResources().getFont(R.font.vazir_bold);
        smsTextSize = MessageSize.fromPreference(getSharedPreferences("appearance", MODE_PRIVATE)
                .getString("sms_text_size", MessageSize.MEDIUM.name()));
        applyPalette();
        SmsNotifications.ensureChannel(this);
        wasDefault = SmsStore.isDefault(this);
        notificationsAllowed = getSystemService(NotificationManager.class).areNotificationsEnabled();
        if (state == null) {
            handleIntent(getIntent());
        } else {
            page = Page.valueOf(state.getString("page", Page.HOME.name()));
            threadParent = Page.valueOf(state.getString("thread_parent", Page.HOME.name()));
            composeParent = Page.valueOf(state.getString("compose_parent", Page.HOME.name()));
            privacyParent = Page.valueOf(state.getString("privacy_parent", Page.HOME.name()));
            requestingSmsRole = state.getBoolean("requesting_sms_role");
            address = state.getString("address", "");
            thread = state.getLong("thread", -1);
            draftText = state.getString("draft", "");
            draftPhrases = state.getString("phrases");
            draftWhitelist = state.getString("whitelist");
            for (Page listPage : Page.values()) {
                long[] saved = state.getLongArray("list_anchor_" + listPage.name());
                if (saved != null && saved.length == 3) {
                    listAnchors.put(listPage, new ListAnchor(saved[0], (int) saved[1], (int) saved[2]));
                }
            }
            if (state.containsKey("opt_out_11")) {
                draftOptOut11 = state.getBoolean("opt_out_11");
            }
            searchQuery = state.getString("query", "");
            searchByText = state.getBoolean("search_by_text");
            highlightedMessage = state.getLong("highlighted", -1);
            initialThreadScroll = page == Page.THREAD;
            render();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        boolean isDefault = SmsStore.isDefault(this);
        boolean allowNotifications = getSystemService(NotificationManager.class).areNotificationsEnabled();
        if (isDefault && !observing) {
            try {
                getContentResolver().registerContentObserver(CONTENT_URI, true, observer);
                observing = true;
            } catch (SecurityException unavailable) {
                toast("دسترسی خواندن پیامک در دسترس نیست.");
            }
        }
        if (wasDefault != isDefault || notificationsAllowed != allowNotifications) {
            if (draft != null) {
                draftText = draft.getText().toString();
            }
            if (recipient != null) {
                address = recipient.getText().toString();
            }
            wasDefault = isDefault;
            notificationsAllowed = allowNotifications;
            render();
        } else {
            refresh();
        }
        if (isDefault && historyMode == null && !choosingHistory && !savingHistory) {
            showHistoryChoice(SmsStore.HistoryMode.CURRENT);
        }
        updatePause();
        loadContacts();
        updateSimButton();
    }

    @Override protected void onPause() {
        resumed = false;
        if (observing) {
            getContentResolver().unregisterContentObserver(observer);
            observing = false;
        }
        ui.removeCallbacks(reload);
        ui.removeCallbacks(searchReload);
        ui.removeCallbacks(pauseTick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        work.shutdown();
        contactsWork.shutdown();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page", page.name());
        state.putString("thread_parent", threadParent.name());
        state.putString("compose_parent", composeParent.name());
        state.putString("privacy_parent", privacyParent.name());
        state.putBoolean("requesting_sms_role", requestingSmsRole);
        state.putLong("thread", thread);
        state.putString("address", recipient == null ? address : recipient.getText().toString());
        state.putString("draft", draft == null ? draftText : draft.getText().toString());
        state.putString("phrases", phrases == null ? draftPhrases : phrases.getText().toString());
        state.putString("whitelist", whitelist == null ? draftWhitelist : whitelist.getText().toString());
        rememberPreviewPosition();
        listAnchors.forEach((listPage, anchor) -> state.putLongArray("list_anchor_" + listPage.name(),
                new long[]{anchor.key(), anchor.position(), anchor.top()}));
        if (optOut11 != null) {
            state.putBoolean("opt_out_11", optOut11.isChecked());
        } else if (draftOptOut11 != null) {
            state.putBoolean("opt_out_11", draftOptOut11);
        }
        state.putString("query", searchQuery);
        state.putBoolean("search_by_text", searchByText);
        state.putLong("highlighted", highlightedMessage);
    }

    @Override public void onBackPressed() {
        if (selectionMode) {
            endSelection();
            return;
        }
        if (page == Page.HOME) {
            super.onBackPressed();
        } else {
            navigateBack();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == CONTACT_REQUEST && result == RESULT_OK && data != null
                && data.getData() != null && recipient != null) {
            try (Cursor cursor = getContentResolver().query(data.getData(),
                    new String[]{Phone.NUMBER}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    selectRecipient(cursor.getString(0));
                }
            } catch (RuntimeException error) {
                toast("خواندن شمارهٔ مخاطب ممکن نبود.");
            }
        }
        if (code == ROLE_REQUEST && SmsStore.isDefault(this)) {
            if (page == Page.PRIVACY && requestingSmsRole) {
                closePrivacy();
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
            }
        }
    }

    private void handleIntent(Intent intent) {
        Uri uri = intent.getData();
        if (Intent.ACTION_SENDTO.equals(intent.getAction()) && uri != null) {
            address = uri.getSchemeSpecificPart().split("\\?", 2)[0];
            String body = intent.getStringExtra("sms_body");
            draftText = body == null ? "" : body;
            composeParent = Page.HOME;
            page = Page.COMPOSE;
            render();
            return;
        }
        if (uri != null && SmsStore.isDefault(this) && SmsNotifications.canOpen(this, intent)) {
            try {
                long id = Long.parseLong(uri.getLastPathSegment());
                render();
                work.execute(() -> {
                    try {
                        long destination = store.threadFor(id);
                        runOnUiThread(() -> {
                            if (!isDestroyed() && destination >= 0) {
                                openThread(destination, "");
                            }
                        });
                    } catch (RuntimeException error) {
                        runOnUiThread(() -> toast("باز کردن مکالمه ممکن نبود."));
                    }
                });
                return;
            } catch (NumberFormatException ignored) {
                // An invalid notification link opens the home page.
            }
        }
        page = Page.HOME;
        render();
    }

    private void render() {
        hideUndo();
        previewPanel = null;
        rememberPreviewPosition();
        if (selectionMode) {
            endSelection();
        }
        previewPage = null;
        previewLoaded = false;
        selectionBar = null;
        deleteSelectedButton = null;
        rows = null;
        scroll = null;
        previews = null;
        history = null;
        historyAdapter = null;
        olderHistory = null;
        pauseButton = null;
        pauseProgress = null;
        filterStatusView = null;
        simButton = null;
        threadTitle = null;
        threadPhoto = null;
        threadContactButton = null;
        previewAdapter = null;
        previewHint = null;
        recipient = null;
        draft = null;
        phrases = null;
        whitelist = null;
        optOut11 = null;
        contactDisplay = null;
        request++;
        ui.removeCallbacks(searchReload);
        root = column();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(palette.paper());
        getWindow().setStatusBarColor(palette.paper());
        getWindow().setNavigationBarColor(palette.paper());
        root.setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left + dp(18), bars.top + dp(14),
                        bars.right + dp(18), bars.bottom + dp(14));
                return insets;
            });
        } else {
            root.setPadding(dp(18), dp(14), dp(18), dp(14));
        }
        setContentView(root);
        updateSystemBars();
        root.requestFocus();
        switch (page) {
            case HOME -> showHome();
            case ADS -> {
                toolbar("تبلیغات", null, null);
                list("پیامک‌های فیلترشده و پیام‌های منتقل‌شده در این بخش نمایش داده می‌شوند.");
            }
            case ARCHIVE -> {
                toolbar("بایگانی", null, null);
                list(null);
            }
            case SEARCH -> showSearch();
            case THREAD -> {
                toolbar(address.isEmpty() ? "مکالمه" : contactName(address), null, null);
                if (!address.isEmpty() && !contactName(address).equals(PhoneNumbers.display(address))) {
                    add(root, text(PhoneNumbers.display(address), 13, palette.muted()), 6);
                }
                showThreadContactActions();
                list(null);
                if (SmsStore.isDefault(this)) {
                    composeBar(false);
                }
            }
            case COMPOSE -> {
                toolbar("پیام جدید", null, null);
                composeBar(true);
            }
            case SETTINGS -> showSettings();
            case PRIVACY -> showPrivacy();
        }
        refresh();
    }

    private void updateSystemBars() {
        if (Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null) {
            int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(palette.dark() ? 0 : lightBars, lightBars);
        } else {
            int lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            View decor = getWindow().getDecorView();
            int appearance = decor.getSystemUiVisibility() & ~lightBars;
            decor.setSystemUiVisibility(palette.dark() ? appearance : appearance | lightBars);
        }
    }

    private void showHome() {
        toolbar("پیامک اندور", "تنظیمات", () -> {
            page = Page.SETTINGS;
            render();
        });
        LinearLayout inboxHeader = column();
        boolean isDefault = SmsStore.isDefault(this);
        Button search = button("جست‌وجوی نام یا شماره", false, () -> {
            searchQuery = "";
            searchByText = false;
            listAnchors.remove(Page.SEARCH);
            focusSearch = true;
            page = Page.SEARCH;
            render();
        });
        search.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        search.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor()),
                outlined(palette.surface(), 22), null));
        android.graphics.drawable.Drawable searchIcon = getDrawable(R.drawable.ic_search).mutate();
        searchIcon.setTint(palette.accent());
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(searchIcon, null, null, null);
        search.setCompoundDrawablePadding(dp(12));
        search.setEnabled(isDefault);
        add(inboxHeader, search, 10);

        LinearLayout filter = card(palette.tint());
        Switch toggle = themedSwitch();
        toggle.setText("فیلتر تبلیغات");
        toggle.setTextColor(palette.ink());
        toggle.setTextSize(16);
        toggle.setTypeface(vazirBold);
        toggle.setMinHeight(dp(48));
        toggle.setChecked(rules.enabled());
        filterStatusView = text(filterStatus(rules.enabled()), 13, palette.muted());
        toggle.setOnCheckedChangeListener((control, enabled) -> {
            if (!rules.setEnabled(enabled)) {
                toast("ذخیرهٔ وضعیت فیلتر ممکن نبود.");
            }
            updatePause();
        });
        LinearLayout filterControls = new LinearLayout(this);
        filterControls.setGravity(Gravity.CENTER_VERTICAL);
        if (largeSystemText()) {
            filterControls.setOrientation(LinearLayout.VERTICAL);
            add(filterControls, toggle, 4);
        } else {
            filterControls.addView(toggle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        pauseButton = button("رفع موقت فیلتر", false, () -> {
            if (!rules.pauseForMinute()) {
                toast("توقف موقت فیلتر ذخیره نشد.");
            }
            updatePause();
        });
        FrameLayout pauseControl = new FrameLayout(this);
        pauseControl.addView(pauseButton, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        pauseProgress = new PauseProgress();
        pauseProgress.setVisibility(View.GONE);
        pauseControl.addView(pauseProgress, new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER));
        filterControls.addView(pauseControl);
        filter.addView(filterControls);
        LinearLayout.LayoutParams statusSpacing = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusSpacing.topMargin = dp(8);
        filter.addView(filterStatusView, statusSpacing);
        updatePause();
        add(inboxHeader, filter, 10);

        if (!isDefault) {
            LinearLayout status = card(palette.surface());
            status.addView(text("پیام‌رسان پیش‌فرض فعال نیست", 14, palette.ink()));
            add(status, button("انتخاب به‌عنوان برنامهٔ پیش‌فرض", true, () -> openPrivacy(true)), 0);
            add(inboxHeader, status, 10);
        } else if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) {
            add(inboxHeader, button("تنظیم اعلان پیامک", false, this::notificationSettings), 8);
        }

        boolean largeText = largeSystemText();
        LinearLayout folders = largeText ? column() : equalHeightButtonRow();
        folders.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text("مکالمه‌ها", 17, palette.ink());
        heading.setTypeface(vazirBold);
        heading.setMaxLines(1);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout folderButtons = folders;
        if (largeText) {
            add(folders, heading, 6);
            folderButtons = equalHeightButtonRow();
            add(folders, folderButtons, 0);
        } else {
            folders.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        folderButtons.addView(button("بایگانی", false, () -> openFolder(Page.ARCHIVE)),
                new LinearLayout.LayoutParams(largeText ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, largeText ? 1 : 0));
        LinearLayout.LayoutParams folderGap = new LinearLayout.LayoutParams(
                largeText ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, largeText ? 1 : 0);
        folderGap.setMarginStart(dp(6));
        folderButtons.addView(button("تبلیغات", false, () -> openFolder(Page.ADS)), folderGap);
        add(inboxHeader, folders, 10);
        createPreviewList(inboxHeader);

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(10), 0, 0);
        Button compose = button("＋  پیام جدید", true, () -> openCompose(""));
        compose.setEnabled(isDefault);
        footer.addView(compose);
        add(root, footer, 0);
    }

    private void openFolder(Page folder) {
        page = folder;
        render();
    }

    private void showSearch() {
        toolbar("جست‌وجوی پیامک", null, null);
        Switch textMode = themedSwitch();
        textMode.setText("جست‌وجو در متن پیامک‌ها");
        textMode.setTextColor(palette.ink());
        textMode.setChecked(searchByText);
        LinearLayout modeCard = card(palette.surface());
        add(modeCard, textMode, 0);
        add(root, modeCard, 10);
        if (!contactsEnabled()) {
            add(root, text("برای جست‌وجوی نام‌ها، نمایش مخاطبان را در تنظیمات فعال کنید.", 13, palette.muted()), 8);
        }
        EditText search = field(searchByText ? "متن پیامک" : "نام یا شمارهٔ تماس", searchQuery, false);
        search.setSingleLine(true);
        search.setEnabled(SmsStore.isDefault(this));
        textMode.setOnCheckedChangeListener((control, checked) -> {
            if (selectionMode) {
                endSelection();
            }
            searchByText = checked;
            search.setHint(checked ? "متن پیامک" : "نام یا شمارهٔ تماس");
            scheduleSearch();
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                searchQuery = value.toString();
                scheduleSearch();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        add(root, search, 10);
        list(null);
        if (focusSearch) {
            focusSearch = false;
            search.requestFocus();
            search.post(() -> getSystemService(InputMethodManager.class)
                    .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT));
        }
    }

    private void scheduleSearch() {
        listAnchors.remove(Page.SEARCH);
        previewLoaded = false;
        if (selectionMode) {
            endSelection();
        }
        request++;
        if (previewAdapter != null) {
            showEmpty(searchQuery.trim().isEmpty() ? emptyMessage() : "در حال جست‌وجو…");
            previews.setSelection(0);
        }
        ui.removeCallbacks(searchReload);
        ui.postDelayed(searchReload, 100);
    }

    private static String filterStatus(boolean enabled) {
        return enabled ? "تبلیغات شناسایی‌شده بی‌اعلان ذخیره می‌شوند."
                : "همهٔ پیامک‌های جدید از مسیر اعلان عادی دریافت می‌شوند.";
    }

    private void updatePause() {
        ui.removeCallbacks(pauseTick);
        if (pauseButton == null) {
            return;
        }
        boolean enabled = rules.enabled();
        long remaining = rules.remainingPause();
        boolean paused = enabled && remaining > 0;
        pauseButton.setEnabled(enabled && !paused);
        pauseButton.setVisibility(paused ? View.INVISIBLE : View.VISIBLE);
        pauseProgress.setVisibility(paused ? View.VISIBLE : View.GONE);
        String status = paused ? "فیلترها موقتاً غیرفعال‌اند." : filterStatus(enabled);
        if (!TextUtils.equals(filterStatusView.getText(), status)) {
            filterStatusView.setText(status);
        }
        if (paused) {
            pauseProgress.setRemaining(remaining);
            if (resumed) {
                ui.postDelayed(pauseTick, Math.min(100L, remaining));
            }
        }
    }

    private final class PauseProgress extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long remaining;
        private int seconds = -1;
        private String label = "";

        PauseProgress() {
            super(MainActivity.this);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription("زمان باقی‌ماندهٔ رفع موقت فیلتر");
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(vazirBold);
            paint.setTextSize(dp(14));
            paint.setStrokeWidth(dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setRemaining(long time) {
            remaining = Math.min(time, FilterRules.PAUSE_DURATION_MS);
            int next = (int) ((remaining + 999) / 1000);
            if (next != seconds) {
                seconds = next;
                label = String.format(PERSIAN, "%d", seconds);
            }
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = Math.min(cx, cy) - dp(4);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(palette.outline());
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setColor(palette.accent());
            float sweep = 360f * remaining / FilterRules.PAUSE_DURATION_MS;
            canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius,
                    -90, sweep, false, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.ink());
            canvas.drawText(label, cx, cy - (paint.ascent() + paint.descent()) / 2, paint);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return ProgressBar.class.getName();
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    0, FilterRules.PAUSE_DURATION_MS / 1000f, Math.max(0, seconds)));
        }
    }

    private void showSettings() {
        toolbar("تنظیمات", null, null);
        list(null);
        add(rows, button("پیام‌رسان پیش‌فرض گوشی", false, this::defaultSmsSettings), 14);
        add(rows, button("نحوهٔ نمایش پیامک‌های پیشین", false,
                () -> showHistoryChoice(historyMode == null ? SmsStore.HistoryMode.CURRENT : historyMode)), 14);
        LinearLayout custom = card(palette.tint());
        optOut11 = themedSwitch();
        optOut11.setText("فیلتر پایان «لغو ۱۱»");
        optOut11.setTextSize(16);
        optOut11.setTextColor(palette.ink());
        optOut11.setMinHeight(dp(48));
        optOut11.setChecked(draftOptOut11 == null ? rules.optOut11Enabled() : draftOptOut11);
        add(custom, optOut11, 6);
        add(custom, text("با فیلتر اصلی روشن، پیامک‌هایی که به «لغو۱۱» یا «لغو ۱۱» ختم شوند بی‌اعلان ثبت می‌شوند.", 13, palette.muted()), 0);
        add(rows, custom, 22);

        add(rows, sectionTitle("عبارت‌های فیلتر دلخواه"), 5);
        add(rows, text("هر عبارت را در یک خط بنویسید. وجود آن در هر جای پیامک، حتی در یک پیام عادی، اعلان را خاموش می‌کند.", 13, palette.muted()), 7);
        phrases = field("مثلاً درود بر شما", draftPhrases == null ? rules.phrases() : draftPhrases, false);
        phrases.setMinLines(2);
        phrases.setMaxLines(5);
        phrases.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2500)});
        add(rows, phrases, 22);

        add(rows, sectionTitle("فهرست سفید (عبارت‌های مجاز)"), 5);
        add(rows, text("هر عبارت را در یک خط بنویسید. وجود آن در متن پیامک بر همهٔ فیلترهای دیگر، حتی لغو ۱۱ و عبارت‌های فیلتر دلخواه، اولویت دارد.", 13, palette.muted()), 7);
        whitelist = field("عبارت مجاز", draftWhitelist == null ? rules.whitelist() : draftWhitelist, false);
        whitelist.setMinLines(2);
        whitelist.setMaxLines(5);
        whitelist.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2500)});
        add(rows, whitelist, 22);

        add(rows, button("حریم خصوصی و دسترسی‌ها", false, () -> openPrivacy(false)), 8);
        add(rows, button("تنظیم اعلان‌های گوشی", false, this::notificationSettings), 8);
        LinearLayout codeCard = card(palette.surface());
        Switch maskCodes = themedSwitch();
        maskCodes.setText("پنهان کردن کد در اعلان‌ها");
        maskCodes.setTextColor(palette.ink());
        maskCodes.setMinHeight(dp(50));
        maskCodes.setChecked(SmsNotifications.maskCodesEnabled(this));
        maskCodes.setOnCheckedChangeListener((control, checked) ->
                SmsNotifications.setMaskCodesEnabled(this, checked));
        add(codeCard, maskCodes, 4);
        add(codeCard, text("در اعلان پیامک‌های حاوی کد، همهٔ رقم‌ها با * نمایش داده می‌شوند. متن کامل را در مکالمه می‌بینید.",
                13, palette.muted()), 0);
        add(rows, codeCard, 8);
        Switch confirmLinks = themedSwitch();
        confirmLinks.setText("تأیید پیش از باز کردن پیوندها");
        confirmLinks.setTextColor(palette.ink());
        confirmLinks.setMinHeight(dp(50));
        confirmLinks.setChecked(!getSharedPreferences("appearance", MODE_PRIVATE)
                .getBoolean("skip_link_confirmation", false));
        confirmLinks.setOnCheckedChangeListener((control, checked) -> getSharedPreferences("appearance", MODE_PRIVATE)
                .edit().putBoolean("skip_link_confirmation", !checked).apply());
        LinearLayout linkCard = card(palette.surface());
        add(linkCard, confirmLinks, 0);
        add(rows, linkCard, 8);
        add(rows, button("تم برنامه", false, this::choosePalette), 8);
        Button messageSize = button(messageSizeTitle(), false, null);
        messageSize.setOnClickListener(view -> chooseMessageSize(messageSize));
        add(rows, messageSize, 8);
        add(rows, button("سیم‌کارت ارسال پیامک", false, this::chooseSim), 8);
        LinearLayout contactCard = card(palette.surface());
        contactDisplay = themedSwitch();
        contactDisplay.setText("نمایش نام و عکس مخاطبان");
        contactDisplay.setTextSize(15);
        contactDisplay.setTextColor(palette.ink());
        contactDisplay.setMinimumHeight(dp(48));
        contactDisplay.setChecked(contactsEnabled());
        contactDisplay.setOnClickListener(view -> changeContactDisplay());
        add(contactCard, contactDisplay, 0);
        add(rows, contactCard, 8);
        add(root, button("ذخیرهٔ تنظیمات", true, () -> {
            if (rules.save(optOut11.isChecked(), phrases.getText().toString(), whitelist.getText().toString())) {
                toast("تنظیمات ذخیره شد.");
                goHome();
            } else {
                toast("ذخیرهٔ تنظیمات ممکن نبود.");
            }
        }), 0);
    }

    private void composeBar(boolean newMessage) {
        LinearLayout form = root;
        if (newMessage) {
            form = column();
            ScrollView composeScroll = new ScrollView(this);
            composeScroll.setFillViewport(false);
            composeScroll.addView(form);
            root.addView(composeScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        if (!SmsStore.isDefault(this)) {
            add(form, button("انتخاب به‌عنوان برنامهٔ پیش‌فرض", true, () -> openPrivacy(true)), 8);
        }
        if (newMessage) {
            add(form, text("شمارهٔ گیرنده", 14, palette.muted()), 4);
            LinearLayout toRow = new LinearLayout(this);
            toRow.setGravity(Gravity.CENTER_VERTICAL);
            recipient = field("شمارهٔ تلفن", PhoneNumbers.display(address), true);
            recipient.setSingleLine(true);
            toRow.addView(recipient, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pickerParams.setMarginStart(dp(8));
            Button picker = button("مخاطبان", false, this::pickContact);
            picker.setEnabled(SmsStore.isDefault(this));
            toRow.addView(picker, pickerParams);
            add(form, toRow, 12);
        }

        LinearLayout composer = new LinearLayout(this);
        if (SmsStore.isDefault(this)) {
            simButton = button("سیم‌کارت ارسال", false, this::chooseSim);
            add(form, simButton, 6);
            updateSimButton();
        }
        composer.setGravity(Gravity.BOTTOM);
        draft = field("متن پیامک", draftText, false);
        draft.setTextSize(16 + smsTextSize.offset);
        draft.setMaxLines(newMessage ? 9 : 4);
        draft.setMinLines(newMessage ? 5 : 1);
        draft.setGravity((newMessage ? Gravity.TOP : Gravity.CENTER_VERTICAL) | Gravity.START);
        if (newMessage) {
            composer.setOrientation(LinearLayout.VERTICAL);
            add(composer, draft, 8);
        } else {
            composer.addView(draft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        Button send = button("ارسال", true, null);
        send.setEnabled(SmsStore.isDefault(this) && (newMessage || !SmsSending.number(address).isEmpty()));
        send.setOnClickListener(view -> send(send));
        if (newMessage) {
            add(composer, send, 0);
        } else {
            LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sendParams.setMarginStart(dp(8));
            composer.addView(send, sendParams);
        }
        add(form, composer, 0);
    }

    private void pickContact() {
        if (!contactsEnabled()) {
            pickWithSystem();
        } else if (contacts != null) {
            showContactPicker();
        } else {
            openPickerAfterContactsLoad = true;
            loadContacts();
        }
    }

    private void changeContactDisplay() {
        if (!contactDisplay.isChecked()) {
            setContactDisplay(false);
            return;
        }
        if (hasContactsPermission()) {
            setContactDisplay(true);
            return;
        }
        contactDisplay.setChecked(false);
        messageDialog("دسترسی به مخاطبان",
                "برای نمایش نام و عکس در مکالمه‌ها و نام فرستنده در اعلان پیامک، اندور مخاطبان را روی همین گوشی می‌خواند.",
                new DialogAction("ادامه", true, false,
                        () -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, CONTACT_PERMISSION)),
                new DialogAction("انصراف", false, false, null));
    }

    private void setContactDisplay(boolean enabled) {
        getSharedPreferences("appearance", MODE_PRIVATE).edit().putBoolean("contacts_enabled", enabled).apply();
        if (contactDisplay != null) {
            contactDisplay.setChecked(contactsEnabled());
        }
        loadContacts();
    }

    private boolean hasContactsPermission() {
        return checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean contactsEnabled() {
        return ContactsDirectory.displayEnabled(this);
    }

    private void loadContacts() {
        if (!contactsEnabled()) {
            contacts = null;
            photos.evictAll();
            return;
        }
        contactsWork.execute(() -> {
            ContactsDirectory latest;
            try {
                latest = ContactsDirectory.load(this);
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (openPickerAfterContactsLoad && recipient != null) {
                        openPickerAfterContactsLoad = false;
                        pickWithSystem();
                    }
                });
                return;
            }
            runOnUiThread(() -> {
                if (isDestroyed() || !contactsEnabled()) {
                    return;
                }
                contacts = latest;
                if (previewAdapter != null) {
                    previewAdapter.notifyDataSetChanged();
                }
                if (page == Page.SEARCH && !searchByText && !searchQuery.trim().isEmpty()) {
                    refresh(false);
                }
                if (page == Page.THREAD && threadTitle != null && !address.isEmpty()) {
                    updateThreadContact();
                }
                if (openPickerAfterContactsLoad && recipient != null) {
                    openPickerAfterContactsLoad = false;
                    showContactPicker();
                }
            });
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == CONTACT_PERMISSION) {
            setContactDisplay(hasContactsPermission());
        } else if (code == SIM_PERMISSION || code == LINE_NUMBER_PERMISSION) {
            updateSimButton();
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                chooseSim();
            }
        }
    }

    private void pickWithSystem() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_PICK, Phone.CONTENT_URI), CONTACT_REQUEST);
        } catch (ActivityNotFoundException error) {
            toast("انتخاب‌گر مخاطبان روی گوشی در دسترس نیست.");
        }
    }

    private void showContactPicker() {
        ContactsDirectory directory = contacts;
        if (directory == null || recipient == null) {
            return;
        }
        LinearLayout content = column();
        content.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        EditText search = field("جست‌وجوی نام یا شماره", "", false);
        search.setSingleLine(true);
        add(content, search, 12);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(4));
        TextView empty = text("مخاطبی پیدا نشد.", 15, palette.muted());
        FrameLayout results = new FrameLayout(this);
        results.addView(list);
        results.addView(empty);
        list.setEmptyView(empty);
        content.addView(results, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, popupBodyHeight(320)));
        class ContactAdapter extends BaseAdapter {
            private final List<ContactsDirectory.Entry> visible = new ArrayList<>(directory.entries());
            void filter(String value) {
                visible.clear();
                String query = contactQuery(value);
                String digits = PhoneNumberUtils.stripSeparators(PhoneNumbers.display(query));
                for (ContactsDirectory.Entry entry : directory.entries()) {
                    if (query.isEmpty() || contactQuery(entry.name()).contains(query)
                            || (!digits.isEmpty() && (PhoneNumberUtils.stripSeparators(entry.number()).contains(digits)
                            || PhoneNumberUtils.stripSeparators(PhoneNumbers.display(entry.number())).contains(digits)))) {
                        visible.add(entry);
                    }
                }
                notifyDataSetChanged();
            }
            @Override public int getCount() { return visible.size(); }
            @Override public ContactsDirectory.Entry getItem(int position) { return visible.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                PreviewRow row = recycled instanceof PreviewRow reusable ? reusable : new PreviewRow();
                row.bindContact(getItem(position));
                return row;
            }
        }
        ContactAdapter adapter = new ContactAdapter();
        list.setAdapter(adapter);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                adapter.filter(value.toString());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        Dialog dialog = new Dialog(this);
        list.setOnItemClickListener((parent, view, position, id) -> {
            String number = adapter.getItem(position).number();
            dialog.dismiss();
            selectRecipient(number);
        });
        presentDialog(dialog, "انتخاب گیرنده", content, new DialogAction("بستن", false, false, null));
    }

    private void selectRecipient(String number) {
        if (page != Page.COMPOSE || recipient == null || draft == null) {
            return;
        }
        EditText selectedField = recipient;
        String displayed = PhoneNumbers.display(number);
        selectedField.setText(displayed);
        draft.requestFocus();
        work.execute(() -> {
            long existing;
            try {
                existing = store.conversationForNumber(number);
            } catch (RuntimeException unavailable) {
                return;
            }
            if (existing < 0) {
                return;
            }
            runOnUiThread(() -> {
                if (!isDestroyed() && page == Page.COMPOSE && recipient == selectedField
                        && selectedField.isEnabled() && displayed.contentEquals(selectedField.getText())) {
                    Page parent = composeParent == Page.THREAD ? Page.HOME : composeParent;
                    openThread(existing, number, -1, parent, draft.getText().toString());
                }
            });
        });
    }

    private static String contactQuery(String value) {
        return value == null ? "" : PhoneNumberUtils.replaceUnicodeDigits(value).trim().toLowerCase(Locale.ROOT)
                .replace('ي', 'ی').replace('ك', 'ک');
    }

    private String contactName(String number) {
        ContactsDirectory.Entry entry = contacts == null ? null : contacts.lookup(number);
        return PhoneNumbers.display(entry == null || TextUtils.isEmpty(entry.name()) ? number : entry.name());
    }

    private void updateThreadContact() {
        ContactsDirectory.Entry entry = contacts == null ? null : contacts.lookup(address);
        threadTitle.setText(contactName(address));
        showContactPhoto(threadPhoto, entry == null ? null : entry.photo(), View.GONE);
        if (threadContactButton != null) {
            threadContactButton.setVisibility(entry != null && entry.lookupUri() != null ? View.VISIBLE : View.GONE);
        }
    }

    private void showThreadContactActions() {
        String number = SmsSending.number(address);
        if (number.isEmpty()) {
            return;
        }
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button call = button("تماس", false, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)));
            } catch (ActivityNotFoundException unavailable) {
                toast("برنامهٔ شماره‌گیر در دسترس نیست.");
            }
        });
        actions.addView(call, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        threadContactButton = button("راه‌های ارتباطی", false, this::openContactMethods);
        LinearLayout.LayoutParams methods = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        methods.setMarginStart(dp(8));
        actions.addView(threadContactButton, methods);
        updateThreadContact();
        add(root, actions, 8);
    }

    private void openContactMethods() {
        ContactsDirectory.Entry entry = contactsEnabled() && contacts != null ? contacts.lookup(address) : null;
        if (entry == null || entry.lookupUri() == null) {
            return;
        }
        try {
            QuickContact.showQuickContact(this, threadContactButton, entry.lookupUri(), null, Phone.CONTENT_ITEM_TYPE);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, entry.lookupUri()));
            } catch (ActivityNotFoundException | SecurityException missing) {
                toast("صفحهٔ اطلاعات مخاطب در دسترس نیست.");
            }
        }
    }

    private void showContactPhoto(ImageView view, Uri uri, int hidden) {
        if (java.util.Objects.equals(view.getTag(), uri)) {
            return;
        }
        view.setTag(uri);
        view.setImageDrawable(null);
        view.setVisibility(hidden);
        if (uri == null) {
            return;
        }
        Bitmap cached = photos.get(uri);
        if (cached != null) {
            view.setImageBitmap(cached);
            view.setVisibility(View.VISIBLE);
            return;
        }
        contactsWork.execute(() -> {
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                if (stream == null) {
                    return;
                }
                Bitmap bitmap = BitmapFactory.decodeStream(stream);
                if (bitmap != null) {
                    photos.put(uri, bitmap);
                    runOnUiThread(() -> {
                        if (uri.equals(view.getTag()) && contactsEnabled()) {
                            view.setImageBitmap(bitmap);
                            view.setVisibility(View.VISIBLE);
                        }
                    });
                }
            } catch (java.io.IOException | RuntimeException ignored) {
                // A contact photo may be removed while a list is visible.
            }
        });
    }

    private void chooseSim() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            messageDialog("انتخاب سیم‌کارت", "اندور برای نمایش و انتخاب سیم‌کارت‌های فعال به مجوز وضعیت تلفن نیاز دارد.",
                    new DialogAction("ادامه", true, false, () -> requestPermissions(
                            new String[]{Manifest.permission.READ_PHONE_STATE}, SIM_PERMISSION)),
                    new DialogAction("انصراف", false, false, null));
            return;
        }
        List<SimChoice.Line> lines = activeLines();
        String[] labels = new String[lines.size() + 1];
        labels[0] = "سیم‌کارت پیش‌فرض گوشی";
        for (int i = 0; i < lines.size(); i++) {
            labels[i + 1] = lines.get(i).label();
        }
        int selected = SimChoice.selected(this);
        int checked = selected == SimChoice.SYSTEM ? 0 : -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).id() == selected) {
                checked = i + 1;
            }
        }
        DialogAction showNumbers = checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS)
                == PackageManager.PERMISSION_GRANTED ? null
                : new DialogAction("نمایش شمارهٔ خطوط", false, false, () -> requestPermissions(
                        new String[]{Manifest.permission.READ_PHONE_NUMBERS}, LINE_NUMBER_PERMISSION));
        showChoices("سیم‌کارت ارسال پیامک", labels, checked, null, choice -> {
                    SimChoice.select(this, choice == 0 ? SimChoice.SYSTEM : lines.get(choice - 1).id());
                    updateSimButton();
                }, showNumbers, new DialogAction("بستن", false, false, null));
    }

    private List<SimChoice.Line> activeLines() {
        try {
            return SimChoice.active(this);
        } catch (SecurityException | UnsupportedOperationException error) {
            return java.util.Collections.emptyList();
        }
    }

    private void updateSimButton() {
        if (simButton == null) {
            return;
        }
        int selected = SimChoice.selected(this);
        int id = selected == SimChoice.SYSTEM ? SubscriptionManager.getDefaultSmsSubscriptionId() : selected;
        for (SimChoice.Line line : activeLines()) {
            if (id == line.id()) {
                simButton.setText(line.label());
                return;
            }
        }
        simButton.setText(selected == SimChoice.SYSTEM ? "سیم‌کارت پیش‌فرض گوشی" : "انتخاب سیم‌کارت فعال");
    }

    private void choosePalette() {
        int selected = getSharedPreferences("appearance", MODE_PRIVATE).getInt("theme", 0);
        String[] labels = new String[Appearance.PALETTES.length];
        int[] swatches = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = Appearance.PALETTES[i].label();
            swatches[i] = Appearance.PALETTES[i].dark() ? Appearance.PALETTES[i].paper()
                    : Appearance.PALETTES[i].accent();
        }
        showChoices("تم برنامه", labels, selected, swatches, choice -> {
            getSharedPreferences("appearance", MODE_PRIVATE).edit().putInt("theme", choice).apply();
            applyPalette();
            if (phrases != null) {
                rememberFilterDraft();
            }
            render();
        }, new DialogAction("بستن", false, false, null));
    }

    private void applyPalette() {
        int theme = getSharedPreferences("appearance", MODE_PRIVATE).getInt("theme", 0);
        palette = Appearance.at(theme);
    }

    private enum MessageSize {
        SMALL("کوچک", -2), MEDIUM("متوسط", 0), LARGE("بزرگ", 3);

        final String label;
        final int offset;

        MessageSize(String label, int offset) {
            this.label = label;
            this.offset = offset;
        }

        static MessageSize fromPreference(String value) {
            try {
                return valueOf(value);
            } catch (IllegalArgumentException invalid) {
                return MEDIUM;
            }
        }
    }

    private String messageSizeTitle() {
        return "اندازهٔ متن پیامک · " + smsTextSize.label;
    }

    private void chooseMessageSize(Button setting) {
        MessageSize[] sizes = MessageSize.values();
        String[] labels = new String[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            labels[i] = sizes[i].label;
        }
        showChoices("اندازهٔ متن پیامک", labels, smsTextSize.ordinal(), null, choice -> {
            smsTextSize = sizes[choice];
            getSharedPreferences("appearance", MODE_PRIVATE).edit()
                    .putString("sms_text_size", smsTextSize.name()).apply();
            setting.setText(messageSizeTitle());
        }, new DialogAction("بستن", false, false, null));
    }

    private void send(Button send) {
        String to = recipient == null ? address : recipient.getText().toString();
        String body = draft.getText().toString();
        if (SmsSending.number(to).isEmpty()) {
            if (recipient != null) {
                recipient.setError("یک شمارهٔ معتبر وارد کنید.");
            }
            return;
        }
        if (body.trim().isEmpty()) {
            draft.setError("متن پیامک را وارد کنید.");
            return;
        }
        send.setEnabled(false);
        draft.setEnabled(false);
        if (recipient != null) {
            recipient.setEnabled(false);
        }
        work.execute(() -> {
            try {
                long id = SmsSending.send(this, to, body);
                long sentThread = store.threadFor(id);
                runOnUiThread(() -> {
                    if (isDestroyed() || !send.isAttachedToWindow()) {
                        return;
                    }
                    hideKeyboard();
                    if (sentThread >= 0) {
                        openThread(sentThread, SmsSending.number(to), -1,
                                page == Page.THREAD ? threadParent : Page.HOME);
                    } else {
                        goHome();
                    }
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && send.isAttachedToWindow()) {
                        send.setEnabled(true);
                        draft.setEnabled(true);
                        if (recipient != null) {
                            recipient.setEnabled(true);
                        }
                        if (error instanceof SimChoice.Unavailable) {
                            toast("برای ارسال، یک سیم‌کارت فعال انتخاب کنید.");
                            chooseSim();
                        } else {
                            toast("ارسال آغاز نشد. وضعیت سیم‌کارت و دسترسی برنامه را بررسی کنید.");
                        }
                    }
                });
            }
        });
    }

    private void refresh() {
        refresh(true);
    }

    private void refresh(boolean invalidateSearch) {
        if (invalidateSearch) {
            searchRevision++;
        }
        Page requested = page;
        if (!resumed || (rows == null && previews == null && history == null) || requested == Page.SETTINGS
                || requested == Page.PRIVACY || isDestroyed()) {
            return;
        }
        if (!SmsStore.isDefault(this)) {
            showEmpty("برای مشاهدهٔ پیامک‌ها، برنامه را پیش‌فرض کنید.");
            return;
        }
        if (historyMode == null || savingHistory) {
            showEmpty("نحوهٔ نمایش پیامک‌های پیشین را انتخاب کنید.");
            if (!choosingHistory && !savingHistory) {
                showHistoryChoice(SmsStore.HistoryMode.CURRENT);
            }
            return;
        }
        int token = ++request;
        long requestedThread = thread;
        int limit = historyLimit;
        long anchor = highlightedMessage;
        String query = searchQuery;
        boolean byText = searchByText;
        ContactsDirectory directory = contactsEnabled() ? contacts : null;
        long revision = searchRevision;
        long start = SystemClock.elapsedRealtime();
        work.execute(() -> {
            if (token != request) {
                return;
            }
            try {
                if (requested == Page.THREAD) {
                    SmsStore.History records = store.history(requestedThread, limit, anchor);
                    runOnUiThread(() -> {
                        if (resumed && !isDestroyed() && token == request && history != null
                                && SmsStore.isDefault(this)) {
                            displayHistory(records);
                        }
                    });
                    return;
                }
                List<SmsStore.Message> messages = switch (requested) {
                    case HOME -> store.conversations(false);
                    case ARCHIVE -> store.conversations(true);
                    case SEARCH -> store.search(query, byText, directory, revision);
                    case ADS -> store.ads();
                    default -> throw new IllegalStateException("Page has no message list");
                };
                runOnUiThread(() -> {
                    if (resumed && !isDestroyed() && token == request && SmsStore.isDefault(this)) {
                        display(messages);
                        if (requested == Page.HOME) {
                            previews.post(() -> Log.d("AndorSms", "Conversation list in "
                                    + (SystemClock.elapsedRealtime() - start) + " ms"));
                        } else if (requested == Page.SEARCH) {
                            Log.d("AndorSms", "Search results in " + (SystemClock.elapsedRealtime() - start) + " ms");
                        }
                    }
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (resumed && !isDestroyed() && token == request) {
                        showEmpty("خواندن پیامک‌ها ممکن نبود.");
                    }
                });
            }
        });
    }

    private void display(List<SmsStore.Message> messages) {
        ListAnchor restore = previewLoaded ? null : listAnchors.get(page);
        previewHint.setText(emptyMessage());
        if (page == Page.HOME) {
            previewHint.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
        }
        previewAdapter.setMessages(messages);
        previewLoaded = true;
        if (restore != null) {
            int position = restore.position();
            int index = previewAdapter.indexOf(restore.key());
            if (index >= 0) {
                position = index + previews.getHeaderViewsCount();
            }
            if (previews.getCount() > 0) {
                previews.setSelectionFromTop(Math.max(0, Math.min(position, previews.getCount() - 1)), restore.top());
            }
        }
    }

    private void rememberPreviewPosition() {
        if (!previewLoaded || previews == null || previewPage == null || previews.getChildCount() == 0) {
            return;
        }
        int position = previews.getFirstVisiblePosition();
        Object item = previews.getItemAtPosition(position);
        long key = item instanceof SmsStore.Message message
                ? (previewPage == Page.HOME || previewPage == Page.ARCHIVE
                        || (previewPage == Page.SEARCH && !searchByText) ? message.thread() : message.id()) : -1;
        listAnchors.put(previewPage, new ListAnchor(key, position, previews.getChildAt(0).getTop()));
    }

    private void displayHistory(SmsStore.History records) {
        List<SmsStore.Message> newest = records.messages();
        if (address.isEmpty() && !newest.isEmpty()) {
            address = addressOf(newest.get(0));
            render();
            return;
        }
        int previousCount = historyAdapter.getCount();
        boolean atBottom = initialThreadScroll || history.getLastVisiblePosition() >= previousCount;
        int first = history.getFirstVisiblePosition();
        int firstTop = history.getChildCount() == 0 ? 0 : history.getChildAt(0).getTop();
        long anchor = highlightedMessage;
        long restore = first > 0 && first <= previousCount ? historyAdapter.getItemId(first - 1) : -1;
        if (historyAnchorPosition >= 0 && previousCount > 0) {
            restore = historyAdapter.getItemId(Math.min(historyAnchorPosition, previousCount - 1));
            firstTop = historyAnchorTop;
        }
        olderHistory.setVisibility(records.hasOlder() ? View.VISIBLE : View.GONE);
        historyAdapter.setMessages(newest);
        previewHint.setText(emptyMessage());
        int anchorIndex = historyAdapter.indexOf(anchor);
        int restoreIndex = historyAdapter.indexOf(restore);
        if (anchorIndex >= 0) {
            history.setSelectionFromTop(anchorIndex + 1, dp(12));
        } else if (historyAnchorPosition >= 0 && restoreIndex >= 0) {
            history.setSelectionFromTop(restoreIndex + 1, firstTop);
        } else if (atBottom) {
            history.setSelection(historyAdapter.getCount());
        } else if (restoreIndex >= 0) {
            history.setSelectionFromTop(restoreIndex + 1, firstTop);
        }
        highlightedMessage = -1;
        historyAnchorPosition = -1;
        initialThreadScroll = false;
        long displayedThread = thread;
        work.execute(() -> {
            try {
                cancelNotifications(store.markConversationRead(displayedThread));
            } catch (RuntimeException ignored) {
                // The SMS role can change while the activity is open.
            }
        });
    }

    private String emptyMessage() {
        return switch (page) {
            case ADS -> "هنوز پیام تبلیغاتی ثبت نشده است.";
            case ARCHIVE -> "مکالمه‌ای در بایگانی نیست.";
            case SEARCH -> searchQuery.trim().isEmpty()
                    ? (searchByText ? "متن پیامک را وارد کنید." : "نام یا شمارهٔ تماس را وارد کنید.")
                    : (searchByText ? "پیامکی پیدا نشد." : "مکالمه‌ای پیدا نشد.");
            case THREAD -> "این مکالمه خالی است.";
            default -> "هنوز مکالمه‌ای وجود ندارد.";
        };
    }

    private void showEmpty(String message) {
        if (previews != null) {
            previewHint.setText(message);
            if (page == Page.HOME) {
                previewHint.setVisibility(View.VISIBLE);
            }
            previewAdapter.setMessages(java.util.Collections.emptyList());
        } else if (history != null) {
            previewHint.setText(message);
            olderHistory.setVisibility(View.GONE);
            historyAdapter.setMessages(java.util.Collections.emptyList());
        } else {
            rows.removeAllViews();
            add(rows, text(message, 15, palette.muted()), 8);
        }
    }

    private void cancelNotifications(Iterable<Long> ids) {
        for (long id : ids) {
            SmsNotifications.cancel(this, id);
        }
    }

    private void openPreview(SmsStore.Message message) {
        if (page == Page.ADS) {
            TextView details = text("", 15 + smsTextSize.offset, palette.ink());
            details.setText(linkedBody(message.body()));
            details.setMovementMethod(LinkMovementMethod.getInstance());
            details.setPadding(dp(14), dp(12), dp(14), dp(12));
            presentDialog(new Dialog(this), contactName(addressOf(message)), popupScroll(details),
                    new DialogAction("بستن", true, false, null),
                    new DialogAction("حذف", false, true, () -> confirmDelete(message, false)));
        } else {
            openThread(message.thread(), addressOf(message), page == Page.SEARCH && searchByText ? message.id() : -1, page);
        }
    }

    private final class PreviewAdapter extends BaseAdapter {
        private List<SmsStore.Message> messages = java.util.Collections.emptyList();
        private final Page listPage = page;

        void setMessages(List<SmsStore.Message> messages) {
            this.messages = messages;
            notifyDataSetChanged();
        }

        @Override public int getCount() {
            return messages.size();
        }

        @Override public SmsStore.Message getItem(int position) {
            return messages.get(position);
        }

        @Override public long getItemId(int position) {
            SmsStore.Message message = getItem(position);
            boolean conversations = listPage == Page.HOME || listPage == Page.ARCHIVE
                    || (listPage == Page.SEARCH && !searchByText);
            return conversations ? message.thread() : message.id();
        }

        int indexOf(long key) {
            if (key >= 0) {
                for (int i = 0; i < getCount(); i++) {
                    if (getItemId(i) == key) {
                        return i;
                    }
                }
            }
            return -1;
        }

        @Override public boolean hasStableIds() {
            return true;
        }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            PreviewRow row = recycled instanceof PreviewRow reusable ? reusable : new PreviewRow();
            row.bind(getItem(position));
            return row;
        }
    }

    private final class PreviewRow extends LinearLayout {
        private final TextView avatar;
        private final ImageView avatarPhoto;
        private final ImageView pin;
        private final TextView sender;
        private final TextView stamp;
        private final TextView preview;
        private final TextView badge;
        private final TextView selectionMark;

        PreviewRow() {
            super(MainActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(12), dp(13), dp(12), dp(13));
            setMinimumHeight(dp(74));
            avatar = text("", 17, palette.accent());
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(shape(palette.tint(), 25));
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout avatarBox = new FrameLayout(MainActivity.this);
            avatarBox.addView(avatar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            avatarPhoto = new ImageView(MainActivity.this);
            avatarPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatarPhoto.setBackground(shape(palette.tint(), 25));
            avatarPhoto.setClipToOutline(true);
            avatarPhoto.setVisibility(View.INVISIBLE);
            avatarPhoto.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            avatarBox.addView(avatarPhoto, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LayoutParams avatarParams = new LayoutParams(dp(42), dp(42));
            avatarParams.setMarginEnd(dp(12));
            addView(avatarBox, avatarParams);
            LinearLayout content = column();
            addView(content, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout top = new LinearLayout(MainActivity.this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            pin = new ImageView(MainActivity.this);
            pin.setImageResource(R.drawable.ic_pin);
            pin.setImageTintList(ColorStateList.valueOf(palette.accent()));
            pin.setContentDescription("سنجاق‌شده");
            pin.setVisibility(View.GONE);
            LayoutParams pinParams = new LayoutParams(dp(16), dp(16));
            pinParams.setMarginEnd(dp(5));
            top.addView(pin, pinParams);
            sender = text("", 16, palette.ink());
            sender.setMaxLines(1);
            sender.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(sender, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            stamp = text("", 12, palette.muted());
            LayoutParams stampParams = new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stampParams.setMarginStart(dp(6));
            top.addView(stamp, stampParams);
            content.addView(top);
            preview = text("", 14, palette.muted());
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            content.addView(preview);
            badge = text("", 12, Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            LayoutParams badgeParams = new LayoutParams(dp(26), dp(26));
            badgeParams.setMarginStart(dp(8));
            addView(badge, badgeParams);
            selectionMark = text("", 20, palette.accent());
            selectionMark.setGravity(Gravity.CENTER);
            LayoutParams selectionParams = new LayoutParams(dp(28), dp(28));
            selectionParams.setMarginStart(dp(6));
            addView(selectionMark, selectionParams);
            selectionMark.setVisibility(View.GONE);
        }

        void bind(SmsStore.Message message) {
            setBackground(outlined(isMessageSelected(message) ? palette.tint() : palette.surface(), 19));
            setActivated(isMessageSelected(message));
            selectionMark.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            selectionMark.setText(isMessageSelected(message) ? "✓" : "○");
            selectionMark.setContentDescription(isMessageSelected(message) ? "انتخاب شده" : "انتخاب نشده");
            String address = addressOf(message);
            ContactsDirectory.Entry entry = contacts == null ? null : contacts.lookup(address);
            String name = contactName(address);
            bindAvatar(name, entry);
            pin.setVisibility(message.pinned() ? View.VISIBLE : View.GONE);
            sender.setText(name);
            sender.setTypeface(message.unread() ? vazirBold : vazir);
            stamp.setText(formatTime(message.date(), DateUtils.isToday(message.date()) ? "HH:mm" : "MM/dd"));
            stamp.setTextColor(message.unread() ? palette.accent() : palette.muted());
            stamp.setVisibility(View.VISIBLE);
            preview.setText(message.body());
            preview.setTextSize(14 + smsTextSize.offset);
            showBadge(message.unreadCount(), message.manualUnread());
        }

        void bindContact(ContactsDirectory.Entry entry) {
            setBackground(outlined(palette.surface(), 19));
            setActivated(false);
            selectionMark.setVisibility(View.GONE);
            String name = PhoneNumbers.display(TextUtils.isEmpty(entry.name()) ? entry.number() : entry.name());
            bindAvatar(name, entry);
            pin.setVisibility(View.GONE);
            sender.setText(name);
            preview.setText(PhoneNumbers.display(entry.number()));
            preview.setTextSize(14);
            stamp.setVisibility(View.GONE);
            showBadge(0, false);
        }

        private void showBadge(int count, boolean manual) {
            badge.setVisibility(count > 0 || manual ? View.VISIBLE : View.GONE);
            if (count == 0 && !manual) {
                return;
            }
            int diameter = dp(count > 0 ? 26 : 10);
            ViewGroup.LayoutParams params = badge.getLayoutParams();
            params.width = diameter;
            params.height = diameter;
            badge.setLayoutParams(params);
            badge.setBackground(shape(UNREAD_BLUE, 30));
            badge.setText(count == 0 ? "" : count > 10 ? "\u200e+۱۰" : String.format(PERSIAN, "%d", count));
            badge.setContentDescription(count == 0 ? "خوانده‌نشده"
                    : count > 10 ? "بیش از ده پیام خوانده‌نشده"
                    : String.format(PERSIAN, "%d پیام خوانده‌نشده", count));
        }

        private void bindAvatar(String name, ContactsDirectory.Entry entry) {
            int firstLetter = name.codePoints().filter(Character::isLetter).findFirst().orElse(0x260E);
            avatar.setText(new String(Character.toChars(firstLetter)));
            showContactPhoto(avatarPhoto, entry == null ? null : entry.photo(), View.INVISIBLE);
        }
    }

    private void showConversationActions(SmsStore.Message message, boolean archived) {
        String archiveAction = archived ? "بازگرداندن به مکالمه‌ها" : "بایگانی مکالمه";
        String readAction = message.unread() ? "علامت‌گذاری به‌عنوان خوانده‌شده" : "علامت‌گذاری به‌عنوان خوانده‌نشده";
        String pinAction = message.pinned() ? "برداشتن سنجاق" : "سنجاق کردن مکالمه";
        String[] actions = archived ? new String[]{archiveAction, readAction, "حذف مکالمه", "انتخاب چندتایی"}
                : new String[]{pinAction, archiveAction, readAction, "حذف مکالمه", "انتقال مکالمه به تبلیغات", "انتخاب چندتایی"};
        boolean allowBulk = page != Page.SEARCH || !searchByText;
        String[] visibleActions = allowBulk ? actions : java.util.Arrays.copyOf(actions, actions.length - 1);
        showOptions(contactName(addressOf(message)), visibleActions, option -> {
            if (allowBulk && option == actions.length - 1) {
                beginSelection(message);
                return;
            }
            if (!archived && option == 0) {
                boolean pinned = !message.pinned();
                changeMessages(() -> store.setPinned(message.thread(), pinned),
                        pinned ? "مکالمه سنجاق شد." : "سنجاق مکالمه برداشته شد.");
                return;
            }
            int action = archived ? option : option - 1;
            if (action == 2) {
                confirmDelete(message, true);
                return;
            }
            if (action == 3) {
                moveToAds(message);
                return;
            }
            changeMessages(() -> {
                if (action == 0) {
                    store.setArchived(message, !archived);
                } else if (message.unread()) {
                    cancelNotifications(store.markConversationRead(message.thread()));
                } else {
                    store.setManualUnread(message);
                }
            }, null);
        });
    }

    private void confirmDelete(SmsStore.Message message, boolean wholeConversation) {
        String title = wholeConversation ? "حذف مکالمه" : "حذف پیامک";
        String description = wholeConversation ? "همهٔ پیامک‌های قابل مشاهدهٔ این مکالمه از گوشی حذف می‌شوند."
                : "این پیامک از گوشی حذف می‌شود.";
        messageDialog(title, description,
                new DialogAction("حذف", true, true, () -> changeMessages(() -> {
                    if (wholeConversation) {
                        cancelNotifications(store.deleteConversation(message.thread()));
                    } else {
                        store.deleteMessage(message);
                        SmsNotifications.cancel(this, message.id());
                    }
                }, "حذف شد.")), new DialogAction("انصراف", false, false, null));
    }

    private void changeMessages(Runnable action, String success) {
        applyChange(() -> {
            action.run();
            return null;
        }, success);
    }

    private void applyChange(Supplier<Runnable> action, String success) {
        LinearLayout source = root;
        work.execute(() -> {
            try {
                Runnable undo = action.get();
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        if (undo != null && root == source && resumed) {
                            showUndo(success, undo);
                        } else if (success != null) {
                            toast(success);
                        }
                        refresh();
                    }
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        toast("تغییر پیامک‌ها انجام نشد.");
                        refresh();
                    }
                });
            }
        });
    }

    private boolean selectingConversations() {
        return page == Page.HOME || page == Page.ARCHIVE || (page == Page.SEARCH && !searchByText);
    }

    private long selectionKey(SmsStore.Message message) {
        return selectingConversations() ? message.thread() : message.id();
    }

    private boolean isMessageSelected(SmsStore.Message message) {
        return selectionMode && selectedMessages.containsKey(selectionKey(message));
    }

    private void createSelectionBar() {
        selectionBar = column();
        selectionBar.setVisibility(View.GONE);
        LinearLayout controls = equalHeightButtonRow();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        Button cancel = button("لغو انتخاب", false, this::endSelection);
        Button all = button("انتخاب همه", false, () -> {
            BaseAdapter adapter = previewAdapter != null ? previewAdapter : historyAdapter;
            if (adapter != null && !deletingSelection) {
                for (int i = 0; i < adapter.getCount(); i++) {
                    SmsStore.Message message = (SmsStore.Message) adapter.getItem(i);
                    selectedMessages.put(selectionKey(message), message);
                }
                updateSelection();
            }
        });
        controls.addView(all, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        cancelParams.setMarginStart(dp(8));
        controls.addView(cancel, cancelParams);
        add(selectionBar, controls, 6);
        deleteSelectedButton = button("حذف انتخاب‌شده‌ها", true, this::confirmBulkDelete);
        add(selectionBar, deleteSelectedButton, 8);
        add(root, selectionBar, 0);
    }

    private void beginSelection(SmsStore.Message message) {
        if (selectionBar == null || deletingSelection) {
            return;
        }
        hideKeyboard();
        selectionMode = true;
        selectedMessages.clear();
        selectedMessages.put(selectionKey(message), message);
        selectionBar.setVisibility(View.VISIBLE);
        updateSelection();
    }

    private void toggleSelection(SmsStore.Message message) {
        if (deletingSelection) {
            return;
        }
        long key = selectionKey(message);
        if (selectedMessages.remove(key) == null) {
            selectedMessages.put(key, message);
        }
        updateSelection();
    }

    private void endSelection() {
        selectionMode = false;
        selectedMessages.clear();
        if (selectionBar != null) {
            selectionBar.setVisibility(View.GONE);
        }
        updateSelection();
    }

    private void updateSelection() {
        if (deleteSelectedButton != null) {
            deleteSelectedButton.setText(deletingSelection ? "در حال حذف موارد…"
                    : String.format(PERSIAN, "حذف %d مورد انتخاب‌شده", selectedMessages.size()));
            deleteSelectedButton.setEnabled(!selectedMessages.isEmpty() && !deletingSelection);
        }
        if (previewAdapter != null) {
            previewAdapter.notifyDataSetChanged();
        }
        if (historyAdapter != null) {
            historyAdapter.notifyDataSetChanged();
        }
    }

    private void confirmBulkDelete() {
        if (selectedMessages.isEmpty() || deletingSelection) {
            return;
        }
        boolean wholeConversation = selectingConversations();
        List<SmsStore.Message> messages = new ArrayList<>(selectedMessages.values());
        String kind = wholeConversation ? "مکالمه" : "پیامک";
        String description = wholeConversation
                ? String.format(PERSIAN, "همهٔ پیامک‌های قابل مشاهدهٔ %d مکالمهٔ انتخاب‌شده از گوشی حذف می‌شوند.", messages.size())
                : String.format(PERSIAN, "%d پیامک انتخاب‌شده از گوشی حذف می‌شوند.", messages.size());
        messageDialog("حذف گروهی " + kind, description,
                new DialogAction("حذف", true, true, () -> {
                    deletingSelection = true;
                    updateSelection();
                    work.execute(() -> {
                        int failures = 0;
                        for (SmsStore.Message message : messages) {
                            try {
                                deleteSelectedRecord(message, wholeConversation);
                            } catch (RuntimeException unavailable) {
                                failures++;
                            }
                        }
                        int failed = failures;
                        runOnUiThread(() -> {
                            deletingSelection = false;
                            if (!isDestroyed()) {
                                endSelection();
                                toast(failed == 0 ? "موارد انتخاب‌شده حذف شدند."
                                        : String.format(PERSIAN, "%d مورد حذف نشد.", failed));
                                refresh();
                            }
                        });
                    });
                }), new DialogAction("انصراف", false, false, null));
    }

    private void deleteSelectedRecord(SmsStore.Message message, boolean wholeConversation) {
        if (wholeConversation) {
            cancelNotifications(store.deleteConversation(message.thread()));
        } else {
            store.deleteMessage(message);
            SmsNotifications.cancel(this, message.id());
        }
    }

    private void showSearchConversationActions(SmsStore.Message message) {
        work.execute(() -> {
            try {
                List<SmsStore.Message> candidates = store.conversations(false, message.thread());
                boolean archived = candidates.isEmpty();
                List<SmsStore.Message> result = archived ? store.conversations(true, message.thread()) : candidates;
                runOnUiThread(() -> {
                    if (!isDestroyed() && page == Page.SEARCH && !result.isEmpty()) {
                        showConversationActions(result.get(0), archived);
                    }
                });
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> toast("خواندن مکالمه ممکن نبود."));
            }
        });
    }

    private final class HistoryAdapter extends BaseAdapter {
        private final List<SmsStore.Message> messages = new ArrayList<>();

        void setMessages(List<SmsStore.Message> newest) {
            messages.clear();
            messages.addAll(newest);
            java.util.Collections.reverse(messages);
            notifyDataSetChanged();
        }

        int indexOf(long id) {
            if (id >= 0) {
                for (int i = 0; i < messages.size(); i++) {
                    if (messages.get(i).id() == id) {
                        return i;
                    }
                }
            }
            return -1;
        }

        @Override public int getCount() { return messages.size(); }
        @Override public SmsStore.Message getItem(int position) { return messages.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id(); }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            HistoryRow row = recycled instanceof HistoryRow reusable ? reusable : new HistoryRow();
            SmsStore.Message message = getItem(position);
            String day = formatTime(message.date(), "yyyy/MM/dd");
            boolean newDay = position == 0
                    || !day.equals(formatTime(getItem(position - 1).date(), "yyyy/MM/dd"));
            row.bind(message, newDay ? (DateUtils.isToday(message.date()) ? "امروز" : day) : "");
            return row;
        }
    }

    private final class HistoryRow extends LinearLayout {
        private final TextView separator;
        private final LinearLayout bubble;
        private final TextView body;
        private final TextView stamp;
        private final TextView simInfo;
        private final TextView selectionMark;

        HistoryRow() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            separator = text("", 12, palette.muted());
            separator.setGravity(Gravity.CENTER);
            add(this, separator, 12);
            bubble = card(palette.surface());
            body = text("", 16 + smsTextSize.offset, palette.ink());
            body.setMaxWidth(Math.max(dp(120), getResources().getDisplayMetrics().widthPixels - dp(122)));
            bubble.addView(body);
            stamp = text("", 12, palette.muted());
            bubble.addView(stamp);
            simInfo = text("", 12, palette.muted());
            simInfo.setMaxWidth(body.getMaxWidth());
            simInfo.setPadding(0, dp(4), 0, 0);
            bubble.addView(simInfo);
            selectionMark = text("", 15, palette.accent());
            bubble.addView(selectionMark);
            LayoutParams params = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(12);
            addView(bubble, params);
        }

        void bind(SmsStore.Message message, String day) {
            boolean incoming = message.type() == MESSAGE_TYPE_INBOX;
            separator.setVisibility(day.isEmpty() ? View.GONE : View.VISIBLE);
            separator.setText(day);
            int fill = message.id() == highlightedMessage ? palette.disabled()
                    : incoming ? palette.surface() : palette.tint();
            GradientDrawable bubbleBackground = shape(fill, 22);
            if (isMessageSelected(message)) {
                bubbleBackground.setStroke(dp(2), palette.accent());
            }
            bubble.setBackground(bubbleBackground);
            LayoutParams params = (LayoutParams) bubble.getLayoutParams();
            params.gravity = incoming ? Gravity.START : Gravity.END;
            bubble.setLayoutParams(params);
            body.setText(linkedBody(message.body()));
            selectionMark.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            selectionMark.setText(isMessageSelected(message) ? "✓ انتخاب شده" : "○ انتخاب نشده");
            boolean showSim = incoming && message.id() == expandedSimMessage && expandedSimLabel != null;
            simInfo.setVisibility(showSim ? View.VISIBLE : View.GONE);
            simInfo.setText(showSim ? expandedSimLabel : "");
            String state = switch (message.type()) {
                case MESSAGE_TYPE_OUTBOX, MESSAGE_TYPE_QUEUED -> " · در حال ارسال";
                case MESSAGE_TYPE_FAILED -> " · ارسال ناموفق";
                case MESSAGE_TYPE_DRAFT -> " · پیش‌نویس";
                default -> "";
            };
            stamp.setText(formatTime(message.date(), "HH:mm") + state);
        }

        String linkAt(float rawX, float rawY) {
            if (!(body.getText() instanceof Spanned spans)) {
                return null;
            }
            Layout layout = body.getLayout();
            int[] location = new int[2];
            body.getLocationOnScreen(location);
            float x = rawX - location[0] - body.getTotalPaddingLeft() + body.getScrollX();
            float y = rawY - location[1] - body.getTotalPaddingTop() + body.getScrollY();
            if (layout == null || y < 0 || y >= layout.getHeight()) {
                return null;
            }
            int line = layout.getLineForVertical((int) y);
            if (x < layout.getLineLeft(line) || x >= layout.getLineRight(line)) {
                return null;
            }
            int offset = layout.getOffsetForHorizontal(line, x);
            for (SmsLink link : spans.getSpans(offset, offset, SmsLink.class)) {
                if (offset >= spans.getSpanStart(link) && offset < spans.getSpanEnd(link)) {
                    return link.url;
                }
            }
            return null;
        }
    }

    private SpannableString linkedBody(String value) {
        SpannableString text = new SpannableString(value == null ? "" : value);
        Linkify.addLinks(text, Linkify.WEB_URLS);
        for (URLSpan link : text.getSpans(0, text.length(), URLSpan.class)) {
            int start = text.getSpanStart(link);
            int end = text.getSpanEnd(link);
            text.removeSpan(link);
            if (isWebLink(link.getURL())) {
                text.setSpan(new SmsLink(link.getURL()), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return text;
    }

    private boolean hasLinks(String value) {
        SpannableString text = linkedBody(value);
        return text.getSpans(0, text.length(), SmsLink.class).length > 0;
    }

    private void chooseMessageLink(String body) {
        SpannableString value = linkedBody(body);
        SmsLink[] links = value.getSpans(0, value.length(), SmsLink.class);
        if (links.length == 1) {
            confirmLink(links[0].url);
        } else if (links.length > 1) {
            String[] labels = new String[links.length];
            for (int i = 0; i < links.length; i++) {
                labels[i] = links[i].url;
            }
            showOptions("انتخاب پیوند", labels, choice -> confirmLink(labels[choice]));
        }
    }

    private final class SmsLink extends ClickableSpan {
        private final String url;
        SmsLink(String url) {
            this.url = url;
        }
        @Override public void onClick(View view) {
            confirmLink(url);
        }
        @Override public void updateDrawState(android.text.TextPaint paint) {
            paint.setColor(palette.accent());
            paint.setUnderlineText(true);
        }
    }

    private boolean isWebLink(String value) {
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme();
        return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                && !TextUtils.isEmpty(uri.getHost());
    }

    private void confirmLink(String url) {
        if (!isWebLink(url)) {
            return;
        }
        if (getSharedPreferences("appearance", MODE_PRIVATE).getBoolean("skip_link_confirmation", false)) {
            openWebLink(url);
            return;
        }
        LinearLayout content = column();
        TextView destination = text(url, 14, palette.ink());
        destination.setTextDirection(View.TEXT_DIRECTION_LTR);
        destination.setPadding(dp(8), dp(8), dp(8), dp(8));
        add(content, text("این پیوند در مرورگر گوشی باز می‌شود. از باز کردن آن مطمئن هستید؟", 15, palette.ink()), 8);
        add(content, destination, 12);
        CheckBox remember = new CheckBox(this);
        remember.setText("دفعات بعد برای باز کردن پیوندها نپرس");
        remember.setTypeface(vazir);
        remember.setTextColor(palette.ink());
        remember.setButtonTintList(ColorStateList.valueOf(palette.accent()));
        add(content, remember, 0);
        presentDialog(new Dialog(this), "باز کردن پیوند", popupScroll(content),
                new DialogAction("باز کردن", true, false, () -> {
                    if (remember.isChecked()) {
                        getSharedPreferences("appearance", MODE_PRIVATE).edit()
                                .putBoolean("skip_link_confirmation", true).apply();
                    }
                    openWebLink(url);
                }), new DialogAction("انصراف", false, false, null));
    }

    private void openWebLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException unavailable) {
            toast("مرورگری برای باز کردن پیوند پیدا نشد.");
        }
    }

    private void openThread(long id, String destination) {
        openThread(id, destination, -1, Page.HOME);
    }

    private void openThread(long id, String destination, long highlight, Page parent) {
        openThread(id, destination, highlight, parent, "");
    }

    private void openThread(long id, String destination, long highlight, Page parent, String body) {
        hideKeyboard();
        thread = id;
        address = destination;
        highlightedMessage = highlight;
        expandedSimMessage = -1;
        expandedSimLabel = null;
        historyLimit = HISTORY_BATCH;
        historyAnchorPosition = -1;
        threadParent = parent;
        draftText = body;
        initialThreadScroll = true;
        page = Page.THREAD;
        render();
    }

    private void openCompose(String body) {
        hideKeyboard();
        composeParent = page;
        address = "";
        draftText = body;
        page = Page.COMPOSE;
        render();
    }

    private void showMessageActions(SmsStore.Message message) {
        String body = message.body();
        List<String> options = new ArrayList<>(List.of("کپی متن", "ارسال برای دیگری", "حذف پیامک", "انتخاب چندتایی"));
        if (page == Page.SEARCH) {
            options.add("گزینه‌های مکالمه");
        }
        if (hasLinks(body)) {
            options.add("باز کردن پیوند");
        }
        showOptions("پیامک", options.toArray(new String[0]), option -> {
            if (option == 0) {
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("پیامک", body == null ? "" : body));
                if (Build.VERSION.SDK_INT < 33) {
                    toast("متن کپی شد.");
                }
            } else if (option == 1 && body != null) {
                openCompose(body);
            } else if (option == 2) {
                confirmDelete(message, false);
            } else if (option == 3) {
                beginSelection(message);
            } else if (page == Page.SEARCH && option == 4) {
                showSearchConversationActions(message);
            } else {
                chooseMessageLink(body);
            }
        });
    }

    private void showOptions(String title, String[] choices, java.util.function.IntConsumer onSelect) {
        showChoices(title, choices, -1, null, onSelect, new DialogAction("بستن", false, false, null));
    }

    private record DialogAction(String title, boolean primary, boolean destructive, Runnable action) {}

    private void messageDialog(String title, String message, DialogAction... actions) {
        messageDialog(title, message, 15, actions);
    }

    private void messageDialog(String title, String message, int size, DialogAction... actions) {
        TextView details = text(message, size, palette.ink());
        details.setTextIsSelectable(false);
        details.setPadding(dp(14), dp(12), dp(14), dp(12));
        details.setBackground(shape(palette.paper(), 16));
        presentDialog(new Dialog(this), title, popupScroll(details), actions);
    }

    private void showChoices(String title, String[] choices, int selected, int[] colors,
                             java.util.function.IntConsumer onSelect, DialogAction... actions) {
        Dialog dialog = new Dialog(this);
        LinearLayout items = column();
        for (int i = 0; i < choices.length; i++) {
            int choice = i;
            boolean checked = choice == selected;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setMinimumHeight(dp(52));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor()),
                    outlined(checked ? palette.tint() : palette.paper(), 16), null));
            if (colors != null) {
                View swatch = new View(this);
                GradientDrawable chip = shape(colors[i], 20);
                chip.setStroke(dp(1), palette.outline());
                swatch.setBackground(chip);
                LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(dp(24), dp(24));
                swatchParams.setMarginEnd(dp(12));
                row.addView(swatch, swatchParams);
            }
            TextView label = text(choices[i], 15, choices[i].startsWith("حذف") ? palette.danger() : palette.ink());
            label.setTypeface(checked ? vazirBold : vazir);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (checked) {
                TextView check = text("✓", 17, palette.accent());
                check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                row.addView(check);
                row.setContentDescription(choices[i] + "، انتخاب‌شده");
            }
            row.setFocusable(true);
            row.setOnClickListener(view -> {
                dialog.dismiss();
                onSelect.accept(choice);
            });
            add(items, row, i + 1 == choices.length ? 0 : 8);
        }
        presentDialog(dialog, title, popupScroll(items), actions);
    }

    private int popupBodyHeight(int desiredDp) {
        return Math.min(dp(desiredDp), (int) (getResources().getDisplayMetrics().heightPixels * 0.43));
    }

    private ScrollView popupScroll(View content) {
        ScrollView viewport = new ScrollView(this) {
            @Override protected void onMeasure(int width, int height) {
                int limit = popupBodyHeight(360);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) {
                    limit = Math.min(limit, MeasureSpec.getSize(height));
                }
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        viewport.addView(content);
        return viewport;
    }

    private void presentDialog(Dialog dialog, String title, View content, DialogAction... actions) {
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = column();
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        panel.setBackground(outlined(palette.surface(), 28));
        panel.setPadding(dp(22), dp(20), dp(22), dp(18));
        panel.setFocusableInTouchMode(true);
        TextView heading = text(title, 21, palette.ink());
        heading.setTypeface(vazirBold);
        if (Build.VERSION.SDK_INT >= 28) {
            heading.setAccessibilityHeading(true);
        }
        add(panel, heading, 16);
        add(panel, content, 16);

        List<DialogAction> visible = new ArrayList<>();
        for (DialogAction action : actions) {
            if (action != null) {
                visible.add(action);
            }
        }
        boolean verticalFooter = visible.size() > 2 || largeSystemText();
        LinearLayout footer = verticalFooter ? column() : equalHeightButtonRow();
        for (int i = 0; i < visible.size(); i++) {
            DialogAction action = visible.get(i);
            Button control = button(action.title(), action.primary(), () -> {
                dialog.dismiss();
                if (action.action() != null) {
                    action.action().run();
                }
            });
            if (action.destructive()) {
                control.setTextColor(action.primary() ? Color.WHITE : palette.danger());
                if (action.primary()) {
                    control.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff),
                            shape(palette.dark() ? 0xff9f303c : palette.danger(), 16), null));
                }
            }
            if (verticalFooter) {
                add(footer, control, i + 1 == visible.size() ? 0 : 8);
            } else {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                if (i > 0) {
                    params.setMarginStart(dp(10));
                }
                footer.addView(control, params);
            }
        }
        add(panel, footer, 0);
        dialog.setContentView(panel);
        dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        dialog.getWindow().setDimAmount(palette.dark() ? 0.72f : 0.52f);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(490),
                getResources().getDisplayMetrics().widthPixels - dp(36)), ViewGroup.LayoutParams.WRAP_CONTENT);
        panel.requestFocus();
    }

    private void navigateBack() {
        hideKeyboard();
        if (selectionMode) {
            endSelection();
            return;
        }
        if (page == Page.PRIVACY) {
            closePrivacy();
            return;
        } else if (page == Page.THREAD) {
            page = threadParent;
        } else if (page == Page.COMPOSE) {
            page = composeParent;
            if (page == Page.THREAD) {
                address = "";
                initialThreadScroll = true;
            }
        } else {
            goHome();
            return;
        }
        draftText = "";
        highlightedMessage = -1;
        render();
    }

    private void goHome() {
        hideKeyboard();
        page = Page.HOME;
        draftText = "";
        draftPhrases = null;
        draftWhitelist = null;
        draftOptOut11 = null;
        searchQuery = "";
        render();
    }

    private void openPrivacy(boolean requestSmsRole) {
        hideKeyboard();
        if (recipient != null) {
            address = recipient.getText().toString();
        }
        if (draft != null) {
            draftText = draft.getText().toString();
        }
        rememberFilterDraft();
        privacyParent = page;
        requestingSmsRole = requestSmsRole;
        page = Page.PRIVACY;
        render();
    }

    private void rememberFilterDraft() {
        if (phrases != null) {
            draftPhrases = phrases.getText().toString();
            draftWhitelist = whitelist.getText().toString();
            draftOptOut11 = optOut11.isChecked();
        }
    }

    private void showPrivacy() {
        toolbar("حریم خصوصی", null, null);
        list(null);
        add(rows, text(getString(R.string.privacy_intro), 16, palette.ink()), 16);
        addPrivacySection("دسترسی به پیامک و مخاطبان", R.string.privacy_sms);
        addPrivacySection("پردازش و نگهداری داده‌ها", R.string.privacy_storage);
        addPrivacySection("ارسال پیامک و اعلان‌ها", R.string.privacy_sending);
        addPrivacySection("کنترل دسترسی و حذف داده‌ها", R.string.privacy_controls);
        if (requestingSmsRole && !SmsStore.isDefault(this)) {
            add(root, button("ادامه و انتخاب در اندروید", true, this::requestRole), 0);
        }
    }

    private void addPrivacySection(String title, int description) {
        TextView heading = text(title, 16, palette.ink());
        heading.setTypeface(vazirBold);
        add(rows, heading, 4);
        add(rows, text(getString(description), 15, palette.muted()), 14);
    }

    private void closePrivacy() {
        page = privacyParent;
        requestingSmsRole = false;
        wasDefault = SmsStore.isDefault(this);
        render();
    }

    private void requestRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_SMS)) {
                startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_SMS), ROLE_REQUEST);
                return;
            }
        } else {
            Intent intent = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                    .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivityForResult(intent, ROLE_REQUEST);
                return;
            }
        }
        toast("این دستگاه امکان انتخاب پیام‌رسان پیش‌فرض را ندارد.");
    }

    private void notificationSettings() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        Intent settings = new Intent(manager.areNotificationsEnabled()
                ? Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS : Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, SmsNotifications.CHANNEL);
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException unavailable) {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    private void showHistoryChoice(SmsStore.HistoryMode selected) {
        if (!SmsStore.isDefault(this)) {
            openPrivacy(true);
            return;
        }
        if (savingHistory) {
            return;
        }
        choosingHistory = true;
        RadioGroup choices = new RadioGroup(this);
        choices.setOrientation(RadioGroup.VERTICAL);
        String[] labels = {"انتقال پیامک‌های فعلی گوشی", "بازیابی پیامک‌های حذف‌شده (در صورت دسترسی)", "شروع تازه"};
        SmsStore.HistoryMode[] modes = SmsStore.HistoryMode.values();
        for (int i = 0; i < modes.length; i++) {
            RadioButton radio = new RadioButton(this);
            radio.setId(i + 1);
            radio.setTypeface(vazir);
            radio.setTextColor(palette.ink());
            radio.setTextSize(15);
            radio.setButtonTintList(ColorStateList.valueOf(palette.accent()));
            radio.setText(labels[i]);
            radio.setPadding(dp(6), dp(12), dp(6), dp(12));
            choices.addView(radio, new RadioGroup.LayoutParams(-1, -2));
        }
        choices.check(selected.ordinal() + 1);
        LinearLayout content = column();
        add(content, text("انتخاب کنید پیامک‌های قبلی گوشی چگونه در اندور نمایش داده شوند.", 15, palette.muted()), 8);
        add(content, choices, 0);
        Dialog dialog = new Dialog(this);
        dialog.setCancelable(historyMode != null);
        dialog.setOnCancelListener(ignored -> choosingHistory = false);
        presentDialog(dialog, "نمایش پیامک‌های پیشین", popupScroll(content),
                new DialogAction("ادامه", true, false,
                        () -> confirmHistoryChoice(modes[choices.getCheckedRadioButtonId() - 1])),
                historyMode == null ? null : new DialogAction("انصراف", false, false, () -> choosingHistory = false));
    }

    private void confirmHistoryChoice(SmsStore.HistoryMode mode) {
        String description = switch (mode) {
            case CURRENT -> "پیامک‌های موجود در مخزن مشترک اندروید نمایش داده می‌شوند. اگر برنامهٔ قبلی پیامکی را فقط پنهان کرده باشد، اندروید ممکن است آن را هم در اختیار اندور قرار دهد.";
            case ALL_AVAILABLE -> "تمام پیامک‌هایی که مخزن اندروید هنوز در اختیار برنامه قرار می‌دهد نمایش داده می‌شوند. پیامک‌های واقعاً حذف‌شده یا اطلاعات خصوصی برنامهٔ قبلی قابل بازیابی نیستند. ممکن است نتیجه مانند گزینهٔ اول باشد.";
            case FRESH -> "تمام پیامک‌های موجود در این لحظه از فهرست، جست‌وجو، بایگانی و تبلیغات اندور پنهان می‌شوند. پیامک‌های جدید نمایش داده می‌شوند. پیام‌های قبلی روی گوشی باقی می‌مانند و با تغییر این گزینه دوباره قابل نمایش هستند.";
        };
        Dialog dialog = new Dialog(this);
        dialog.setCancelable(false);
        presentDialog(dialog, "تأیید انتخاب", popupScroll(text(description, 15, palette.ink())),
                new DialogAction("تأیید و ادامه", true, false, () -> applyHistoryChoice(mode)),
                new DialogAction("انتخاب دوباره", false, false, () -> showHistoryChoice(mode)));
    }

    private void applyHistoryChoice(SmsStore.HistoryMode mode) {
        choosingHistory = false;
        savingHistory = true;
        request++;
        work.execute(() -> {
            try {
                store.chooseHistory(mode);
                runOnUiThread(() -> {
                    savingHistory = false;
                    historyMode = mode;
                    if (!isDestroyed()) {
                        previewLoaded = false;
                        listAnchors.clear();
                        goHome();
                        toast("نحوهٔ نمایش پیامک‌ها ذخیره شد.");
                    }
                });
            } catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    savingHistory = false;
                    if (!isDestroyed()) {
                        toast("تنظیم نمایش پیامک‌ها ذخیره نشد.");
                        showHistoryChoice(mode);
                    }
                });
            }
        });
    }

    private void defaultSmsSettings() {
        rememberFilterDraft();
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (ActivityNotFoundException unavailable) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void toolbar(String title, String action, Runnable onAction) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text(title, 24, palette.ink());
        if (page == Page.THREAD) {
            threadTitle = heading;
            threadPhoto = new ImageView(this);
            threadPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
            threadPhoto.setBackground(shape(palette.tint(), 25));
            threadPhoto.setClipToOutline(true);
            threadPhoto.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            threadPhoto.setVisibility(View.GONE);
            LinearLayout.LayoutParams image = new LinearLayout.LayoutParams(dp(42), dp(42));
            image.setMarginEnd(dp(8));
            bar.addView(threadPhoto, image);
            if (!address.isEmpty()) {
                updateThreadContact();
            }
        }
        heading.setTypeface(vazirBold);
        heading.setMaxLines(1);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (page != Page.HOME) {
            LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            backParams.setMarginStart(dp(10));
            bar.addView(button("بازگشت", false, this::navigateBack), backParams);
        } else if (action != null) {
            bar.addView(button(action, false, onAction));
        }
        add(root, bar, 12);
    }

    private void list(String summary) {
        if (summary != null) {
            add(root, text(summary, 14, palette.muted()), 8);
        }
        if (page == Page.THREAD) {
            createHistoryList();
            return;
        }
        if (page != Page.SETTINGS && page != Page.PRIVACY) {
            createPreviewList(null);
            return;
        }
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        rows = column();
        scroll.addView(rows);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void createPreviewList(View header) {
        previewPage = page;
        createSelectionBar();
        FrameLayout panel = new FrameLayout(this);
        previewPanel = panel;
        previews = new ListView(this);
        previews.setDivider(new ColorDrawable(Color.TRANSPARENT));
        previews.setDividerHeight(dp(6));
        previews.setDrawSelectorOnTop(true);
        previews.setSelector(new RippleDrawable(ColorStateList.valueOf(rippleColor()), null,
                shape(palette.surface(), 18)));
        previews.setOnItemClickListener((parent, view, position, id) -> {
            if (parent.getItemAtPosition(position) instanceof SmsStore.Message message) {
                if (selectionMode) {
                    toggleSelection(message);
                } else {
                    openPreview(message);
                }
            }
        });
        previews.setOnItemLongClickListener((parent, view, position, id) -> {
            if (parent.getItemAtPosition(position) instanceof SmsStore.Message message) {
                if (selectionMode) {
                    toggleSelection(message);
                } else if (page == Page.SEARCH || !previews.isInTouchMode()) {
                    previewActions(message);
                }
            }
            return true;
        });
        panel.addView(previews, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewHint = text(page == Page.SEARCH && searchQuery.isEmpty()
                ? emptyMessage() : "در حال خواندن پیامک‌ها…", 15, palette.muted());
        previewHint.setPadding(0, dp(8), 0, 0);
        if (header != null) {
            previews.addHeaderView(header, null, false);
            LinearLayout emptyRow = column();
            add(emptyRow, previewHint, 0);
            previews.addFooterView(emptyRow, null, false);
        } else {
            panel.addView(previewHint, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
            previews.setEmptyView(previewHint);
        }
        previewAdapter = new PreviewAdapter();
        previews.setAdapter(previewAdapter);
        if (page == Page.HOME || page == Page.ADS || page == Page.ARCHIVE) {
            installSwipe();
        }
        root.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void createHistoryList() {
        createSelectionBar();
        FrameLayout panel = new FrameLayout(this);
        history = new ListView(this);
        history.setDivider(null);
        history.setStackFromBottom(true);
        history.setSelector(android.R.color.transparent);
        olderHistory = button("نمایش پیامک‌های قدیمی‌تر", false, () -> {
            View first = history.getChildAt(0);
            historyAnchorPosition = Math.max(0, history.getFirstVisiblePosition() - 1);
            historyAnchorTop = first == null ? 0 : first.getTop();
            if (history.getFirstVisiblePosition() == 0) {
                historyAnchorTop += olderHistory.getHeight();
            }
            historyLimit = Math.max(historyLimit, historyAdapter.getCount()) + HISTORY_BATCH;
            refresh();
        });
        olderHistory.setVisibility(View.GONE);
        history.addHeaderView(olderHistory, null, false);
        historyAdapter = new HistoryAdapter();
        history.setAdapter(historyAdapter);
        final String[] pressedLink = {null};
        history.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                pressedLink[0] = null;
                int position = history.pointToPosition((int) event.getX(), (int) event.getY());
                View child = history.getChildAt(position - history.getFirstVisiblePosition());
                if (!selectionMode && child instanceof HistoryRow row) {
                    pressedLink[0] = row.linkAt(event.getRawX(), event.getRawY());
                }
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                pressedLink[0] = null;
            }
            return false;
        });
        history.setOnItemClickListener((parent, view, position, id) -> {
            if (parent.getItemAtPosition(position) instanceof SmsStore.Message message) {
                if (selectionMode) {
                    toggleSelection(message);
                } else if (pressedLink[0] != null) {
                    confirmLink(pressedLink[0]);
                } else if (message.type() == MESSAGE_TYPE_INBOX) {
                    toggleReceivingSim(message);
                }
            }
            pressedLink[0] = null;
        });
        history.setOnItemLongClickListener((parent, view, position, id) -> {
            pressedLink[0] = null;
            if (parent.getItemAtPosition(position) instanceof SmsStore.Message message) {
                if (selectionMode) {
                    toggleSelection(message);
                } else {
                    showMessageActions(message);
                }
            }
            return true;
        });
        panel.addView(history);
        previewHint = text("در حال خواندن پیامک‌ها…", 15, palette.muted());
        panel.addView(previewHint);
        history.setEmptyView(previewHint);
        root.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void toggleReceivingSim(SmsStore.Message message) {
        boolean hide = message.id() == expandedSimMessage;
        expandedSimMessage = hide ? -1 : message.id();
        expandedSimLabel = null;
        historyAdapter.notifyDataSetChanged();
        if (hide) {
            return;
        }
        HistoryAdapter current = historyAdapter;
        work.execute(() -> {
            int slot;
            try {
                slot = store.receivedSimSlot(message);
            } catch (RuntimeException unavailable) {
                slot = -1;
            }
            if (slot < 0) {
                slot = SimChoice.slotForSubscription(this, message.subscription());
            }
            String label = slot >= 0 ? String.format(PERSIAN, "دریافت از سیم‌کارت %d", slot + 1)
                    : "سیم‌کارت دریافت مشخص نیست.";
            runOnUiThread(() -> {
                if (!isDestroyed() && current == historyAdapter && expandedSimMessage == message.id()) {
                    expandedSimLabel = label;
                    current.notifyDataSetChanged();
                }
            });
        });
    }

    private void previewActions(SmsStore.Message message) {
        if (page == Page.SEARCH) {
            if (searchByText) {
                showMessageActions(message);
            } else {
                showSearchConversationActions(message);
            }
        } else if (page == Page.ADS) {
            showOptions(contactName(addressOf(message)), new String[]{"انتقال به مکالمه‌ها", "حذف پیامک", "انتخاب چندتایی"}, option -> {
                if (option == 0) {
                    restoreAd(message);
                } else if (option == 1) {
                    confirmDelete(message, false);
                } else {
                    beginSelection(message);
                }
            });
        } else {
            showConversationActions(message, page == Page.ARCHIVE);
        }
    }

    private void restoreAd(SmsStore.Message message) {
        changeMessages(() -> store.restoreAd(message), "پیامک به مکالمه‌ها منتقل شد.");
    }

    private void moveToAds(SmsStore.Message message) {
        applyChange(() -> {
            var moved = store.moveConversationToAds(message.thread());
            cancelNotifications(moved.keySet());
            return () -> store.undoMoveToAds(moved);
        }, "مکالمه به تبلیغات منتقل شد.");
    }

    private void showUndo(String message, Runnable undo) {
        hideUndo();
        undoBar = new UndoBar(message, undo);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        params.bottomMargin = dp(4);
        previewPanel.addView(undoBar, params);
    }

    private void hideUndo() {
        if (undoBar != null) {
            previewPanel.removeView(undoBar);
            undoBar = null;
        }
    }

    private final class UndoBar extends LinearLayout {
        private static final long DURATION_MS = 4000;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable timeout = this::expire;
        private final Button restore;
        private long deadline;

        UndoBar(String message, Runnable undo) {
            super(MainActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(shape(palette.surface(), 18));
            setElevation(dp(4));
            setClickable(true);
            setPadding(dp(10), dp(8), dp(14), dp(16));
            setWillNotDraw(false);
            TextView label = text(message, 14, palette.ink());
            label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            LayoutParams labelParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            labelParams.setMarginEnd(dp(8));
            addView(label, labelParams);
            restore = button("بازگردانی", true, () -> {
                hideUndo();
                changeMessages(undo, null);
            });
            addView(restore);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            deadline = SystemClock.uptimeMillis() + DURATION_MS;
            ui.postAtTime(timeout, deadline);
        }

        @Override protected void onDetachedFromWindow() {
            ui.removeCallbacks(timeout);
            super.onDetachedFromWindow();
        }

        private void expire() {
            if (restore.isPressed()) {
                // Let a tap that started before the deadline finish.
                ui.postDelayed(timeout, 50);
            } else if (undoBar == this) {
                hideUndo();
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float remaining = Math.max(0, deadline - SystemClock.uptimeMillis()) / (float) DURATION_MS;
            float left = dp(16);
            float right = getWidth() - left;
            float bottom = getHeight() - dp(7);
            float top = bottom - dp(4);
            float radius = (bottom - top) / 2f;
            paint.setColor(palette.outline());
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
            if (remaining > 0) {
                paint.setColor(palette.accent());
                canvas.drawRoundRect(right - (right - left) * remaining, top, right, bottom, radius, radius, paint);
                postInvalidateOnAnimation();
            }
        }
    }

    private void installSwipe() {
        ListView list = previews;
        boolean advertising = page == Page.ADS;
        boolean archived = page == Page.ARCHIVE;
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        list.setOnTouchListener(new View.OnTouchListener() {
            private float x;
            private float y;
            private View row;
            private SmsStore.Message message;
            private int direction;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (selectionMode) {
                    return false;
                }
                float travel = event.getX() - x;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        x = event.getX();
                        y = event.getY();
                        int position = list.pointToPosition((int) x, (int) y);
                        Object item = position < 0 ? null : list.getItemAtPosition(position);
                        message = item instanceof SmsStore.Message sms ? sms : null;
                        row = message == null ? null : list.getChildAt(position - list.getFirstVisiblePosition());
                        direction = 0;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (row == null) {
                            return false;
                        }
                        float vertical = Math.abs(event.getY() - y);
                        if (direction == 0 && vertical > slop && vertical > Math.abs(travel)) {
                            row = null;
                            message = null;
                            return false;
                        }
                        if (direction == 0 && Math.abs(travel) > Math.max(slop, vertical)
                                && (!advertising || travel > 0) && (!archived || travel < 0)) {
                            direction = travel > 0 ? 1 : -1;
                            cancelListTouch(list, event);
                        }
                        if (direction != 0) {
                            row.setTranslationX(direction * Math.max(0, direction * travel));
                            return true;
                        }
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (row == null) {
                            return false;
                        }
                        row.setTranslationX(0);
                        if (direction != 0) {
                            if (event.getActionMasked() == MotionEvent.ACTION_UP
                                    && direction * travel >= Math.min(dp(82), row.getWidth() / 4)) {
                                SmsStore.Message moved = message;
                                if (advertising) {
                                    restoreAd(moved);
                                } else if (archived) {
                                    changeMessages(() -> store.setArchived(moved, false), "مکالمه به فهرست اصلی منتقل شد.");
                                } else if (direction < 0) {
                                    moveToAds(moved);
                                } else {
                                    applyChange(() -> {
                                        store.setArchived(moved, true);
                                        return () -> store.undoArchive(moved);
                                    }, "مکالمه بایگانی شد.");
                                }
                            }
                            return true;
                        }
                        if (event.getActionMasked() == MotionEvent.ACTION_UP
                                && Math.abs(travel) <= slop && Math.abs(event.getY() - y) <= slop
                                && event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
                            cancelListTouch(list, event);
                            previewActions(message);
                            return true;
                        }
                    }
                    default -> {}
                }
                return false;
            }
        });
    }

    private static void cancelListTouch(ListView list, MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        list.onTouchEvent(cancel);
        cancel.recycle();
    }

    private EditText field(String hint, String value, boolean phone) {
        EditText field = new EditText(this);
        field.setTextSize(16);
        field.setTextColor(palette.ink());
        field.setHintTextColor(palette.muted());
        field.setHint(hint);
        field.setInputType(phone ? InputType.TYPE_CLASS_PHONE
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setTypeface(vazir);
        field.setHighlightColor(palette.tint());
        field.setMinimumHeight(dp(50));
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setTextDirection(phone ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);
        field.setText(value);
        field.setBackground(outlined(palette.surface(), 16));
        field.setPadding(dp(14), dp(12), dp(14), dp(12));
        return field;
    }

    private Switch themedSwitch() {
        Switch control = new Switch(this);
        control.setTypeface(vazirBold);
        int[][] states = {{android.R.attr.state_checked}, {}};
        control.setThumbTintList(new ColorStateList(states, new int[]{palette.accent(), palette.surface()}));
        control.setTrackTintList(new ColorStateList(states, new int[]{palette.accent(), palette.muted()}));
        return control;
    }

    private Button button(String label, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setTypeface(vazirBold);
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{palette.muted(), primary ? palette.onAccent() : palette.accent()}));
        button.setMinHeight(dp(50));
        button.setMinimumHeight(dp(50));
        button.setStateListAnimator(null);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{-android.R.attr.state_enabled}, shape(palette.disabled(), 16));
        background.addState(new int[]{}, new RippleDrawable(
                ColorStateList.valueOf(primary ? ((palette.onAccent() & 0x00ffffff) | 0x26000000) : rippleColor()),
                shape(primary ? palette.accent() : palette.tint(), 16), null));
        button.setBackground(background);
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        if (action != null) {
            button.setOnClickListener(view -> action.run());
        }
        return button;
    }

    private boolean largeSystemText() {
        return getResources().getConfiguration().fontScale >= 1.25f;
    }

    private LinearLayout equalHeightButtonRow() {
        LinearLayout row = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                int tallest = 0;
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child instanceof Button && child.getVisibility() != View.GONE) {
                        tallest = Math.max(tallest, child.getMeasuredHeight());
                    }
                }
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child instanceof Button && child.getVisibility() != View.GONE
                            && child.getMeasuredHeight() < tallest) {
                        child.measure(MeasureSpec.makeMeasureSpec(child.getMeasuredWidth(), MeasureSpec.EXACTLY),
                                MeasureSpec.makeMeasureSpec(tallest, MeasureSpec.EXACTLY));
                    }
                }
            }
        };
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTypeface(vazir);
        view.setLineSpacing(dp(2), 1f);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        return view;
    }

    private TextView sectionTitle(String title) {
        TextView heading = text(title, 17, palette.ink());
        heading.setTypeface(vazirBold);
        return heading;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(int color) {
        LinearLayout layout = column();
        layout.setBackground(shape(color, 22));
        layout.setPadding(dp(15), dp(14), dp(15), dp(14));
        return layout;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GradientDrawable outlined(int color, int radius) {
        GradientDrawable background = shape(color, radius);
        background.setStroke(dp(1), palette.outline());
        return background;
    }

    private int rippleColor() {
        return (palette.accent() & 0x00ffffff) | 0x25000000;
    }

    private void add(LinearLayout container, View view, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(bottom);
        container.addView(view, params);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private final java.util.Map<String, SimpleDateFormat> persianFormats = new java.util.HashMap<>();

    private String formatTime(long timestamp, String pattern) {
        SimpleDateFormat formatter = persianFormats.computeIfAbsent(pattern,
                value -> new SimpleDateFormat(value, ULocale.forLanguageTag("fa-IR-u-ca-persian-nu-arabext")));
        formatter.setTimeZone(TimeZone.getDefault());
        return formatter.format(new Date(timestamp));
    }

    private static String addressOf(SmsStore.Message message) {
        return TextUtils.isEmpty(message.address()) ? "فرستندهٔ ناشناس" : message.address();
    }

    private void hideKeyboard() {
        if (root != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
