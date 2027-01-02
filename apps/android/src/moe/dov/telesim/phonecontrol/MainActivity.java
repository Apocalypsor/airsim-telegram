package moe.dov.telesim.phonecontrol;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int ROLE_REQUEST = 100;
    private static final int DEFAULT_APPS_REQUEST = 102;
    private static final int OPTIONAL_SMS_REQUEST = 103;
    private static final int CALL_ACCOUNT_PERMISSION_REQUEST = 104;
    private static final int SHIZUKU_SETUP_REQUEST = 105;
    private static final int DIAGNOSTIC_TXT_REQUEST = 106;
    private static final java.util.concurrent.ExecutorService DIAGNOSTIC_WORKER =
            Executors.newSingleThreadExecutor();
    private static final String SHIZUKU_STARTUP_CHECKED = "shizuku_startup_checked";
    private static final String OPTIONAL_SMS_PROMPTED = "optional_sms_prompted";
    private static final java.util.concurrent.ExecutorService SMS_SCAN_WORKER =
            Executors.newSingleThreadExecutor();

    private int BG, SURFACE, BORDER, PRIMARY, TEXT, MUTED, WARNING, DANGER;

    private enum Page {
        STATUS,
        CALLS,
        MESSAGES,
        DEBUG,
        SETTINGS
    }

    private LocalPhonePanel localPhonePanel;
    private String localDialDraft = "";

    private enum Feature {
        LINK,
        PCM,
        SHIZUKU
    }

    private FrameLayout contentHost;
    private LinearLayout bottomBar;
    private final List<TextView> navigationItems = new ArrayList<>();
    private Page currentPage = Page.STATUS;
    private HealthTile pcmHealthTile;
    private HealthTile privilegeHealthTile;
    private TextView audioCompatibilityTitle;
    private TextView audioCompatibilityDetails;
    private final TextView[] flowHeadings = new TextView[9];
    private TextView flowEvidence, flowCurrent, flowPrevious, flowRefresh;
    private LinearLayout flowGrid;
    private boolean showPreviousFlow;
    private int selectedFlowNode = -1;
    private long renderedFlowSequence = -1;

    private LiveStatusPoller pcmStatusPoller;
    private boolean resumed;

    private EditText number;
    private TextView shizukuStatus;
    private RadioGroup privilegeChannelGroup;
    private final java.util.Map<Integer, PrivilegeChannelPreference.Channel> privilegeChannelIDs =
            new java.util.LinkedHashMap<>();
    private boolean updatingPrivilegeChannel;
    private TextView linkTitle, linkDetail, bindButton;
    private ImageView linkIcon;

    /** Non-null while the bind page is open; the fields exist only while its form is shown. */
    private LinearLayout bindPage;

    private EditText bindServer, bindCode;
    private TextView bindSubmit, bindResult;
    private final java.util.function.Consumer<TelegramBinder.Result> bindListener =
            this::onBindingFinished;
    private LinearLayout debugRows;
    private String lastRenderedDebugLog;
    private String lastRenderedDebugFilter;
    private String activeDebugFilter = "全部";
    private boolean realtimeLogging = true;
    private TextView cloudSMSStatus;
    private boolean crashPromptShown;
    private ShizukuStartupPolicy shizukuStartupPolicy;
    private boolean startupSetupPending;
    private boolean startupSetupInFlight;
    private boolean startupSetupCompleted;
    private AlertDialog shizukuStartupDialog;
    private final Runnable startupSetup =
            () -> {
                if (startupSetupPending) continueStartupSetup();
            };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable debugRefresh =
            new Runnable() {
                @Override
                public void run() {
                    if (currentPage == Page.DEBUG && realtimeLogging) {
                        refreshDebugLog();
                        handler.postDelayed(this, 2_000);
                    }
                }
            };

    @Override
    protected void onCreate(Bundle state) {
        LocalPhoneUI.theme(this);
        BG = LocalPhoneUI.bg(this);
        SURFACE = LocalPhoneUI.surface(this);
        BORDER = LocalPhoneUI.outline(this);
        PRIMARY = LocalPhoneUI.accent(this);
        TEXT = LocalPhoneUI.textColor(this);
        MUTED = LocalPhoneUI.muted(this);
        WARNING = LocalPhoneUI.dark(this) ? 0xffffd28a : 0xff795900;
        DANGER = LocalPhoneUI.error(this);
        super.onCreate(state);
        shizukuStartupPolicy =
                new ShizukuStartupPolicy(
                        state != null && state.getBoolean(SHIZUKU_STARTUP_CHECKED, false));
        pcmStatusPoller =
                new LiveStatusPoller(
                        () -> {
                            ShizukuBridgeManager bridge = ShizukuBridgeManager.get(this);
                            bridge.refreshBridgeStatus();
                            renderAudioCompatibility();
                            refreshPrivilegeTile();
                            renderLinkStatus();
                            refreshCloudSMSStatus();
                            if (currentPage == Page.SETTINGS) refreshShizukuStatus();
                            return bridge.bridgeRunning();
                        },
                        this::renderPCMStatus,
                        new LiveStatusPoller.Scheduler() {
                            @Override
                            public void postDelayed(Runnable task, long delayMillis) {
                                handler.postDelayed(task, delayMillis);
                            }

                            @Override
                            public void removeCallbacks(Runnable task) {
                                handler.removeCallbacks(task);
                            }
                        },
                        1_000);
        configureWindow();
        setContentView(buildShell());
        if (state != null) localDialDraft = state.getString("local_dial_draft", "");
        showPage(Page.STATUS);
        if (state != null) {
            try {
                showPage(Page.valueOf(state.getString("local_page", "STATUS")));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (state != null && state.containsKey("bind_server")) {
            openBindPage(
                    state.getBoolean("bind_form"),
                    state.getString("bind_server"),
                    state.getString("bind_code"));
        }
        // A restored page already holds what the link filled in, plus the user's edits.
        if (state == null || !isPairingLink(getIntent())) handleLocalIntent(getIntent());
        refreshShizukuStatus();
        String[] missingPermissions =
                RuntimePermissionPolicy.missingPermissions(
                        Build.VERSION.SDK_INT,
                        checkSelfPermission(Manifest.permission.CALL_PHONE)
                                == PackageManager.PERMISSION_GRANTED,
                        checkSelfPermission(Manifest.permission.SEND_SMS)
                                == PackageManager.PERMISSION_GRANTED,
                        checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                                == PackageManager.PERMISSION_GRANTED,
                        checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                                == PackageManager.PERMISSION_GRANTED,
                        checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS)
                                == PackageManager.PERMISSION_GRANTED,
                        Build.VERSION.SDK_INT < 33
                                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                        == PackageManager.PERMISSION_GRANTED);
        if (missingPermissions.length > 0 && !localPhonePage()) {
            requestPermissions(missingPermissions, 101);
        } else if (!localPhonePage()) {
            requestOptionalSMSPermission();
        } else {
            startupSetupPending = true;
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LocalPhonePanel.READ_PERMISSION && localPhonePanel != null)
            localPhonePanel.refresh();
        if (requestCode == 101 && !localPhonePage()) requestOptionalSMSPermission();
        if (requestCode == OPTIONAL_SMS_REQUEST) {
            startSMSInboxBaselineIfAuthorized();
            continueStartupSetup();
            if (currentPage == Page.SETTINGS) showPage(Page.SETTINGS);
        }
        if (requestCode == CALL_ACCOUNT_PERMISSION_REQUEST && currentPage == Page.SETTINGS) {
            showPage(Page.SETTINGS);
        }
    }

    private void requestOptionalSMSPermission() {
        boolean granted =
                checkSelfPermission(Manifest.permission.READ_SMS)
                        == PackageManager.PERMISSION_GRANTED;
        boolean prompted = getPreferences(MODE_PRIVATE).getBoolean(OPTIONAL_SMS_PROMPTED, false);
        String[] missing = RuntimePermissionPolicy.optionalInboxPermissions(granted, prompted);
        if (missing.length == 0) {
            continueStartupSetup();
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putBoolean(OPTIONAL_SMS_PROMPTED, true).apply();
        requestPermissions(missing, OPTIONAL_SMS_REQUEST);
    }

    private void startSMSInboxBaselineIfAuthorized() {
        if (checkSelfPermission(Manifest.permission.READ_SMS)
                == PackageManager.PERMISSION_GRANTED) {
            SMS_SCAN_WORKER.execute(() -> SMSInboxScanner.scanIfDue(getApplicationContext()));
        }
    }

    private void configureWindow() {
        getWindow()
                .setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(0);
        LocalPhoneUI.window(this);
    }

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(false);

        contentHost = new FrameLayout(this);
        root.addView(
                contentHost,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        bottomBar = buildBottomBar();
        root.addView(
                bottomBar,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars =
                        insets.getInsets(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(
                        bars.left, bars.top, bars.right, ime.bottom > bars.bottom ? ime.bottom : 0);
                bottomBar.setPadding(
                        dp(4), dp(8), dp(4), dp(8) + (ime.bottom > bars.bottom ? 0 : bars.bottom));
                View focused = getCurrentFocus();
                if (focused instanceof EditText && ime.bottom > 0)
                    focused.post(() ->
                            focused.requestRectangleOnScreen(
                                    new android.graphics.Rect(
                                            0, 0, focused.getWidth(), focused.getHeight()),
                                    false));
            } else {
                view.setPadding(
                        0,
                        insets.getSystemWindowInsetTop(),
                        0,
                        insets.getSystemWindowInsetBottom());
            }
            return Build.VERSION.SDK_INT >= 30
                    ? WindowInsets.CONSUMED
                    : insets.consumeSystemWindowInsets();
        });
        return root;
    }

    private LinearLayout buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(10), dp(6), dp(10), dp(8));
        bar.setBackgroundColor(SURFACE);
        navigationItems.clear();
        bar.addView(
                navigationItem("状态", android.R.drawable.presence_online, Page.STATUS), weighted());
        bar.addView(
                navigationItem("通话", android.R.drawable.sym_action_call, Page.CALLS), weighted());
        bar.addView(
                navigationItem("短信", android.R.drawable.ic_dialog_email, Page.MESSAGES),
                weighted());
        bar.addView(
                navigationItem("调试", android.R.drawable.ic_menu_info_details, Page.DEBUG),
                weighted());
        bar.addView(
                navigationItem("设置", android.R.drawable.ic_menu_preferences, Page.SETTINGS),
                weighted());
        return bar;
    }

    private TextView navigationItem(String title, int icon, Page page) {
        TextView item = label(title, 12, MUTED, Gravity.CENTER);
        item.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        item.setCompoundDrawableTintList(ColorStateList.valueOf(MUTED));
        item.setCompoundDrawablePadding(dp(3));
        item.setPadding(dp(4), dp(4), dp(4), dp(4));
        item.setMinHeight(dp(64));
        item.setFocusable(true);
        item.setBackground(LocalPhoneUI.ripple(this, Color.TRANSPARENT, 20));
        item.setContentDescription(title);
        item.setOnClickListener(ignored -> showPage(page));
        item.setTag(page);
        navigationItems.add(item);
        return item;
    }

    private void showPage(Page page) {
        closeBindPage();
        if (currentPage == Page.CALLS && number != null)
            localDialDraft = number.getText().toString();
        if (localPhonePanel != null) {
            localPhonePanel.close();
            localPhonePanel = null;
        }
        if (pcmStatusPoller != null) pcmStatusPoller.stop();
        linkTitle = linkDetail = bindButton = null;
        linkIcon = null;
        pcmHealthTile = null;
        privilegeHealthTile = null;
        cloudSMSStatus = null;
        shizukuStatus = null;
        privilegeChannelGroup = null;
        audioCompatibilityTitle = null;
        audioCompatibilityDetails = null;
        currentPage = page;
        handler.removeCallbacks(debugRefresh);
        bottomBar.setVisibility(View.VISIBLE);
        contentHost.removeAllViews();
        View content;
        switch (page) {
            case CALLS:
                content = callsPage();
                break;
            case MESSAGES:
                localPhonePanel = new LocalPhonePanel(this, true);
                content = localPhonePanel.messages();
                break;
            case DEBUG:
                content = debugPage();
                break;
            case SETTINGS:
                content = settingsPage();
                break;
            case STATUS:
            default:
                content = statusPage();
                break;
        }
        contentHost.addView(
                content,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateNavigation();
        if (localPhonePanel != null && resumed) localPhonePanel.resume();
        if (page == Page.DEBUG && realtimeLogging) handler.post(debugRefresh);
        if ((page == Page.STATUS || page == Page.SETTINGS) && resumed) {
            pcmStatusPoller.start();
            if (startupSetupPending) scheduleStartupSetup();
        }
    }

    private void updateNavigation() {
        for (TextView item : navigationItems) {
            boolean selected = item.getTag() == currentPage;
            String symbol =
                    switch ((Page) item.getTag()) {
                        case STATUS -> "status";
                        case CALLS -> "call";
                        case MESSAGES -> "sms";
                        case DEBUG -> "debug";
                        case SETTINGS -> "settings";
                    };
            item.setCompoundDrawables(
                    null, LocalPhoneUI.navigationIcon(this, symbol, selected), null, null);
            item.setTextColor(selected ? TEXT : MUTED);
            item.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            item.setSelected(selected);
        }
    }

    private View statusPage() {
        LinearLayout root = pageRoot();
        root.addView(pageTitle("TeleSIM", "运行中"));

        LinearLayout hero = card(SURFACE);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(18), dp(20), dp(18), dp(20));
        linkIcon = icon(android.R.drawable.ic_menu_send, PRIMARY, 54);
        linkIcon.setPadding(dp(14), dp(14), dp(14), dp(14));
        hero.addView(linkIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
        LinearLayout heroCopy = column(dp(14));
        linkTitle = label("", 25, PRIMARY, Gravity.START);
        linkTitle.setTypeface(Typeface.DEFAULT_BOLD);
        heroCopy.addView(linkTitle);
        linkDetail = label("", 14, MUTED, Gravity.START);
        heroCopy.addView(linkDetail);
        cloudSMSStatus = label("", 13, MUTED, Gravity.START);
        heroCopy.addView(cloudSMSStatus, matchWithTop(5));
        hero.addView(heroCopy, weighted());
        hero.setClickable(true);
        hero.setOnClickListener(ignored -> {
            if (StandaloneAgentService.linkStatus(this).phase() == TelegramLinkStatus.Phase.UNBOUND)
                openBindPage(false, "", "");
            else showFeatureDetails(Feature.LINK);
        });
        root.addView(hero, matchWithTop(16));

        LinearLayout health = row();
        pcmHealthTile =
                healthTile(
                        "PCM 音频桥",
                        pcmBridgeRunning() ? "进程运行" : "待启动",
                        android.R.drawable.ic_media_play,
                        pcmBridgeRunning());
        pcmHealthTile.view.setOnClickListener(ignored -> showFeatureDetails(Feature.PCM));
        health.addView(pcmHealthTile.view, weightedWithEnd(5));
        privilegeHealthTile =
                healthTile(
                        "权限通道",
                        privilegeReady()
                                ? ShizukuBridgeManager.get(this).activePrivilegeLabel() + " 已连接"
                                : "待连接",
                        android.R.drawable.ic_lock_idle_lock,
                        privilegeReady());
        privilegeHealthTile.view.setOnClickListener(ignored -> showFeatureDetails(Feature.SHIZUKU));
        health.addView(privilegeHealthTile.view, weightedWithStart(5));
        root.addView(health, matchWithTop(12));

        root.addView(audioCompatibilityCard(), matchWithTop(12));

        bindButton = primaryButton("");
        bindButton.setOnClickListener(ignored -> openBindPage(false, "", ""));
        root.addView(bindButton, matchWithTop(14));
        renderLinkStatus();
        refreshCloudSMSStatus();

        root.addView(sectionTitle("最近活动"), matchWithTop(22));
        LinearLayout recent = card(SURFACE);
        recent.setPadding(dp(16), dp(14), dp(16), dp(14));
        recent.setOrientation(LinearLayout.HORIZONTAL);
        recent.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(rounded(PRIMARY, 7, Color.TRANSPARENT, 0));
        recent.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        TextView activity = label(latestActivity(), 14, TEXT, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams activityParams = weighted();
        activityParams.leftMargin = dp(12);
        recent.addView(activity, activityParams);
        recent.setOnClickListener(ignored -> showPage(Page.DEBUG));
        root.addView(recent, matchWithTop(10));
        return scroll(root);
    }

    private View callsPage() {
        number = LocalPhoneUI.input(this, "输入电话号码", InputType.TYPE_CLASS_PHONE);
        number.setId(17100);
        number.setText(localDialDraft);
        number.setSelection(number.length());
        localPhonePanel = new LocalPhonePanel(this, false);
        return localPhonePanel.calls(
                number,
                this::placeSystemCall,
                this::chooseDefaultCallAccount,
                this::requestDialerRole);
    }

    private View debugPage() {
        LinearLayout root = pageRoot();
        root.addView(pageTitle("Debug 诊断", null));
        root.addView(smsAssistCard(), matchWithTop(14));
        if (CrashReportStore.hasReport(getFilesDir())) {
            LinearLayout crashCard = card(Color.rgb(57, 31, 36));
            crashCard.setOrientation(LinearLayout.VERTICAL);
            crashCard.setPadding(dp(16), dp(15), dp(16), dp(15));
            TextView title = label("检测到上次闪退", 16, DANGER, Gravity.START);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            crashCard.addView(title);
            crashCard.addView(
                    label("报告已脱敏并保存在本机，只有点击发送后才会离开设备。", 12, MUTED, Gravity.START), matchWithTop(4));
            LinearLayout crashActions = row();
            TextView send = secondaryButton("发送闪退报告");
            send.setTextColor(PRIMARY);
            send.setOnClickListener(ignored -> shareCrashReport());
            TextView remove = secondaryButton("删除报告");
            remove.setTextColor(DANGER);
            remove.setOnClickListener(ignored -> {
                CrashReportStore.clear(getFilesDir());
                toast("闪退报告已删除");
                showPage(Page.DEBUG);
            });
            crashActions.addView(send, weightedWithEnd(5));
            crashActions.addView(remove, weightedWithStart(5));
            crashCard.addView(crashActions, matchWithTop(12));
            root.addView(crashCard, matchWithTop(12));
        }
        root.addView(debugFilters(), matchWithTop(14));

        LinearLayout logCard = card(SURFACE);
        logCard.setOrientation(LinearLayout.VERTICAL);
        logCard.setPadding(dp(12), dp(4), dp(12), dp(4));
        debugRows = column(0);
        lastRenderedDebugLog = null;
        lastRenderedDebugFilter = null;
        logCard.addView(debugRows);
        root.addView(logCard, matchWithTop(14));

        LinearLayout actions = row();
        TextView copy = secondaryButton("复制日志");
        copy.setOnClickListener(ignored -> copyDebugLog());
        TextView export = secondaryButton("导出诊断");
        export.setOnClickListener(ignored -> exportDebugLog());
        actions.addView(copy, weightedWithEnd(5));
        actions.addView(export, weightedWithStart(5));
        root.addView(actions, matchWithTop(12));

        TextView watchdogExport = secondaryButton("保存音频 Watchdog TXT");
        watchdogExport.setOnClickListener(ignored -> {
            Intent document = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            document.addCategory(Intent.CATEGORY_OPENABLE);
            document.setType("text/plain");
            document.putExtra(
                    Intent.EXTRA_TITLE,
                    "TeleSIM-audio-watchdog-" + System.currentTimeMillis() + ".txt");
            try {
                startActivityForResult(document, DIAGNOSTIC_TXT_REQUEST);
            } catch (RuntimeException error) {
                toast("无法打开文件保存窗口，请使用复制日志");
            }
        });
        root.addView(watchdogExport, matchWithTop(8));
        root.addView(
                label(
                        "远程通话时每 2 秒复检静音状态，受控修复后再次验证。脱敏 VERBOSE 快照自动保存在本机；系统标志不能保证实际扬声器无声。",
                        12,
                        MUTED,
                        Gravity.START),
                matchWithTop(8));

        LinearLayout live = card(SURFACE);
        live.setOrientation(LinearLayout.HORIZONTAL);
        live.setGravity(Gravity.CENTER_VERTICAL);
        live.setPadding(dp(16), dp(14), dp(12), dp(14));
        LinearLayout liveCopy = column(0);
        liveCopy.addView(label("实时记录", 15, TEXT, Gravity.START));
        liveCopy.addView(label("自动刷新最新的日志信息", 12, MUTED, Gravity.START));
        live.addView(liveCopy, weighted());
        Switch toggle = new Switch(this);
        toggle.setChecked(realtimeLogging);
        toggle.setThumbTintList(ColorStateList.valueOf(PRIMARY));
        toggle.setOnCheckedChangeListener((ignored, enabled) -> {
            realtimeLogging = enabled;
            handler.removeCallbacks(debugRefresh);
            if (enabled) handler.post(debugRefresh);
        });
        live.addView(toggle);
        root.addView(live, matchWithTop(12));

        LinearLayout destructive = row();
        TextView refresh = secondaryButton("立即刷新");
        refresh.setOnClickListener(ignored -> refreshDebugLog());
        TextView clear = secondaryButton("清空日志");
        clear.setTextColor(DANGER);
        clear.setOnClickListener(ignored -> {
            BridgeLog.clear();
            refreshDebugLog();
        });
        destructive.addView(refresh, weightedWithEnd(5));
        destructive.addView(clear, weightedWithStart(5));
        root.addView(destructive, matchWithTop(10));
        refreshDebugLog();
        return scroll(root);
    }

    private View settingsPage() {
        LinearLayout root = pageRoot();
        root.addView(pageTitle("设置", null));

        root.addView(sectionTitle("本机电话与短信"), matchWithTop(18));
        LinearLayout nativeCard = card(SURFACE);
        nativeCard.setOrientation(LinearLayout.VERTICAL);
        nativeCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView dialerRole = secondaryButton(dialerRoleHeld() ? "已是默认电话应用" : "设为默认电话应用");
        dialerRole.setOnClickListener(ignored -> requestDialerRole());
        nativeCard.addView(dialerRole);
        TextView smsRole = secondaryButton(DefaultSMSRole.held(this) ? "已是默认短信应用" : "设为默认短信应用");
        smsRole.setOnClickListener(ignored -> DefaultSMSRole.request(this));
        nativeCard.addView(smsRole, matchWithTop(8));
        nativeCard.addView(
                description("由系统确认后接管本机电话或短信；可随时在系统默认应用设置中更改。彩信下载与发送可能产生运营商费用。"), matchWithTop(8));
        TextView licenses = secondaryButton("彩信组件开源许可");
        licenses.setOnClickListener(ignored -> showMMSLicense());
        nativeCard.addView(licenses, matchWithTop(8));
        root.addView(nativeCard, matchWithTop(10));

        root.addView(sectionTitle("默认通话卡"), matchWithTop(22));
        LinearLayout callAccountCard = card(SURFACE);
        callAccountCard.setOrientation(LinearLayout.VERTICAL);
        callAccountCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        DefaultCallAccount.Snapshot accounts = DefaultCallAccount.snapshot(this);
        String accountKey = DefaultCallAccount.selectedKey(this);
        boolean available =
                accountKey.isEmpty()
                        || accounts.accounts().stream()
                                .anyMatch(account -> account.key().equals(accountKey));
        callAccountCard.addView(
                label(
                        DefaultCallAccount.selectedLabel(this) + (available ? "" : " · 当前不可用"),
                        14,
                        available ? TEXT : WARNING,
                        Gravity.START));
        callAccountCard.addView(
                description("用于从 Telegram 和本机拨号，不改变系统通话卡或短信卡。" + "指定卡关闭或移除时会停止拨号，请重新选择。"),
                matchWithTop(6));
        if (!accounts.error().isEmpty()) {
            callAccountCard.addView(description(accounts.error()), matchWithTop(6));
        } else if (accounts.accounts().isEmpty()) {
            callAccountCard.addView(description("没有已启用的蜂窝通话卡"), matchWithTop(6));
        }
        TextView chooseAccount = secondaryButton("选择默认通话卡");
        chooseAccount.setOnClickListener(ignored -> chooseDefaultCallAccount());
        callAccountCard.addView(chooseAccount, matchWithTop(10));
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            TextView grantAccountPermission = secondaryButton("授权读取通话卡");
            grantAccountPermission.setOnClickListener(ignored ->
                    requestPermissions(
                            new String[] {Manifest.permission.READ_PHONE_STATE},
                            CALL_ACCOUNT_PERMISSION_REQUEST));
            callAccountCard.addView(grantAccountPermission, matchWithTop(10));
        }
        root.addView(callAccountCard, matchWithTop(10));

        if (!accounts.accounts().isEmpty()) {
            root.addView(sectionTitle("SIM 卡名称和号码"), matchWithTop(22));
            LinearLayout simCard = card(SURFACE);
            simCard.setOrientation(LinearLayout.VERTICAL);
            simCard.setPadding(dp(16), dp(16), dp(16), dp(16));
            simCard.addView(description("点一张卡修改。名称和号码跟着卡走，换卡槽不变，换上别的卡也不会沿用。只改显示，不影响打电话和发短信。"));
            for (DefaultCallAccount.Account account : accounts.accounts()) {
                TextView edit =
                        secondaryButton(
                                account.label()
                                        + "\n"
                                        + (account.number().isEmpty() ? "没有号码" : account.number()));
                edit.setOnClickListener(ignored -> editSIM(account.key()));
                simCard.addView(edit, matchWithTop(10));
            }
            root.addView(simCard, matchWithTop(10));
        }

        root.addView(sectionTitle("短信收件箱兜底"), matchWithTop(22));
        LinearLayout smsCard = card(SURFACE);
        smsCard.setOrientation(LinearLayout.VERTICAL);
        smsCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        boolean inboxGranted =
                checkSelfPermission(Manifest.permission.READ_SMS)
                        == PackageManager.PERMISSION_GRANTED;
        smsCard.addView(
                label(
                        inboxGranted ? "已授权 · 仅扫描新收到的短信" : "未授权 · 继续使用短信广播接收",
                        14,
                        TEXT,
                        Gravity.START));
        smsCard.addView(description("可选权限；用于广播未送达时补取新短信，不导入历史短信。"), matchWithTop(6));
        if (!inboxGranted) {
            TextView permissionAction = secondaryButton("在系统设置中授权读取短信");
            permissionAction.setOnClickListener(ignored ->
                    startActivity(
                            new Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + getPackageName()))));
            smsCard.addView(permissionAction, matchWithTop(10));
        }
        root.addView(smsCard, matchWithTop(10));

        root.addView(sectionTitle("后台运行"), matchWithTop(22));
        LinearLayout backgroundCard = card(SURFACE);
        backgroundCard.setOrientation(LinearLayout.VERTICAL);
        backgroundCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        boolean unrestricted =
                getSystemService(PowerManager.class)
                        .isIgnoringBatteryOptimizations(getPackageName());
        backgroundCard.addView(
                label(
                        unrestricted ? "已允许 · 停止后会自动恢复" : "未允许 · 停止后可能要手动恢复",
                        14,
                        unrestricted ? TEXT : WARNING,
                        Gravity.START));
        backgroundCard.addView(
                description("每 15 分钟检查一次，后台服务被系统关掉就重新启动。没有允许时，系统可能拦下重启，这时会发通知提醒你。"),
                matchWithTop(6));
        if (!unrestricted) {
            TextView allow = secondaryButton("允许后台运行");
            allow.setOnClickListener(ignored -> requestBackgroundRunning());
            backgroundCard.addView(allow, matchWithTop(10));
        }
        root.addView(backgroundCard, matchWithTop(10));

        root.addView(sectionTitle("Shizuku / Root 权限与 PCM 桥"), matchWithTop(22));
        LinearLayout shizukuCard = card(SURFACE);
        shizukuCard.setOrientation(LinearLayout.VERTICAL);
        shizukuCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        shizukuStatus = label("", 14, TEXT, Gravity.START);
        shizukuCard.addView(shizukuStatus);
        shizukuCard.addView(
                description("通话音频桥需要 Shizuku 或 KernelSU Root。自动模式优先 Root，失败回 Shizuku。"),
                matchWithTop(6));

        privilegeChannelGroup = new RadioGroup(this);
        privilegeChannelGroup.setOrientation(RadioGroup.VERTICAL);
        privilegeChannelGroup.setId(View.generateViewId());
        privilegeChannelIDs.clear();
        PrivilegeChannelPreference.Channel currentChannel = PrivilegeChannelPreference.get(this);
        for (PrivilegeChannelPreference.Channel channel :
                PrivilegeChannelPreference.Channel.values()) {
            RadioButton option = new RadioButton(this);
            option.setText(PrivilegeChannelPreference.label(channel));
            option.setTextColor(TEXT);
            option.setButtonTintList(ColorStateList.valueOf(PRIMARY));
            option.setId(View.generateViewId());
            privilegeChannelIDs.put(option.getId(), channel);
            privilegeChannelGroup.addView(option);
            if (channel == currentChannel) option.setChecked(true);
        }
        privilegeChannelGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (updatingPrivilegeChannel) return;
            PrivilegeChannelPreference.Channel selected = privilegeChannelIDs.get(checkedId);
            if (selected == null) return;
            ShizukuBridgeManager.get(this).setPrivilegeChannel(selected);
            refreshShizukuStatus();
            toast("权限通道已切换");
        });
        shizukuCard.addView(privilegeChannelGroup, matchWithTop(8));
        shizukuCard.addView(
                description("切换通道会重建 PCM 桥；选择 Root 后首次会请求 KernelSU 授权。"), matchWithTop(4));

        LinearLayout shizukuActions = row();
        TextView authorize = secondaryButton("授权并启动");
        authorize.setOnClickListener(ignored -> {
            ShizukuBridgeManager.get(this).requestPermission();
            refreshShizukuStatus();
        });
        TextView open = secondaryButton("打开 Shizuku");
        open.setOnClickListener(ignored -> {
            ShizukuBridgeManager.get(this).openShizuku();
            refreshShizukuStatus();
        });
        shizukuActions.addView(authorize, weightedWithEnd(5));
        shizukuActions.addView(open, weightedWithStart(5));
        shizukuCard.addView(shizukuActions, matchWithTop(12));

        LinearLayout rootActions = row();
        TextView rootAuth = secondaryButton("Root 授权 / 重试");
        rootAuth.setOnClickListener(ignored -> {
            ShizukuBridgeManager.get(this).requestRootPermission();
            refreshShizukuStatus();
            toast("正在请求 Root 授权");
        });
        TextView refreshChannel = secondaryButton("刷新通道状态");
        refreshChannel.setOnClickListener(ignored -> refreshShizukuStatus());
        rootActions.addView(rootAuth, weightedWithEnd(5));
        rootActions.addView(refreshChannel, weightedWithStart(5));
        shizukuCard.addView(rootActions, matchWithTop(10));
        root.addView(shizukuCard, matchWithTop(10));

        root.addView(sectionTitle("远端通话音量与本机声音"), matchWithTop(22));
        LinearLayout volumeCard = card(SURFACE);
        volumeCard.setOrientation(LinearLayout.VERTICAL);
        volumeCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        volumeCard.addView(description("部分手机的通话音量也会影响传到 Telegram 的声音。"));
        RadioGroup volumeChoices = new RadioGroup(this);
        String[] volumeKeys = {"auto", "preserve", "minimum"};
        String[] volumeLabels = {"自动适配", "保留通话音量 · 优先远端声音", "降低本机声音 · 最低非零音量"};
        java.util.Map<Integer, String> volumeIDs = new java.util.HashMap<>();
        for (int index = 0; index < volumeKeys.length; index++) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(volumeLabels[index]);
            option.setTextColor(TEXT);
            option.setButtonTintList(ColorStateList.valueOf(PRIMARY));
            volumeIDs.put(option.getId(), volumeKeys[index]);
            volumeChoices.addView(option);
            if (volumeKeys[index].equals(AppConfig.callAudioVolumeSelection(this)))
                option.setChecked(true);
        }
        TextView volumeExplanation = description(callAudioVolumeExplanation());
        volumeChoices.setOnCheckedChangeListener((group, id) -> {
            String choice = volumeIDs.get(id);
            if (choice == null) return;
            String currentChoice = AppConfig.callAudioVolumeSelection(this);
            if (choice.equals(currentChoice)) return;
            AppConfig.setCallAudioVolumeSelection(this, choice);
            ShizukuBridgeManager.get(this).refreshCallAudioVolumePolicy();
            volumeExplanation.setText(callAudioVolumeExplanation());
            toast("音量偏好已保存，正在应用");
        });
        volumeCard.addView(volumeChoices, matchWithTop(8));
        volumeCard.addView(volumeExplanation, matchWithTop(6));
        Switch handsfree = new Switch(this);
        handsfree.setText("虚拟免提 · 系统音频重定向（实验，最低 Android 13）");
        handsfree.setEnabled(Build.VERSION.SDK_INT >= 33);
        handsfree.setTextColor(handsfree.isEnabled() ? TEXT : MUTED);
        handsfree.setMinHeight(dp(48));
        handsfree.setChecked(AppConfig.virtualHandsfree(this));
        volumeCard.addView(handsfree, matchWithTop(8));
        Runnable refreshUplink =
                addMixedUplinkSetting(volumeCard, volumeChoices, volumeExplanation);
        handsfree.setOnCheckedChangeListener((button, enabled) -> {
            if (enabled == AppConfig.virtualHandsfree(this)) return;
            if (!CallRepository.callIDs().isEmpty()) {
                button.setChecked(!enabled);
                toast("请在通话结束后切换虚拟免提");
                return;
            }
            AppConfig.virtualHandsfree(this, enabled);
            refreshUplink.run();
            ShizukuBridgeManager.get(this).refreshCallAudioVolumePolicy();
            TeleSIMInCallService.refreshAudioPolicy();
            toast(enabled ? "下次远端通话将尝试系统音频重定向" : "已恢复默认 PCM 通道");
        });
        if (Build.VERSION.SDK_INT >= 33) {
            volumeCard.addView(
                    description("仅已接通的远端通话尝试使用。需要系统授权和机型支持，启动不成功时尝试原 PCM 桥。" + "不会添加蓝牙设备。"),
                    matchWithTop(2));
            TextView probe = secondaryButton("检测虚拟免提支持情况");
            TextView outcome = description("");
            outcome.setVisibility(View.GONE);
            probe.setOnClickListener(v -> {
                probe.setEnabled(false);
                outcome.setVisibility(View.VISIBLE);
                outcome.setText("正在检测系统通话接口…");
                DIAGNOSTIC_WORKER.execute(() -> {
                    String result =
                            ShizukuBridgeManager.get(getApplicationContext()).probeHandsfree();
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        outcome.setText(result);
                        probe.setEnabled(true);
                    });
                });
            });
            volumeCard.addView(probe, matchWithTop(4));
            volumeCard.addView(outcome, matchWithTop(2));
        }
        root.addView(volumeCard, matchWithTop(10));

        root.addView(sectionTitle("连接与诊断"), matchWithTop(22));
        TextView heartbeat = secondaryButton("检查服务器连接");
        TextView heartbeatResult = description("仅检查绑定和连接，不拨号、不发送短信。");
        heartbeat.setOnClickListener(ignored -> {
            if (!heartbeat.isEnabled()) return;
            heartbeat.setEnabled(false);
            heartbeatResult.setText("正在发送，请稍候…");
            new Thread(
                            () -> {
                                String message;
                                try {
                                    StandaloneAgentService.sendManualHeartbeat();
                                    message = "服务器已收到。此结果不代表通话声音已验证。";
                                } catch (Exception error) {
                                    message =
                                            "连接失败："
                                                    + (error instanceof java.io.IOException
                                                            ? TelegramPairing.failure(error)
                                                            : DebugRedactor.sanitize(
                                                                    String.valueOf(
                                                                            error.getMessage())));
                                    BridgeLog.error("manual_heartbeat_failed", error);
                                }
                                final String result = message;
                                runOnUiThread(() -> {
                                    heartbeat.setEnabled(true);
                                    heartbeatResult.setText(result);
                                });
                            },
                            "TeleSIMManualHeartbeat")
                    .start();
        });
        root.addView(heartbeat, matchWithTop(10));
        root.addView(heartbeatResult, matchWithTop(6));

        CheckBox debugEnabled = new CheckBox(this);
        debugEnabled.setText("启用 Debug 模式");
        debugEnabled.setTextColor(TEXT);
        debugEnabled.setButtonTintList(ColorStateList.valueOf(PRIMARY));
        debugEnabled.setChecked(AppConfig.debugEnabled(this));
        debugEnabled.setOnCheckedChangeListener((ignored, enabled) -> {
            BridgeLog.setDebugEnabled(this, enabled);
            toast(enabled ? "Debug 日志已开启" : "Debug 日志已关闭");
        });
        root.addView(debugEnabled, matchWithTop(14));
        root.addView(sectionTitle("关于"), matchWithTop(22));
        LinearLayout aboutCard = card(SURFACE);
        aboutCard.setOrientation(LinearLayout.VERTICAL);
        aboutCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        aboutCard.addView(label("TeleSIM", 16, TEXT, Gravity.START));
        TextView version = label("版本 " + AppInformation.version(this), 14, MUTED, Gravity.START);
        version.setTextIsSelectable(true);
        aboutCard.addView(version, matchWithTop(6));
        aboutCard.addView(description("AirSIM 的非官方修改版，与 AirSIM 项目无关联，仅限非商业使用。"), matchWithTop(6));
        TextView repository = secondaryButton("GitHub 仓库");
        repository.setOnClickListener(ignored -> openProjectURL(AppInformation.REPOSITORY_URL));
        aboutCard.addView(repository, matchWithTop(12));
        TextView releases = secondaryButton("版本发布与下载");
        releases.setOnClickListener(ignored -> openProjectURL(AppInformation.RELEASES_URL));
        aboutCard.addView(releases, matchWithTop(10));
        // Icons8 asks for a visible link in return for the launcher icon.
        TextView iconCredit = secondaryButton("图标来自 Icons8");
        iconCredit.setOnClickListener(ignored -> openProjectURL("https://icons8.com"));
        aboutCard.addView(iconCredit, matchWithTop(10));
        root.addView(aboutCard, matchWithTop(10));

        refreshShizukuStatus();
        return scroll(root);
    }

    private void showMMSLicense() {
        int resource = getResources().getIdentifier("aosp_mms_license", "raw", getPackageName());
        try (java.io.InputStream input = getResources().openRawResource(resource)) {
            java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) text.write(buffer, 0, count);
            new AlertDialog.Builder(this)
                    .setTitle("Apache License 2.0")
                    .setMessage(
                            new String(text.toByteArray(), java.nio.charset.StandardCharsets.UTF_8))
                    .setPositiveButton("关闭", null)
                    .show();
        } catch (java.io.IOException error) {
            toast("许可文本暂时无法打开");
        }
    }

    private void openProjectURL(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException ignored) {
            toast("没有可打开网页的浏览器");
        }
    }

    /**
     * For the 1 Hz renders: repeating the same text would announce a change every second to
     * accessibility tools.
     */
    private static void showText(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private void renderLinkStatus() {
        if (linkTitle == null) return;
        TelegramLinkStatus link = StandaloneAgentService.linkStatus(this);
        showText(
                bindButton,
                link.phase() == TelegramLinkStatus.Phase.UNBOUND ? "绑定 Telegram 机器人" : "管理绑定");
        if (link.equals(linkTitle.getTag())) return;
        linkTitle.setTag(link);
        int color =
                switch (link.phase()) {
                    case CONNECTED -> PRIMARY;
                    case CONNECTING -> MUTED;
                    case UNBOUND, DISCONNECTED -> WARNING;
                };
        linkTitle.setText(link.title());
        linkTitle.setTextColor(color);
        linkDetail.setText(link.detail());
        linkIcon.setImageTintList(ColorStateList.valueOf(color));
        linkIcon.setBackground(
                rounded(
                        link.phase() == TelegramLinkStatus.Phase.CONNECTED
                                ? Color.rgb(20, 80, 73)
                                : Color.rgb(76, 58, 25),
                        28,
                        Color.TRANSPARENT,
                        0));
    }

    /**
     * @param form show the form even when the phone is already bound
     */
    private void openBindPage(boolean form, String server, String code) {
        showPage(Page.STATUS);
        handler.removeCallbacks(debugRefresh);
        bottomBar.setVisibility(View.GONE);
        bindPage = pageRoot();
        contentHost.removeAllViews();
        contentHost.addView(
                scroll(bindPage),
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TelegramBinder.listen(bindListener);
        renderBindPage(form, server, code);
    }

    private void closeBindPage() {
        if (bindPage == null) return;
        TelegramBinder.unlisten(bindListener);
        bindPage = null;
        bindServer = bindCode = null;
        bindSubmit = bindResult = null;
    }

    private void renderBindPage(boolean form, String server, String code) {
        JSONObject registration = new StandaloneAgentStore(this).registration();
        bindServer = bindCode = null;
        bindSubmit = null;
        bindPage.removeAllViews();
        TextView back = label("‹", 40, TEXT, Gravity.START);
        back.setContentDescription("返回");
        back.setOnClickListener(ignored -> showPage(Page.STATUS));
        bindPage.addView(back, new LinearLayout.LayoutParams(dp(56), dp(52)));
        TextView title =
                label(
                        registration == null || form ? "绑定 Telegram 机器人" : "管理绑定",
                        30,
                        TEXT,
                        Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        bindPage.addView(title, matchWithTop(8));

        bindResult = label("", 15, TEXT, Gravity.CENTER);
        bindResult.setVisibility(View.GONE);
        bindResult.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (registration == null || form) renderBindForm(registration, server, code);
        else renderBinding(registration);
        if (TelegramBinder.running()) showBindProgress();
    }

    private void renderBindForm(JSONObject registration, String server, String code) {
        bindPage.addView(
                description(
                        "配对码在 Telegram 机器人里获取，10 分钟内有效。绑定后，这个服务器可以用本机打电话、收发短信，" + "请确认地址是你自己的服务器。"),
                matchWithTop(6));
        LinearLayout card = card(SURFACE);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(20), dp(18), dp(20));
        card.addView(overline("服务器地址"));
        bindServer =
                input(
                        "例如 sim.example.com",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        bindServer.setContentDescription("服务器地址");
        bindServer.setText(server);
        card.addView(bindServer, matchWithTop(8));
        card.addView(overline("配对码"), matchWithTop(16));
        // The phone keypad is the numeric one that accepts the space of a pasted "1234 5678".
        bindCode = input("8 位数字", InputType.TYPE_CLASS_PHONE);
        bindCode.setContentDescription("配对码");
        bindCode.setTextSize(28);
        bindCode.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        bindCode.setGravity(Gravity.CENTER);
        bindCode.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        bindCode.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        bindCode.addTextChangedListener(
                new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence text, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(
                            CharSequence text, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(android.text.Editable text) {
                        String shown = TelegramPairing.displayCode(text);
                        if (!shown.contentEquals(text)) text.replace(0, text.length(), shown);
                    }
                });
        bindCode.setText(code);
        card.addView(bindCode, matchWithTop(8));
        bindPage.addView(card, matchWithTop(20));
        bindPage.addView(bindResult, matchWithTop(16));

        bindSubmit = primaryButton("绑定");
        bindSubmit.setContentDescription("绑定");
        bindSubmit.setFilterTouchesWhenObscured(true);
        bindSubmit.setOnClickListener(ignored -> submitBinding());
        bindPage.addView(bindSubmit, matchWithTop(16));
        if (registration != null) {
            bindPage.addView(
                    description(
                            "本机已绑定"
                                    + botLabel(registration)
                                    + "（"
                                    + TelegramLinkStatus.host(registration)
                                    + "）。绑定成功后会换成新的绑定。"),
                    matchWithTop(14));
        }
    }

    private void renderBinding(JSONObject registration) {
        LinearLayout card = card(SURFACE);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(20), dp(18), dp(20));
        card.addView(overline("机器人"));
        String bot = botLabel(registration).trim();
        TextView name = label(bot.isEmpty() ? "已绑定" : bot, 22, PRIMARY, Gravity.START);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(name, matchWithTop(5));
        card.addView(overline("服务器"), matchWithTop(16));
        card.addView(
                label(registration.optString("relay_url"), 16, TEXT, Gravity.START),
                matchWithTop(5));
        bindPage.addView(card, matchWithTop(20));
        bindPage.addView(bindResult, matchWithTop(16));
        TextView rebind = secondaryButton("重新绑定");
        rebind.setOnClickListener(
                ignored -> renderBindPage(true, registration.optString("relay_url"), ""));
        bindPage.addView(rebind, matchWithTop(16));
        TextView unbind = secondaryButton("解除绑定");
        unbind.setTextColor(DANGER);
        unbind.setOnClickListener(ignored -> confirmUnbind());
        bindPage.addView(unbind, matchWithTop(10));
    }

    private static String botLabel(JSONObject registration) {
        String bot = registration.optString("bot_username");
        return bot.isEmpty() ? "" : " @" + bot;
    }

    private void submitBinding() {
        if (TelegramBinder.callActive()) {
            showBindResult("请在通话结束后再绑定", DANGER);
            return;
        }
        String server;
        try {
            server = TelegramPairing.server(bindServer.getText().toString());
        } catch (IllegalArgumentException invalid) {
            showBindResult(invalid.getMessage(), DANGER);
            return;
        }
        String code = TelegramPairing.code(bindCode.getText().toString());
        if (code.isEmpty()) {
            showBindResult("请输入 8 位配对码", DANGER);
            return;
        }
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(bindCode.getWindowToken(), 0);
        bindServer.setText(server);
        TelegramBinder.bind(this, server, code);
        showBindProgress();
    }

    private void confirmUnbind() {
        if (TelegramBinder.callActive()) {
            showBindResult("请在通话结束后再解除绑定", DANGER);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("解除绑定？")
                .setMessage("解除后，Telegram 里不能再用这台手机接打电话、收发短信。服务器上的历史记录不会删除。")
                .setPositiveButton(
                        "解除绑定",
                        (dialog, which) -> {
                            if (bindPage == null) return;
                            TelegramBinder.unbind(this);
                            showBindProgress();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showBindProgress() {
        showBindResult("正在处理，请稍候…", MUTED);
        for (View view : new View[] {bindServer, bindCode, bindSubmit}) {
            if (view == null) continue;
            view.setEnabled(false);
            view.setAlpha(0.5f);
        }
    }

    private void onBindingFinished(TelegramBinder.Result result) {
        // Keep what the user typed: a wrong code or address is corrected, not entered again.
        boolean form = bindServer != null && !result.success();
        renderBindPage(
                form,
                form ? bindServer.getText().toString() : "",
                form ? bindCode.getText().toString() : "");
        showBindResult(result.message(), result.success() ? PRIMARY : DANGER);
    }

    private void showBindResult(String message, int color) {
        bindResult.setText(message);
        bindResult.setContentDescription(message);
        bindResult.setTextColor(color);
        bindResult.setVisibility(View.VISIBLE);
    }

    private View smsAssistCard() {
        boolean enabled = SmsConfirmationAccessibilityService.isEnabled(this);
        LinearLayout card = card(SURFACE);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout copy = column(0);
        copy.addView(overline("短信辅助操控"));
        copy.addView(
                label(
                        enabled ? "已开启 · 小米发送确认弹窗可自动点击" : "未开启 · 仅影响小米发送确认弹窗",
                        13,
                        enabled ? PRIMARY : MUTED,
                        Gravity.START),
                matchWithTop(3));
        header.addView(copy, weighted());
        card.addView(header);
        card.addView(
                description("仅在 TeleSIM 发起系统短信、且小米弹出“是否发送短信”时点击“发送/允许”。不会读取或保存短信内容。"),
                matchWithTop(6));
        LinearLayout actions = row();
        TextView open = secondaryButton(enabled ? "查看辅助操控设置" : "打开辅助操控权限");
        open.setTextColor(PRIMARY);
        open.setOnClickListener(ignored -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (RuntimeException error) {
                toast("无法打开辅助操控设置，请在系统设置中手动搜索“辅助功能”");
            }
        });
        TextView logs = secondaryButton("短信日志");
        logs.setOnClickListener(ignored -> {
            activeDebugFilter = "SMS";
            showPage(Page.DEBUG);
        });
        actions.addView(open, weightedWithEnd(6));
        actions.addView(logs, weightedWithStart(4));
        card.addView(actions, matchWithTop(8));
        boolean notificationAccess = SmsNotificationListenerService.isEnabled(this);
        TextView notification =
                secondaryButton(notificationAccess ? "回信通知读取 · 已授权" : "开启回信通知读取（小米推荐）");
        notification.setTextColor(notificationAccess ? MUTED : PRIMARY);
        notification.setOnClickListener(ignored -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (RuntimeException error) {
                toast("无法打开通知读取设置，请在系统设置中搜索“通知使用权”");
            }
        });
        card.addView(notification, matchWithTop(6));
        card.addView(
                description(
                        "小米限制非默认短信 App 读取 inbox。开启通知读取后，只转发 com.android.mms 的新短信通知到"
                                + " Telegram；发送确认仍由上面的辅助操控处理。"),
                matchWithTop(4));
        return card;
    }

    private LinearLayout debugFilters() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = row();
        String[] filters = {"全部", "Agent", "SMS", "PCM", "Telecom"};
        for (String filter : filters) {
            boolean selected = filter.equals(activeDebugFilter);
            TextView chip = label(filter, 13, selected ? BG : TEXT, Gravity.CENTER);
            chip.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            chip.setPadding(dp(16), dp(9), dp(16), dp(9));
            chip.setBackground(
                    rounded(selected ? PRIMARY : SURFACE, 18, selected ? PRIMARY : BORDER, 1));
            LinearLayout.LayoutParams chipParams =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            chipParams.rightMargin = dp(8);
            filterRow.addView(chip, chipParams);
            chip.setOnClickListener(ignored -> {
                activeDebugFilter = filter;
                showPage(Page.DEBUG);
            });
        }
        scroll.addView(filterRow);
        LinearLayout holder = column(0);
        holder.addView(
                scroll,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return holder;
    }

    private static final class HealthTile {
        final LinearLayout view;
        final ImageView icon;
        final TextView state;

        HealthTile(LinearLayout view, ImageView icon, TextView state) {
            this.view = view;
            this.icon = icon;
            this.state = state;
        }
    }

    private HealthTile healthTile(String title, String value, int iconResource, boolean healthy) {
        LinearLayout tile = card(SURFACE);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(12), dp(15), dp(12), dp(15));
        ImageView icon = icon(iconResource, healthy ? PRIMARY : WARNING, 42);
        icon.setBackground(
                rounded(
                        healthy ? Color.rgb(17, 66, 57) : Color.rgb(76, 58, 25),
                        21,
                        Color.TRANSPARENT,
                        0));
        icon.setPadding(dp(10), dp(10), dp(10), dp(10));
        tile.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout copy = column(dp(10));
        TextView heading = label(title, 13, TEXT, Gravity.START);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(heading);
        TextView state = label(value, 13, healthy ? PRIMARY : WARNING, Gravity.START);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        state.setSingleLine(true);
        state.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(state, matchWithTop(4));
        tile.addView(copy, weighted());
        return new HealthTile(tile, icon, state);
    }

    private void renderPCMStatus(boolean running) {
        HealthTile tile = pcmHealthTile;
        if (tile == null || currentPage != Page.STATUS) return;
        int color = running ? PRIMARY : WARNING;
        showText(tile.state, running ? "进程运行" : "待启动");
        tile.state.setTextColor(color);
        tile.icon.setImageTintList(ColorStateList.valueOf(color));
        tile.icon.setBackground(
                rounded(
                        running ? Color.rgb(17, 66, 57) : Color.rgb(76, 58, 25),
                        21,
                        Color.TRANSPARENT,
                        0));
    }

    private View audioCompatibilityCard() {
        LinearLayout panel = card(SURFACE);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        panel.addView(overline("Agent 自动检测 · 通话流程"));
        LinearLayout modes = row();
        modes.setPadding(dp(3), dp(3), dp(3), dp(3));
        modes.setBackground(rounded(SURFACE, 24, BORDER, 1));
        flowCurrent =
                flowAction(
                        "当前通话",
                        () -> {
                            showPreviousFlow = false;
                            selectedFlowNode = -1;
                            renderAudioCompatibility();
                        });
        flowPrevious =
                flowAction(
                        "上一通",
                        () -> {
                            showPreviousFlow = true;
                            selectedFlowNode = -1;
                            renderAudioCompatibility();
                        });
        modes.addView(flowCurrent, weighted());
        modes.addView(flowPrevious, weighted());
        panel.addView(modes, matchWithTop(10));
        audioCompatibilityTitle = label("等待通话", 16, TEXT, Gravity.START);
        audioCompatibilityTitle.setTypeface(Typeface.DEFAULT_BOLD);
        panel.addView(audioCompatibilityTitle, matchWithTop(10));
        audioCompatibilityDetails = label("", 12, MUTED, Gravity.START);
        panel.addView(audioCompatibilityDetails, matchWithTop(4));
        flowGrid = column(0);
        // Preparation, handshake, parallel down/up paths, then terminal state.
        flowGrid.addView(flowRow(new int[] {0, 1, 2}), matchWithTop(8));
        flowGrid.addView(label("↓", 12, MUTED, Gravity.CENTER));
        flowGrid.addView(flowRow(new int[] {3}));
        LinearLayout branches = row();
        for (int side = 0; side < 2; side++) {
            LinearLayout branch = column(0);
            branch.addView(
                    label(
                            side == 0 ? "↙ 下行 · 安卓 → 远端" : "↘ 上行 · 远端 → 安卓",
                            11,
                            MUTED,
                            Gravity.CENTER),
                    matchWithTop(6));
            branch.addView(flowRow(new int[] {4 + side * 2}), matchWithTop(4));
            branch.addView(label("↓", 12, MUTED, Gravity.CENTER));
            branch.addView(flowRow(new int[] {5 + side * 2}));
            branches.addView(branch, weighted());
        }
        flowGrid.addView(branches);
        flowGrid.addView(label("↘ 汇合 ↙", 12, MUTED, Gravity.CENTER));
        flowGrid.addView(flowRow(new int[] {8}));
        panel.addView(flowGrid);
        flowEvidence = label("点击节点查看证据", 12, MUTED, Gravity.START);
        flowEvidence.setTextIsSelectable(true);
        panel.addView(flowEvidence, matchWithTop(10));
        LinearLayout actions = row();
        flowRefresh =
                flowAction(
                        "刷新检测",
                        () -> {
                            TextView button = flowRefresh;
                            button.setEnabled(false);
                            button.setText("检测中…");
                            CallDiagnostics.refresh(
                                    this,
                                    () -> {
                                        if (isDestroyed()) return;
                                        button.setEnabled(true);
                                        button.setText("刷新检测");
                                        renderAudioCompatibility();
                                    });
                        });
        actions.addView(flowRefresh, weighted());
        actions.addView(flowAction("导出流程与日志", this::exportDebugLog), weighted());
        panel.addView(actions, matchWithTop(6));
        CallDiagnostics.load(
                this,
                () -> {
                    if (!isDestroyed()) renderAudioCompatibility();
                });
        renderAudioCompatibility();
        return panel;
    }

    private TextView flowAction(String title, Runnable action) {
        TextView view = label(title, 14, PRIMARY, Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(6), dp(6), dp(6), dp(6));
        view.setFocusable(true);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    private LinearLayout flowRow(int[] indices) {
        String[] names = {"权限", "PCM 桥", "运营商", "媒体握手", "音频采集", "中转发送", "远端接收", "音频注入", "结束留档"};
        LinearLayout row = row();
        for (int index : indices) {
            TextView node =
                    flowAction(
                            "N" + (index + 1) + " " + names[index] + "\n○ 待检测",
                            () -> {
                                selectedFlowNode = index;
                                renderAudioCompatibility();
                            });
            node.setTextSize(12);
            node.setBackground(rounded(SURFACE, 12, BORDER, 1));
            LinearLayout.LayoutParams params = weighted();
            params.setMargins(dp(2), 0, dp(2), 0);
            flowHeadings[index] = node;
            row.addView(node, params);
        }
        return row;
    }

    private void renderAudioCompatibility() {
        if (audioCompatibilityTitle == null
                || audioCompatibilityDetails == null
                || flowGrid == null) return;
        flowCurrent.setSelected(!showPreviousFlow);
        flowPrevious.setSelected(showPreviousFlow);
        if (!Boolean.valueOf(showPreviousFlow).equals(flowGrid.getTag())) {
            flowGrid.setTag(showPreviousFlow);
            flowCurrent.setBackground(
                    rounded(
                            showPreviousFlow ? Color.TRANSPARENT : Color.rgb(17, 66, 57),
                            22,
                            Color.TRANSPARENT,
                            0));
            flowPrevious.setBackground(
                    rounded(
                            showPreviousFlow ? Color.rgb(17, 66, 57) : Color.TRANSPARENT,
                            22,
                            Color.TRANSPARENT,
                            0));
        }
        var selected = CallDiagnosticFlow.select(CallDiagnostics.snapshots(), showPreviousFlow);
        flowGrid.setVisibility(selected == null ? View.GONE : View.VISIBLE);
        flowEvidence.setVisibility(selected == null ? View.GONE : View.VISIBLE);
        if (selected != null) {
            int issues = 0, firstIssue = -1;
            for (int i = 0; i < selected.nodes().size(); i++) {
                var n = selected.nodes().get(i);
                if (n.state() == CallDiagnosticFlow.State.WARNING
                        || n.state() == CallDiagnosticFlow.State.ERROR) {
                    issues++;
                    if (firstIssue < 0) firstIssue = i;
                }
            }
            if (renderedFlowSequence != selected.sequence() || selectedFlowNode < 0) {
                selectedFlowNode = firstIssue >= 0 ? firstIssue : 3;
                renderedFlowSequence = selected.sequence();
            }
            String[] names = {"权限", "PCM 桥", "运营商", "媒体握手", "音频采集", "中转发送", "远端接收", "音频注入", "结束留档"};
            for (int i = 0; i < selected.nodes().size(); i++) {
                var n = selected.nodes().get(i);
                int color =
                        switch (n.state()) {
                            case OK, RUNNING -> PRIMARY;
                            case WARNING -> WARNING;
                            case ERROR -> DANGER;
                            default -> MUTED;
                        };
                String state =
                        switch (n.state()) {
                            case OK -> "✓ 已观察";
                            case WARNING -> "! 注意";
                            case ERROR -> "× 异常";
                            case RUNNING -> "◉ 检测中";
                            case SKIPPED -> "— 未执行";
                            default -> "○ 待检测";
                        };
                showText(flowHeadings[i], n.id() + " " + names[i] + "\n" + state);
                flowHeadings[i].setContentDescription(
                        n.id() + " " + n.title() + " " + state + "，点击查看证据");
                flowHeadings[i].setTextColor(color);
                flowHeadings[i].setSelected(i == selectedFlowNode);
                flowHeadings[i].setBackground(
                        rounded(
                                SURFACE,
                                12,
                                i == selectedFlowNode ? PRIMARY : BORDER,
                                i == selectedFlowNode ? 2 : 1));
            }
            var n = selected.nodes().get(selectedFlowNode);
            String detail =
                    n.id()
                            + " · "
                            + n.title()
                            + " · +"
                            + n.changedAt() / 1000
                            + " 秒\n"
                            + n.evidence();
            if (!n.previousIssue().isEmpty()
                    && n.state() != CallDiagnosticFlow.State.WARNING
                    && n.state() != CallDiagnosticFlow.State.ERROR)
                detail += "\n曾异常：" + n.previousIssue();
            if (!detail.contentEquals(flowEvidence.getText())) flowEvidence.setText(detail);
            showText(
                    audioCompatibilityTitle,
                    selected.transport()
                            + " · "
                            + selected.direction()
                            + " · "
                            + (selected.ended() ? "已结束" : "实时检测"));
            audioCompatibilityTitle.setTextColor(issues > 0 ? WARNING : TEXT);
            showText(
                    audioCompatibilityDetails,
                    "#"
                            + selected.sequence()
                            + " · "
                            + selected.elapsed() / 1000
                            + " 秒 · "
                            + issues
                            + " 个节点需关注 · 点节点看证据");
            return;
        }
        if (showPreviousFlow) {
            showText(audioCompatibilityTitle, "暂无上一通流程");
            audioCompatibilityTitle.setTextColor(MUTED);
            showText(audioCompatibilityDetails, "通话结束后会自动留档；刷新不会改写上一通结果。");
        } else {
            var result =
                    AgentAudioCompatibility.evaluate(
                            ShizukuBridgeManager.get(this).freshAudioHealthReport(), false);
            showText(audioCompatibilityTitle, "当前无通话 · " + result.title());
            audioCompatibilityTitle.setTextColor(MUTED);
            showText(audioCompatibilityDetails, "来电和呼出自动检测\n" + result.details());
        }
    }

    private LinearLayout pageTitle(String title, String badge) {
        LinearLayout block = column(0);
        TextView heading = label(title, 32, TEXT, Gravity.START);
        heading.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        block.addView(heading);
        if (badge != null) {
            TextView chip = label(badge, 13, PRIMARY, Gravity.CENTER);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setPadding(dp(12), dp(5), dp(12), dp(5));
            chip.setBackground(rounded(Color.rgb(15, 66, 56), 16, Color.TRANSPARENT, 0));
            LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(6);
            block.addView(chip, params);
        }
        return block;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLocalIntent(intent);
    }

    private static boolean isPairingLink(Intent intent) {
        return intent != null && TelegramPairing.LINK_SCHEME.equals(intent.getScheme());
    }

    private void handleLocalIntent(Intent intent) {
        if (intent == null) return;
        if (isPairingLink(intent)) {
            // Consumed once: a start from Recents must not bring an old code back.
            setIntent(new Intent(this, MainActivity.class));
            if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
                    || TelegramBinder.running()) return;
            TelegramPairing.Link link = TelegramPairing.link(intent.getDataString());
            openBindPage(true, link == null ? "" : link.server(), link == null ? "" : link.code());
            if (link == null) showBindResult("配对链接无效，请在 Telegram 重新获取", DANGER);
            return;
        }
        String page = intent.getStringExtra("local_open_page");
        if ("MESSAGES".equals(page)) showPage(Page.MESSAGES);
        else if ("CALLS".equals(page)) showPage(Page.CALLS);
        Uri data = intent.getData();
        if ((Intent.ACTION_DIAL.equals(intent.getAction())
                        || Intent.ACTION_VIEW.equals(intent.getAction()))
                && data != null
                && "tel".equals(data.getScheme())) {
            showPage(Page.CALLS);
            if (number != null) number.setText(data.getSchemeSpecificPart());
        }
    }

    private boolean placeSystemCall() {
        String value = number == null ? "" : number.getText().toString().trim();
        if (value.isEmpty()) {
            toast("请输入号码");
            return false;
        }
        if (!dialerRoleHeld()) {
            toast("请先将 TeleSIM 设为默认电话应用");
            requestDialerRole();
            return false;
        }
        try {
            getSystemService(TelecomManager.class)
                    .placeCall(Uri.parse("tel:" + value), DefaultCallAccount.dialExtras(this));
            return true;
        } catch (RuntimeException error) {
            toast(error.getMessage() == null ? "系统拨号失败" : error.getMessage());
            return false;
        }
    }

    private void chooseDefaultCallAccount() {
        DefaultCallAccount.Snapshot snapshot = DefaultCallAccount.snapshot(this);
        String[] choices = new String[snapshot.accounts().size() + 1];
        choices[0] = "跟随系统默认";
        String key = DefaultCallAccount.selectedKey(this);
        int checked = key.isEmpty() ? 0 : -1;
        for (int i = 0; i < snapshot.accounts().size(); i++) {
            DefaultCallAccount.Account account = snapshot.accounts().get(i);
            choices[i + 1] =
                    account.label() + (account.number().isEmpty() ? "" : "\n" + account.number());
            if (key.equals(account.key())) checked = i + 1;
        }
        new AlertDialog.Builder(this)
                .setTitle("默认通话卡")
                .setSingleChoiceItems(
                        choices,
                        checked,
                        (dialog, which) -> {
                            if (which == 0) DefaultCallAccount.followSystem(this);
                            else
                                DefaultCallAccount.select(this, snapshot.accounts().get(which - 1));
                            dialog.dismiss();
                            showPage(currentPage == Page.CALLS ? Page.CALLS : Page.SETTINGS);
                            toast("已保存默认通话卡");
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void editSIM(String key) {
        DefaultCallAccount.Account system = null;
        for (DefaultCallAccount.Account account :
                DefaultCallAccount.systemSnapshot(this).accounts())
            if (key.equals(account.key())) system = account;
        if (system == null) {
            toast("这张卡已关闭或移除");
            showPage(Page.SETTINGS);
            return;
        }
        CustomSIM custom = CustomSIM.of(this, key);
        EditText name =
                input(
                        system.carrierName().isEmpty() ? system.label() : system.carrierName(),
                        InputType.TYPE_CLASS_TEXT);
        name.setContentDescription("SIM 卡名称");
        name.setFilters(
                new android.text.InputFilter[] {
                    new android.text.InputFilter.LengthFilter(CustomSIM.MAX_NAME_LENGTH)
                });
        name.setText(custom.name());
        EditText number =
                input(
                        system.number().isEmpty() ? "例如 +12125550100" : system.number(),
                        InputType.TYPE_CLASS_PHONE);
        number.setContentDescription("SIM 卡号码");
        number.setText(custom.number());

        LinearLayout form = column(0);
        form.setPadding(dp(24), dp(12), dp(24), 0);
        form.addView(overline("名称"));
        form.addView(name, matchWithTop(6));
        form.addView(overline("号码"), matchWithTop(14));
        form.addView(number, matchWithTop(6));
        form.addView(description("留空就用运营商提供的。"), matchWithTop(10));

        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle(system.label())
                        .setView(form)
                        .setPositiveButton("保存", null)
                        .setNegativeButton("取消", null)
                        .show();
        // Set here, because a listener given to the builder would close the dialog on a mistake.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(ignored -> {
                    String cleaned = CustomSIM.cleanNumber(number.getText().toString());
                    if (cleaned == null) {
                        number.setError("请填 3 到 20 位数字，可以用 + 开头");
                        return;
                    }
                    DefaultCallAccount.customize(
                            this, key, new CustomSIM(name.getText().toString().trim(), cleaned));
                    StandaloneAgentService.reportSIMs();
                    dialog.dismiss();
                    showPage(Page.SETTINGS);
                    toast("已保存");
                });
    }

    private boolean localPhonePage() {
        return currentPage == Page.CALLS || currentPage == Page.MESSAGES;
    }

    private void continueStartupSetup() {
        if (isFinishing() || isDestroyed() || startupSetupInFlight) return;
        startupSetupPending = true;
        if (!resumed || localPhonePage() || bindPage != null) return;
        ShizukuBridgeManager shizuku = ShizukuBridgeManager.get(this);
        ShizukuBridgeManager.StartupSnapshot snapshot = shizuku.startupSnapshot();
        ShizukuStartupPolicy.Prompt prompt =
                shizukuStartupPolicy.inspect(
                        snapshot.installed(), snapshot.running(), snapshot.authorized(), true);
        startupSetupInFlight = true;
        startupSetupPending = false;
        if (prompt != ShizukuStartupPolicy.Prompt.NONE) {
            showShizukuStartupPrompt(prompt);
            return;
        }
        switch (DialerRoleSetupPolicy.initial(
                dialerRoleHeld(), shizuku.dialerRoleAutomationAuthorized())) {
            case COMPLETE -> startAgent();
            case SHIZUKU -> attemptPrivilegedDialerRole(false);
            case SYSTEM_ROLE -> requestDialerRole();
            case SETTINGS -> openDefaultAppsSettings();
        }
    }

    private void scheduleStartupSetup() {
        handler.removeCallbacks(startupSetup);
        handler.postDelayed(startupSetup, 500);
    }

    private void showShizukuStartupPrompt(ShizukuStartupPolicy.Prompt prompt) {
        String title;
        String message;
        String action;
        switch (prompt) {
            case INSTALL -> {
                title = "需要安装 Shizuku";
                message =
                        "TeleSIM 的通话音频桥需要 Shizuku。当前未检测到安装；安装后请启动服务并授权 TeleSIM。"
                                + "\n\n官方下载：\n"
                                + ShizukuBridgeManager.DOWNLOAD_URL;
                action = "下载 Shizuku";
            }
            case START -> {
                title = "Shizuku 尚未运行";
                message =
                        "已安装 Shizuku，但服务尚未启动。请打开 Shizuku，使用无线调试或 Root 启动服务，再返回 TeleSIM。"
                                + "\n\n未就绪时，通话音频无法传到 Telegram。";
                action = "打开 Shizuku";
            }
            case AUTHORIZE -> {
                title = "需要 Shizuku 授权";
                message =
                        "Shizuku 已运行，但 TeleSIM 尚未获授权。请允许 TeleSIM 使用 Shizuku，以启动通话音频桥。"
                                + "\n\n若此前拒绝过，请在 Shizuku 的「已授权应用」中允许 TeleSIM。";
                action = "授权";
            }
            default -> throw new IllegalArgumentException("No Shizuku prompt to present");
        }
        boolean[] awaitingAction = {false};
        shizukuStartupDialog =
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setMessage(message)
                        .setPositiveButton(
                                action,
                                (dialog, which) -> {
                                    if (prompt == ShizukuStartupPolicy.Prompt.AUTHORIZE) {
                                        awaitingAction[0] = true;
                                        attemptPrivilegedDialerRole(true);
                                    } else {
                                        awaitingAction[0] = openShizukuStartupAction(prompt);
                                    }
                                })
                        .setNegativeButton("稍后", null)
                        .create();
        shizukuStartupDialog.setOnDismissListener(dialog -> {
            shizukuStartupDialog = null;
            if (!awaitingAction[0] && !isFinishing() && !isDestroyed()) {
                startupSetupInFlight = false;
                startupSetupPending = true;
                scheduleStartupSetup();
            }
        });
        shizukuStartupDialog.show();
        if (prompt == ShizukuStartupPolicy.Prompt.INSTALL) {
            TextView text = shizukuStartupDialog.findViewById(android.R.id.message);
            if (text != null) {
                // Selectable URL remains usable even if no browser is installed.
                text.setTextIsSelectable(true);
            }
        }
    }

    private boolean openShizukuStartupAction(ShizukuStartupPolicy.Prompt prompt) {
        try {
            Intent intent =
                    prompt == ShizukuStartupPolicy.Prompt.INSTALL
                            ? new Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(ShizukuBridgeManager.DOWNLOAD_URL))
                            : getPackageManager()
                                    .getLaunchIntentForPackage(
                                            ShizukuBridgeManager.MANAGER_PACKAGE);
            if (intent == null) {
                toast("无法打开 Shizuku，请从官方下载页安装");
                return false;
            }
            // Keep the return callback in this Activity's task, even if the
            // package manager's launch intent originally had NEW_TASK set.
            intent.setFlags(intent.getFlags() & ~Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityForResult(intent, SHIZUKU_SETUP_REQUEST);
            return true;
        } catch (RuntimeException error) {
            BridgeLog.error("shizuku_startup_action_failed", error);
            toast("无法打开页面，请复制弹窗中的官方下载地址");
            return false;
        }
    }

    private void completeStartupSetup() {
        startupSetupInFlight = false;
        startupSetupPending = false;
        startupSetupCompleted = true;
        handler.post(this::maybeShowCrashReportPrompt);
    }

    private void requestDialerRole() {
        RoleManager manager = getSystemService(RoleManager.class);
        if (manager == null || !manager.isRoleAvailable(RoleManager.ROLE_DIALER)) {
            toast("设备不支持默认拨号器角色");
            continueAfterSystemRoleRequest();
            return;
        }
        try {
            startActivityForResult(
                    manager.createRequestRoleIntent(RoleManager.ROLE_DIALER), ROLE_REQUEST);
        } catch (RuntimeException error) {
            BridgeLog.error("dialer_role_system_request_failed", error);
            continueAfterSystemRoleRequest();
        }
    }

    private void continueAfterSystemRoleRequest() {
        if (localPhonePage()) {
            startupSetupInFlight = false;
            if (!dialerRoleHeld()) toast("未更改默认电话应用，可稍后重新选择");
            return;
        }
        ShizukuBridgeManager shizuku = ShizukuBridgeManager.get(this);
        switch (DialerRoleSetupPolicy.afterSystemRequest(
                dialerRoleHeld(), shizuku.dialerRoleAutomationAvailable())) {
            case COMPLETE -> startAgent();
            case SHIZUKU -> attemptPrivilegedDialerRole(true);
            case SETTINGS -> openDefaultAppsSettings();
            case SYSTEM_ROLE -> requestDialerRole();
        }
    }

    private void attemptPrivilegedDialerRole(boolean requestPermission) {
        ShizukuBridgeManager.get(this)
                .ensureDialerRole(
                        requestPermission,
                        (success, detail) -> {
                            if (isFinishing() || isDestroyed()) return;
                            refreshShizukuStatus();
                            DialerRoleSetupPolicy.Action next =
                                    DialerRoleSetupPolicy.afterPrivilegedAttempt(
                                            success && dialerRoleHeld());
                            if (next == DialerRoleSetupPolicy.Action.COMPLETE) {
                                toast("默认电话角色已由系统启用");
                                startAgent();
                            } else {
                                toast(detail + "，请在默认应用中选择 TeleSIM");
                                openDefaultAppsSettings();
                            }
                        });
    }

    private void openDefaultAppsSettings() {
        Intent settings = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS);
        try {
            startActivityForResult(settings, DEFAULT_APPS_REQUEST);
        } catch (RuntimeException error) {
            BridgeLog.error("default_apps_settings_open_failed", error);
            Intent details =
                    new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
            startActivityForResult(details, DEFAULT_APPS_REQUEST);
        }
    }

    private void showFeatureDetails(Feature feature) {
        new AlertDialog.Builder(this)
                .setTitle(featureTitle(feature))
                .setMessage(featureDetails(feature))
                .setPositiveButton("关闭", null)
                .setNeutralButton("重新检查", (ignored, which) -> showFeatureDetails(feature))
                .show();
    }

    private String featureTitle(Feature feature) {
        return switch (feature) {
            case LINK -> "Telegram 连接详情";
            case PCM -> "PCM 音频桥详情";
            case SHIZUKU -> "权限通道详情";
        };
    }

    private String featureDetails(Feature feature) {
        String log = BridgeLog.read();
        String details;
        String[] keywords;
        switch (feature) {
            case LINK -> {
                TelegramLinkStatus link = StandaloneAgentService.linkStatus(this);
                StandaloneAgentStore store = new StandaloneAgentStore(this);
                JSONObject registration = store.registration();
                long heartbeat = store.lastHeartbeat();
                details =
                        "状态："
                                + link.title()
                                + "\n"
                                + link.detail()
                                + (registration == null
                                        ? ""
                                        : "\n服务器："
                                                + registration.optString("relay_url")
                                                + "\n最近心跳："
                                                + (heartbeat == 0
                                                        ? "还没有"
                                                        : android.text.format.DateFormat.format(
                                                                "MM-dd HH:mm:ss", heartbeat))
                                                + "\n短信上传："
                                                + StandaloneAgentService.smsSummary()
                                                        .description());
                keywords = new String[] {"standalone", "telegram"};
            }
            case PCM -> {
                String shizuku = ShizukuBridgeManager.get(this).status();
                String reason =
                        !privilegeReady()
                                ? "Root / Shizuku 权限通道尚未连接，PCM 用户服务不可用"
                                : !pcmBridgeRunning() ? "PCM 音频桥进程尚未运行" : "当前检查项满足；仍需实际通话验证双向音频";
                details =
                        "权限通道："
                                + shizuku
                                + "\n桥状态："
                                + (pcmBridgeRunning() ? "运行中" : "待启动")
                                + "\n状态原因："
                                + reason;
                keywords = new String[] {"pcm", "shizuku"};
            }
            case SHIZUKU -> {
                String shizuku = ShizukuBridgeManager.get(this).status();
                details =
                        "状态："
                                + shizuku
                                + "\n原因："
                                + (privilegeReady()
                                        ? "权限通道已连接；Root 与 Shizuku 只需一个，是否有声音仍需验证 PCM 路由"
                                        : "检查所选 Root / Shizuku 授权与 PCM 用户服务；启动超时可手动重试或切换通道");
                keywords = new String[] {"shizuku", "local_output"};
            }
            default -> throw new IllegalStateException("未知功能");
        }
        String recent = MainScreenPresentation.recentMatchingLogLines(log, 12, keywords);
        return details + "\n\n相关日志（新到旧）\n" + recent;
    }

    private void startAgent() {
        StandaloneAgentService.start(this);
        completeStartupSetup();
    }

    private void requestBackgroundRunning() {
        Uri self = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self));
        } catch (android.content.ActivityNotFoundException missing) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self));
        }
    }

    private Runnable addMixedUplinkSetting(
            LinearLayout card, RadioGroup volumeChoices, TextView explanation) {
        if (!AppConfig.supportsMixedUplink(this)) return () -> {};
        Switch mixed = new Switch(this);
        mixed.setText("兼容上行（实验）");
        mixed.setMinHeight(dp(48));
        card.addView(mixed, matchWithTop(4));
        card.addView(
                description(
                        "需先开启虚拟免提。接通后使用系统重定向接收、普通电话通道发送，并尝试静音安卓麦克风、听筒和扬声器。"
                                + "部分机型仍可能出声或单向无声，请先双向听测，异常时挂断并关闭此项。"),
                matchWithTop(2));
        Runnable refresh =
                () -> {
                    boolean active = AppConfig.handsfreeRoute(this) == HandsfreeHello.Route.MIXED;
                    mixed.setEnabled(AppConfig.virtualHandsfree(this));
                    mixed.setTextColor(mixed.isEnabled() ? TEXT : MUTED);
                    mixed.setChecked(active);
                    for (int i = 0; i < volumeChoices.getChildCount(); i++)
                        volumeChoices.getChildAt(i).setEnabled(!active);
                    volumeChoices.setAlpha(active ? 0.5f : 1f);
                    explanation.setText(callAudioVolumeExplanation());
                };
        refresh.run();
        mixed.setOnCheckedChangeListener((button, enabled) -> {
            if (enabled == (AppConfig.handsfreeRoute(this) == HandsfreeHello.Route.MIXED)) return;
            if (!CallRepository.callIDs().isEmpty()) {
                refresh.run();
                toast("请在通话结束后切换兼容上行");
                return;
            }
            AppConfig.mixedUplink(this, enabled);
            refresh.run();
            ShizukuBridgeManager.get(this).refreshCallAudioVolumePolicy();
            TeleSIMInCallService.refreshAudioPolicy();
            toast(enabled ? "下次远端通话将尝试兼容上行" : "已恢复原音量设置和系统重定向");
        });
        return refresh;
    }

    private String callAudioVolumeExplanation() {
        if (AppConfig.handsfreeRoute(this) == HandsfreeHello.Route.MIXED)
            return "兼容上行已开启。关闭后会恢复上方音量设置。";
        boolean preserve = "preserve_volume".equals(AppConfig.callAudioVolumePolicy(this));
        String auto =
                "auto".equals(AppConfig.callAudioVolumeSelection(this))
                        ? "自动适配时，Google Pixel 6 保留通话音量，其他设备使用最低非零档。\n"
                        : "";
        return auto
                + (preserve
                        ? "当前保留安卓通话音量：通话中可用安卓音量键调到清晰档位，看门狗不会调低，挂断后保留你的调整。若音量已很低，请手动调高。\n"
                                + "此音频桥尚不能独立降低本机输出并保证采集音量，安卓本机可能发声或漏音。"
                        : "当前会将安卓通话音量维持在最低非零档，结束后恢复。若 Telegram 里声音过小，选择“保留通话音量”。\n"
                                + "本机低音量不代表绝对静音；无法保证降低本机声音不影响远端采集。");
    }

    private void refreshShizukuStatus() {
        if (shizukuStatus != null) showText(shizukuStatus, ShizukuBridgeManager.get(this).status());
        if (privilegeChannelGroup == null) return;
        PrivilegeChannelPreference.Channel selected = PrivilegeChannelPreference.get(this);
        for (java.util.Map.Entry<Integer, PrivilegeChannelPreference.Channel> entry :
                privilegeChannelIDs.entrySet()) {
            if (entry.getValue() != selected) continue;
            int id = entry.getKey();
            if (privilegeChannelGroup.getCheckedRadioButtonId() != id) {
                updatingPrivilegeChannel = true;
                privilegeChannelGroup.check(id);
                updatingPrivilegeChannel = false;
            }
            return;
        }
    }

    private void refreshDebugLog() {
        if (debugRows == null) return;
        String log = BridgeLog.read();
        if (log.equals(lastRenderedDebugLog) && activeDebugFilter.equals(lastRenderedDebugFilter))
            return;
        lastRenderedDebugLog = log;
        lastRenderedDebugFilter = activeDebugFilter;
        debugRows.removeAllViews();
        String visible = MainScreenPresentation.recentLogLines(log, activeDebugFilter, 60);
        if (visible.startsWith("暂无") || visible.startsWith("此分类")) {
            TextView empty = description(visible);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(28), dp(8), dp(28));
            debugRows.addView(empty);
            return;
        }
        String[] lines = visible.split("\\R");
        for (int index = 0; index < lines.length; index++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            row.setPadding(dp(2), dp(6), dp(2), dp(6));

            View dot = new View(this);
            dot.setBackground(
                    rounded(
                            MainScreenPresentation.isErrorLog(lines[index]) ? DANGER : PRIMARY,
                            4,
                            Color.TRANSPARENT,
                            0));
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(7), dp(7));
            dotParams.topMargin = dp(5);
            row.addView(dot, dotParams);

            LinearLayout copy = column(dp(9));
            TextView metadata =
                    label(
                            MainScreenPresentation.logMetadata(lines[index]),
                            10,
                            MUTED,
                            Gravity.START);
            copy.addView(metadata);
            TextView title =
                    label(
                            MainScreenPresentation.activitySummary(lines[index]),
                            13,
                            TEXT,
                            Gravity.START);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            copy.addView(title, matchWithTop(1));
            TextView detail =
                    label(MainScreenPresentation.eventBody(lines[index]), 11, MUTED, Gravity.START);
            detail.setTypeface(Typeface.MONOSPACE);
            copy.addView(detail, matchWithTop(1));
            row.addView(copy, weighted());
            debugRows.addView(row);

            if (index < lines.length - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(BORDER);
                LinearLayout.LayoutParams dividerParams =
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                dividerParams.leftMargin = dp(18);
                debugRows.addView(divider, dividerParams);
            }
        }
    }

    private void copyDebugLog() {
        try {
            String value = BridgeLog.read();
            getSystemService(ClipboardManager.class)
                    .setPrimaryClip(
                            ClipData.newPlainText(
                                    "TeleSIM Debug Log",
                                    DiagnosticExportFiles.clipboardText(value)));
            toast(value.length() > 32 * 1024 ? "已复制最近日志；完整日志请使用导出诊断" : "日志已复制");
        } catch (RuntimeException error) {
            BridgeLog.error("debug_copy_failed", error);
            toast("复制失败，请使用导出诊断分享日志文件");
        }
    }

    private void exportDebugLog() {
        DIAGNOSTIC_WORKER.execute(() -> {
            String payload = CallDiagnostics.export(this) + "\n\n" + BridgeLog.read();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed())
                    shareDiagnosticFile("TeleSIM 通话流程与诊断", "导出流程与诊断日志", payload);
            });
        });
    }

    private void shareCrashReport() {
        String payload =
                CrashReportSharePayload.compose(
                        CrashReportStore.read(getFilesDir()), BridgeLog.read());
        if (payload.isBlank()) {
            toast("暂无闪退报告");
            return;
        }
        shareDiagnosticFile("TeleSIM Android 闪退报告", "发送闪退报告", payload);
    }

    private void shareDiagnosticFile(String subject, String chooser, String payload) {
        try {
            DiagnosticExportProvider.share(this, subject, chooser, payload);
        } catch (Exception error) {
            BridgeLog.error("diagnostic_export_failed", error);
            toast("无法打开系统分享，请稍后重试；诊断日志仍保存在本机");
        }
    }

    private void maybeShowCrashReportPrompt() {
        if (!resumed || startupSetupInFlight || isFinishing() || isDestroyed()) return;
        if (crashPromptShown || !CrashReportStore.hasReport(getFilesDir())) return;
        crashPromptShown = true;
        new AlertDialog.Builder(this)
                .setTitle("检测到上次闪退")
                .setMessage("TeleSIM 已在本机保存脱敏报告。不会自动上传，是否现在分享？")
                .setPositiveButton("分享", (ignored, which) -> shareCrashReport())
                .setNeutralButton("查看", (ignored, which) -> showPage(Page.DEBUG))
                .setNegativeButton("稍后", null)
                .show();
    }

    private boolean dialerRoleHeld() {
        RoleManager manager = getSystemService(RoleManager.class);
        return manager != null
                && manager.isRoleAvailable(RoleManager.ROLE_DIALER)
                && manager.isRoleHeld(RoleManager.ROLE_DIALER);
    }

    private void refreshCloudSMSStatus() {
        if (cloudSMSStatus == null) return;
        var summary = StandaloneAgentService.smsSummary();
        if (summary.equals(cloudSMSStatus.getTag())) return;
        cloudSMSStatus.setTag(summary);
        boolean visible = summary.result() != CloudSMSStatus.Result.NONE;
        cloudSMSStatus.setVisibility(visible ? View.VISIBLE : View.GONE);
        cloudSMSStatus.setText(visible ? "短信 · " + summary.description() : "");
        if (visible) {
            cloudSMSStatus.setTextColor(
                    summary.retrying() > 0 || summary.result() == CloudSMSStatus.Result.REJECTED
                            ? WARNING
                            : MUTED);
        }
    }

    private void refreshPrivilegeTile() {
        if (privilegeHealthTile == null) return;
        ShizukuBridgeManager manager = ShizukuBridgeManager.get(this);
        boolean ready = manager.privilegeConnected();
        showText(
                privilegeHealthTile.state, ready ? manager.activePrivilegeLabel() + " 已连接" : "待连接");
        privilegeHealthTile.state.setTextColor(ready ? PRIMARY : WARNING);
        privilegeHealthTile.icon.setImageTintList(
                ColorStateList.valueOf(ready ? PRIMARY : WARNING));
    }

    private boolean privilegeReady() {
        return ShizukuBridgeManager.get(this).privilegeConnected();
    }

    private boolean pcmBridgeRunning() {
        return ShizukuBridgeManager.get(this).bridgeRunning();
    }

    private String latestActivity() {
        String line = MainScreenPresentation.recentLogLines(BridgeLog.read(), "", 1);
        return "暂无 Debug 日志".equals(line)
                ? "等待连接活动"
                : "刚刚 · " + MainScreenPresentation.activitySummary(line);
    }

    private LinearLayout pageRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(30));
        root.setBackgroundColor(BG);
        return root;
    }

    private ScrollView scroll(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(
                content,
                new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private LinearLayout card(int color) {
        LinearLayout card = new LinearLayout(this);
        card.setBackground(rounded(color, 24, BORDER, 0));
        return card;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout column(int startPadding) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        if (startPadding > 0) column.setPadding(startPadding, 0, 0, 0);
        return column;
    }

    private TextView sectionTitle(String value) {
        TextView title = label(value, 18, TEXT, Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private TextView overline(String value) {
        TextView text = label(value, 12, MUTED, Gravity.START);
        text.setLetterSpacing(0.04f);
        return text;
    }

    private TextView description(String value) {
        TextView text = label(value, 13, MUTED, Gravity.START);
        text.setLineSpacing(dp(2), 1f);
        return text;
    }

    private TextView label(String value, int sp, int color, int gravity) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setGravity(gravity);
        view.setFontFeatureSettings("kern");
        return view;
    }

    private EditText input(String hint, int type) {
        EditText view = new EditText(this);
        view.setHint(hint);
        view.setHintTextColor(MUTED);
        view.setTextColor(TEXT);
        view.setTextSize(15);
        view.setInputType(type);
        view.setSingleLine(true);
        view.setPadding(dp(14), dp(11), dp(14), dp(11));
        view.setBackground(rounded(SURFACE, 15, BORDER, 1));
        return view;
    }

    private TextView primaryButton(String title) {
        TextView button = label(title, 16, LocalPhoneUI.onAccent(this), Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setMinHeight(dp(54));
        button.setPadding(dp(16), dp(13), dp(16), dp(13));
        button.setBackground(LocalPhoneUI.ripple(this, PRIMARY, 28));
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private TextView secondaryButton(String title) {
        TextView button = label(title, 14, TEXT, Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setMinHeight(dp(50));
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setBackground(LocalPhoneUI.ripple(this, SURFACE, 24));
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private ImageView icon(int resource, int tint, int contentSize) {
        ImageView view = new ImageView(this);
        view.setImageResource(resource);
        view.setImageTintList(ColorStateList.valueOf(tint));
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setMinimumWidth(dp(contentSize));
        view.setMinimumHeight(dp(contentSize));
        return view;
    }

    private GradientDrawable rounded(int color, int radius, int strokeColor, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        if (!LocalPhoneUI.dark(this)
                && (color == Color.rgb(20, 80, 73)
                        || color == Color.rgb(17, 66, 57)
                        || color == Color.rgb(15, 66, 56)
                        || color == Color.rgb(76, 58, 25)
                        || color == Color.rgb(57, 31, 36))) color = LocalPhoneUI.container(this);
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (strokeWidth > 0 && strokeColor != Color.TRANSPARENT) {
            drawable.setStroke(dp(strokeWidth), strokeColor);
        }
        return drawable;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout.LayoutParams weightedWithStart(int start) {
        LinearLayout.LayoutParams params = weighted();
        params.leftMargin = dp(start);
        return params;
    }

    private LinearLayout.LayoutParams weightedWithEnd(int end) {
        LinearLayout.LayoutParams params = weighted();
        params.rightMargin = dp(end);
        return params;
    }

    private LinearLayout.LayoutParams matchWithTop(int top) {
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        return params;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == DIAGNOSTIC_TXT_REQUEST) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                Uri destination = data.getData();
                DIAGNOSTIC_WORKER.execute(() -> {
                    try (java.io.OutputStream output =
                            getContentResolver().openOutputStream(destination, "wt")) {
                        if (output == null) throw new java.io.IOException("document unavailable");
                        String report =
                                AudioWatchdogReport.compose(
                                        AppInformation.version(this),
                                        Build.VERSION.SDK_INT,
                                        Build.MANUFACTURER,
                                        Build.MODEL,
                                        BridgeLog.read());
                        output.write(report.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        runOnUiThread(() -> toast("Watchdog TXT 已保存"));
                    } catch (Exception error) {
                        runOnUiThread(() -> toast("保存 TXT 失败，请重试或使用复制日志"));
                    }
                });
            }
            return;
        }
        refreshShizukuStatus();
        if (request == ROLE_REQUEST) {
            continueAfterSystemRoleRequest();
        } else if (request == DEFAULT_APPS_REQUEST) {
            if (dialerRoleHeld()) startAgent();
            else {
                toast("TeleSIM 仍未获得默认电话角色");
                completeStartupSetup();
            }
        } else if (request == SHIZUKU_SETUP_REQUEST) {
            startupSetupInFlight = false;
            startupSetupPending = true;
            scheduleStartupSetup();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // Android may have refused to start it while the app was in the background.
        StandaloneAgentService.start(this);
        if (localPhonePanel != null) localPhonePanel.resume();
        if (startupSetupPending) scheduleStartupSetup();
        if (currentPage == Page.SETTINGS) showPage(Page.SETTINGS);
        if ((currentPage == Page.STATUS || currentPage == Page.SETTINGS) && pcmStatusPoller != null)
            pcmStatusPoller.start();
        refreshShizukuStatus();
        startSMSInboxBaselineIfAuthorized();
        if (startupSetupCompleted && !startupSetupPending && !startupSetupInFlight) {
            handler.post(this::maybeShowCrashReportPrompt);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (localPhonePanel != null) localPhonePanel.pause();
        if (pcmStatusPoller != null) pcmStatusPoller.stop();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (bottomBar != null && bottomBar.getVisibility() == View.GONE) {
            showPage(Page.STATUS);
            return;
        }
        if (currentPage != Page.STATUS) {
            showPage(Page.STATUS);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (localPhonePanel != null) localPhonePanel.close();
        handler.removeCallbacks(startupSetup);
        if (shizukuStartupDialog != null) {
            shizukuStartupDialog.setOnDismissListener(null);
            shizukuStartupDialog.dismiss();
        }
        if (pcmStatusPoller != null) pcmStatusPoller.stop();
        handler.removeCallbacks(debugRefresh);
        closeBindPage();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putString("local_page", currentPage.name());
        outState.putString(
                "local_dial_draft", number == null ? localDialDraft : number.getText().toString());
        outState.putBoolean(SHIZUKU_STARTUP_CHECKED, shizukuStartupPolicy.checked());
        if (bindPage != null) {
            outState.putBoolean("bind_form", bindServer != null);
            outState.putString(
                    "bind_server", bindServer == null ? "" : bindServer.getText().toString());
            outState.putString("bind_code", bindCode == null ? "" : bindCode.getText().toString());
        }
        super.onSaveInstanceState(outState);
    }
}
