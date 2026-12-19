package com.aicreation.photodedup;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PERMISSION = 1001;
    private static final int REQ_TRASH = 1002;
    private static final float DEFAULT_THRESHOLD = 0.88f;

    private static final int COLOR_BG = Color.parseColor("#F3F5F9");
    private static final int COLOR_CARD = Color.parseColor("#FFFFFF");
    private static final int COLOR_TEXT = Color.parseColor("#172033");
    private static final int COLOR_MUTED = Color.parseColor("#68738A");
    private static final int COLOR_LINE = Color.parseColor("#E4E9F2");
    private static final int COLOR_ACCENT = Color.parseColor("#2563EB");
    private static final int COLOR_ACCENT_SOFT = Color.parseColor("#EAF1FF");
    private static final int COLOR_DANGER = Color.parseColor("#DC2626");
    private static final int COLOR_DANGER_SOFT = Color.parseColor("#FFF1F1");
    private static final int COLOR_GREEN = Color.parseColor("#15803D");
    private static final int COLOR_GREEN_SOFT = Color.parseColor("#E9F8EE");
    private static final int COLOR_DISABLED = Color.parseColor("#D8DEE9");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(2);
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<Long, Bitmap>(32 * 1024) {
        @Override
        protected int sizeOf(Long key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    private FingerprintCache cache;
    private List<Fingerprint> allPhotos = new ArrayList<>();
    private List<Grouping.Group> currentGroups = new ArrayList<>();
    private final Set<Long> selectedIds = new HashSet<>();
    private List<Long> pendingTrashIds = new ArrayList<>();
    private float threshold = DEFAULT_THRESHOLD;
    private int skippedCount = 0;
    private boolean scanning = false;
    private volatile boolean scanCancelled = false;
    private boolean destroyed = false;
    private boolean updatingAfterDelete = false;
    private int regroupGeneration = 0;
    private boolean waitingForSettings = false;
    private boolean autoStarted = false;
    private Runnable regroupRunnable;

    private LinearLayout controlCard;
    private TextView summaryText;
    private LinearLayout progressRow;
    private ProgressBar scanProgressBar;
    private TextView progressText;
    private TextView rescanButton;
    private SeekBar thresholdSeek;
    private TextView thresholdValue;
    private LinearLayout actionsRow;
    private TextView autoSelectButton;
    private TextView clearSelectButton;
    private FrameLayout contentFrame;
    private ListView listView;
    private GroupAdapter adapter;
    private LinearLayout stateContainer;
    private ProgressBar stateProgress;
    private TextView stateProgressText;
    private LinearLayout bottomBar;
    private TextView selectedCountText;
    private TextView trashButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cache = new FingerprintCache(this);
        buildUi();
        adapter = new GroupAdapter();
        listView.setAdapter(adapter);
        if (hasPhotoPermission()) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!destroyed && !autoStarted) {
                        autoStarted = true;
                        startScan();
                    }
                }
            }, 220);
        } else {
            showInitialState(false, null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingForSettings && hasPhotoPermission()) {
            waitingForSettings = false;
            startScan();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        scanCancelled = true;
        if (regroupRunnable != null) {
            mainHandler.removeCallbacks(regroupRunnable);
        }
        mainHandler.removeCallbacksAndMessages(null);
        scanExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
        if (cache != null) {
            cache.close();
        }
        super.onDestroy();
    }

    // ============================== UI 搭建 ==============================

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    private int dp(float v) {
        return Math.round(v * density());
    }

    private int dpf(float v) {
        return Math.round(v * density());
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        return rounded(color, radiusDp, 0, Color.TRANSPARENT);
    }

    private GradientDrawable rounded(int color, float radiusDp, float strokeDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dpf(radiusDp));
        if (strokeDp > 0) {
            d.setStroke(dp(strokeDp), strokeColor);
        }
        return d;
    }

    private TextView makeText(String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private TextView makePill(String text, int bgColor, int textColor, float sp) {
        TextView tv = makeText(text, sp, textColor, true);
        tv.setBackground(rounded(bgColor, 99));
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        return tv;
    }

    private TextView makeButton(String text, int bgColor, int textColor, float textSp, boolean bold) {
        TextView tv = makeText(text, textSp, textColor, bold);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(rounded(bgColor, 11));
        tv.setPadding(dp(13), dp(9), dp(13), dp(9));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lpm(int w, int h, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return p;
    }

    private void buildUi() {
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(Color.WHITE);
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setFitsSystemWindows(true);

        // 顶部标题
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(14), dp(20), dp(6));
        TextView title = makeText("相似图片清理", 24, COLOR_TEXT, true);
        header.addView(title);
        TextView subtitle = makeText("在本机找出重复保存、压缩或模糊的照片 · 不上传", 12, COLOR_MUTED, false);
        header.addView(subtitle, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 5, 0, 0));
        root.addView(header, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 控制卡片
        controlCard = new LinearLayout(this);
        controlCard.setOrientation(LinearLayout.VERTICAL);
        controlCard.setBackground(rounded(COLOR_CARD, 16, 1, COLOR_LINE));
        controlCard.setElevation(dp(1));
        controlCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        controlCard.setVisibility(View.GONE);

        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);
        summaryText = makeText("", 13, COLOR_TEXT, false);
        summaryText.setLineSpacing(0, 1.15f);
        summaryRow.addView(summaryText, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) summaryText.getLayoutParams()).weight = 1;
        rescanButton = makeButton("重新扫描", COLOR_ACCENT_SOFT, ACCENT_TEXT(), 12, true);
        rescanButton.setPadding(dp(10), dp(6), dp(10), dp(6));
        rescanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!scanning) {
                    startScan();
                }
            }
        });
        summaryRow.addView(rescanButton, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8, 0, 0, 0));
        controlCard.addView(summaryRow, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setVisibility(View.GONE);
        scanProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        scanProgressBar.setMax(100);
        scanProgressBar.setProgress(0);
        scanProgressBar.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
        scanProgressBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#DDE5F2")));
        progressRow.addView(scanProgressBar, lp(0, dp(8)));
        ((LinearLayout.LayoutParams) scanProgressBar.getLayoutParams()).weight = 1;
        progressText = makeText("准备扫描…", 12, COLOR_MUTED, false);
        progressText.setSingleLine(true);
        progressText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        progressRow.addView(progressText, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 10, 0, 0, 0));
        ((LinearLayout.LayoutParams) progressText.getLayoutParams()).weight = 1.2f;
        controlCard.addView(progressRow, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));

        LinearLayout thresholdRow = new LinearLayout(this);
        thresholdRow.setOrientation(LinearLayout.HORIZONTAL);
        thresholdRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView thresholdLabel = makeText("相似度阈值", 12, COLOR_MUTED, false);
        thresholdRow.addView(thresholdLabel, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        thresholdSeek = new SeekBar(this);
        thresholdSeek.setMax(29);
        int initialProgress = Math.round((DEFAULT_THRESHOLD * 100f) - 70f);
        thresholdSeek.setProgress(initialProgress);
        thresholdSeek.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
        thresholdSeek.setThumbTintList(ColorStateList.valueOf(COLOR_ACCENT));
        thresholdSeek.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#DDE5F2")));
        thresholdRow.addView(thresholdSeek, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 8, 0, 4, 0));
        ((LinearLayout.LayoutParams) thresholdSeek.getLayoutParams()).weight = 1;
        thresholdValue = makeText("88%", 13, COLOR_ACCENT, true);
        thresholdValue.setGravity(Gravity.END);
        thresholdRow.addView(thresholdValue, lp(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        controlCard.addView(thresholdRow, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 0));

        actionsRow = new LinearLayout(this);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        autoSelectButton = makeButton("智能勾选多余项", COLOR_ACCENT_SOFT, ACCENT_TEXT(), 12, true);
        autoSelectButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoSelectExtras();
            }
        });
        clearSelectButton = makeButton("清空勾选", Color.parseColor("#F0F3F8"), COLOR_MUTED, 12, false);
        clearSelectButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectedIds.clear();
                adapter.notifyDataSetChanged();
                updateBottomBar();
            }
        });
        actionsRow.addView(autoSelectButton, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) autoSelectButton.getLayoutParams()).weight = 1;
        actionsRow.addView(clearSelectButton, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 8, 0, 0, 0));
        ((LinearLayout.LayoutParams) clearSelectButton.getLayoutParams()).weight = 1;
        controlCard.addView(actionsRow, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));

        root.addView(controlCard, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 12, 8, 12, 4));

        thresholdSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int percent = 70 + progress;
                threshold = percent / 100f;
                thresholdValue.setText(percent + "%");
                if (fromUser && !scanning && !allPhotos.isEmpty()) {
                    scheduleRegroup();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        // 中间内容区：列表 + 空状态/扫描状态卡片
        contentFrame = new FrameLayout(this);
        listView = new ListView(this);
        listView.setDivider(new ColorDrawable(Color.TRANSPARENT));
        listView.setDividerHeight(dp(12));
        listView.setPadding(dp(12), dp(6), dp(12), dp(14));
        listView.setClipToPadding(false);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        listView.setVerticalScrollBarEnabled(false);
        listView.setVisibility(View.GONE);
        contentFrame.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        stateContainer = new LinearLayout(this);
        stateContainer.setOrientation(LinearLayout.VERTICAL);
        stateContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        stateContainer.setBackground(rounded(COLOR_CARD, 18, 1, COLOR_LINE));
        stateContainer.setElevation(dp(1));
        stateContainer.setPadding(dp(22), dp(24), dp(22), dp(22));
        FrameLayout.LayoutParams stateLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        stateLp.setMargins(dp(16), dp(10), dp(16), dp(10));
        contentFrame.addView(stateContainer, stateLp);
        root.addView(contentFrame, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        ((LinearLayout.LayoutParams) contentFrame.getLayoutParams()).weight = 1;

        // 底部操作栏
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(Color.WHITE);
        bottomBar.setElevation(dp(12));
        bottomBar.setPadding(dp(16), dp(10), dp(16), dp(12));
        bottomBar.setVisibility(View.GONE);

        LinearLayout bottomLeft = new LinearLayout(this);
        bottomLeft.setOrientation(LinearLayout.VERTICAL);
        selectedCountText = makeText("已选 0 张", 13, COLOR_TEXT, true);
        bottomLeft.addView(selectedCountText);
        TextView hint = makeText("点图片勾选 · 长按看大图", 11, COLOR_MUTED, false);
        bottomLeft.addView(hint, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 2, 0, 0));
        bottomBar.addView(bottomLeft, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) bottomLeft.getLayoutParams()).weight = 1;

        trashButton = makeButton("移入回收站", COLOR_DISABLED, Color.WHITE, 14, true);
        trashButton.setPadding(dp(16), dp(12), dp(16), dp(12));
        trashButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!updatingAfterDelete) {
                    confirmTrash();
                }
            }
        });
        bottomBar.addView(trashButton, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 10, 0, 0, 0));
        root.addView(bottomBar, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private int ACCENT_TEXT() {
        return Color.parseColor("#1744AA");
    }

    // ============================== 状态面板 ==============================

    private void showInitialState(boolean permissionDenied, String overrideDesc) {
        boolean granted = hasPhotoPermission();
        String desc = overrideDesc != null ? overrideDesc
                : (granted ? "找出重复保存、压缩或模糊的照片\n先人工筛选，确认后再移入系统回收站"
                           : "需要允许访问照片，才能扫描手机中的图片\n所有分析都在本机完成，不会上传");
        String btn = granted ? "开始扫描手机照片" : "授权并开始扫描";
        showStateCard("扫描手机里的图片", desc, btn, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (hasPhotoPermission()) {
                    startScan();
                } else {
                    requestPhotoPermission();
                }
            }
        }, false, null, null);
    }

    private void showStateCard(String titleText, String descText, String actionText,
                               View.OnClickListener action, boolean showProgress,
                               String cancelText, View.OnClickListener cancelAction) {
        if (stateContainer == null) {
            return;
        }
        stateProgress = null;
        stateProgressText = null;
        stateContainer.removeAllViews();
        stateContainer.setVisibility(View.VISIBLE);
        listView.setVisibility(View.GONE);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.empty_icon);
        LinearLayout.LayoutParams iconLp = lp(dp(88), dp(88));
        iconLp.gravity = Gravity.CENTER_HORIZONTAL;
        stateContainer.addView(icon, iconLp);

        TextView title = makeText(titleText, 18, COLOR_TEXT, true);
        title.setGravity(Gravity.CENTER);
        stateContainer.addView(title, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 12, 0, 0));

        TextView desc = makeText(descText, 13, COLOR_MUTED, false);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dpf(3), 1.15f);
        stateContainer.addView(desc, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 7, 0, 0));

        if (showProgress) {
            stateProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            stateProgress.setMax(100);
            stateProgress.setProgress(0);
            stateProgress.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
            stateProgress.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#DDE5F2")));
            stateContainer.addView(stateProgress, lpm(ViewGroup.LayoutParams.MATCH_PARENT, dp(8), 4, 16, 4, 0));

            stateProgressText = makeText("正在读取相册…", 12, COLOR_MUTED, false);
            stateProgressText.setGravity(Gravity.CENTER);
            stateProgressText.setSingleLine(true);
            stateProgressText.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            stateContainer.addView(stateProgressText, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 8, 0, 0));
        }

        if (actionText != null && action != null) {
            TextView button = makeButton(actionText, COLOR_ACCENT, Color.WHITE, 14, true);
            button.setGravity(Gravity.CENTER);
            button.setOnClickListener(action);
            stateContainer.addView(button, lpm(ViewGroup.LayoutParams.MATCH_PARENT, dp(46), 0, 16, 0, 0));
        }
        if (cancelText != null && cancelAction != null) {
            TextView cancel = makeButton(cancelText, Color.parseColor("#F0F3F8"), COLOR_MUTED, 13, false);
            cancel.setGravity(Gravity.CENTER);
            cancel.setOnClickListener(cancelAction);
            stateContainer.addView(cancel, lpm(ViewGroup.LayoutParams.MATCH_PARENT, dp(42), 0, 10, 0, 0));
        }
    }

    private void showScanningState() {
        showStateCard("正在扫描本机照片", "只在本机处理，不会上传任何内容\n正在分析图片指纹并分组…", null, null,
                true, "取消扫描", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (scanning) {
                            scanCancelled = true;
                            showToast("正在取消扫描…");
                        }
                    }
                });
    }

    private void showNoResultState() {
        String desc = "共扫描 " + allPhotos.size() + " 张" + (skippedCount > 0 ? "（跳过 " + skippedCount + " 张无法读取）" : "")
                + "\n可以调低上方相似度阈值再试，或重新扫描";
        showStateCard("没有找到相似图片", desc, "重新扫描", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        }, false, null, null);
        if (isPartialPhotoAccess()) {
            TextView tip = makeText("当前仅允许访问部分照片，可在系统设置中改为允许全部照片", 11, COLOR_MUTED, false);
            tip.setGravity(Gravity.CENTER);
            stateContainer.addView(tip, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 10, 0, 0));
        }
    }

    private void showErrorState(String message) {
        showStateCard("扫描失败", message, "重试", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (hasPhotoPermission()) {
                    startScan();
                } else {
                    requestPhotoPermission();
                }
            }
        }, false, null, null);
        if (message != null && message.contains("权限")) {
            TextView settings = makeButton("打开系统设置", COLOR_ACCENT_SOFT, ACCENT_TEXT(), 13, true);
            settings.setGravity(Gravity.CENTER);
            settings.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAppSettings();
                }
            });
            stateContainer.addView(settings, lpm(ViewGroup.LayoutParams.MATCH_PARENT, dp(42), 0, 10, 0, 0));
        }
    }

    // ============================== 权限 ==============================

    private boolean hasPhotoPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            boolean full = checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
            boolean partial = checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
            return full || partial;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isPartialPhotoAccess() {
        if (Build.VERSION.SDK_INT < 34) {
            return false;
        }
        boolean full = checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
        boolean partial = checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
        return !full && partial;
    }

    private void requestPhotoPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            }, REQ_PERMISSION);
        } else if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES}, REQ_PERMISSION);
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERMISSION);
        }
    }

    private void openAppSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            showToast("无法打开系统设置");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) {
            return;
        }
        if (hasPhotoPermission()) {
            startScan();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("需要照片访问权限")
                .setMessage("没有照片权限就无法扫描手机中的图片。请允许访问照片；如果系统弹窗没有出现，可以到系统设置里手动打开。")
                .setPositiveButton("去设置", (dialog, which) -> {
                    waitingForSettings = true;
                    openAppSettings();
                })
                .setNegativeButton("取消", (dialog, which) -> showInitialState(true, null))
                .show();
    }

    // ============================== 扫描 ==============================

    private void startScan() {
        if (scanning) {
            return;
        }
        if (!hasPhotoPermission()) {
            requestPhotoPermission();
            return;
        }
        scanning = true;
        scanCancelled = false;
        updatingAfterDelete = false;
        regroupGeneration++;
        if (regroupRunnable != null) {
            mainHandler.removeCallbacks(regroupRunnable);
        }
        selectedIds.clear();
        currentGroups = new ArrayList<>();
        allPhotos = new ArrayList<>();
        skippedCount = 0;
        adapter.notifyDataSetChanged();

        controlCard.setVisibility(View.VISIBLE);
        progressRow.setVisibility(View.VISIBLE);
        rescanButton.setVisibility(View.GONE);
        actionsRow.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        thresholdSeek.setEnabled(false);
        scanProgressBar.setMax(100);
        scanProgressBar.setProgress(0);
        progressText.setText("正在读取相册…");
        summaryText.setText("正在扫描图片…");
        showScanningState();

        scanExecutor.execute(() -> {
            final float thresholdSnapshot = threshold;
            PhotoScanner.Result result = PhotoScanner.scan(getApplicationContext(), cache, new PhotoScanner.ProgressCallback() {
                private long lastPost = 0L;

                @Override
                public void onProgress(int done, int total, String currentName) {
                    long now = System.currentTimeMillis();
                    if (done != total && now - lastPost < 40) {
                        return;
                    }
                    lastPost = now;
                    final int fDone = done;
                    final int fTotal = total;
                    final String fName = currentName;
                    mainHandler.post(() -> {
                        if (!destroyed && scanning) {
                            updateScanProgress(fDone, fTotal, fName);
                        }
                    });
                }

                @Override
                public boolean isCancelled() {
                    return scanCancelled;
                }
            });
            final List<Grouping.Group> groups;
            if (!result.cancelled && result.error == null) {
                groups = Grouping.build(result.items, thresholdSnapshot);
            } else {
                groups = null;
            }
            mainHandler.post(() -> {
                if (!destroyed) {
                    onScanFinished(result, groups);
                }
            });
        });
    }

    private void updateScanProgress(int done, int total, String name) {
        if (!scanning) {
            return;
        }
        if (total > 0) {
            scanProgressBar.setMax(total);
            scanProgressBar.setProgress(done);
            if (stateProgress != null) {
                stateProgress.setMax(total);
                stateProgress.setProgress(done);
            }
            String shortName = name == null || name.isEmpty() ? "" : " · " + shorten(name, 20);
            String text = "正在分析 " + done + " / " + total + shortName;
            progressText.setText(text);
            if (stateProgressText != null) {
                stateProgressText.setText(shortName.isEmpty() ? "正在分析图片…" : name);
            }
            summaryText.setText("正在分析 " + done + " / " + total);
        } else {
            progressText.setText("正在读取相册…");
            if (stateProgressText != null) {
                stateProgressText.setText("正在读取相册…");
            }
        }
    }

    private void onScanFinished(PhotoScanner.Result result, List<Grouping.Group> groups) {
        scanning = false;
        thresholdSeek.setEnabled(true);
        progressRow.setVisibility(View.GONE);
        rescanButton.setVisibility(View.VISIBLE);
        if (result.error != null) {
            controlCard.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            showErrorState(result.error);
            showToast(result.error);
            return;
        }
        if (result.cancelled) {
            controlCard.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            actionsRow.setVisibility(View.GONE);
            showInitialState(true, "已取消扫描");
            return;
        }
        allPhotos = result.items;
        skippedCount = result.skipped;
        currentGroups = groups != null ? groups : new ArrayList<>();
        selectedIds.clear();
        refreshUiAfterGroups();
        if (isPartialPhotoAccess()) {
            showToast("当前仅允许访问部分照片，可在系统设置中允许访问全部");
        } else if (!currentGroups.isEmpty()) {
            showToast("找到 " + currentGroups.size() + " 组相似图片");
        }
    }

    private void refreshUiAfterGroups() {
        updatingAfterDelete = false;
        adapter.notifyDataSetChanged();
        updateSummaryText();
        updateBottomBar();
        controlCard.setVisibility(View.VISIBLE);
        rescanButton.setVisibility(scanning ? View.GONE : View.VISIBLE);
        if (currentGroups.isEmpty()) {
            listView.setVisibility(View.GONE);
            stateContainer.setVisibility(View.VISIBLE);
            actionsRow.setVisibility(View.GONE);
            showNoResultState();
        } else {
            actionsRow.setVisibility(View.VISIBLE);
            stateContainer.setVisibility(View.GONE);
            listView.setVisibility(View.VISIBLE);
        }
        setControlsEnabled(!scanning && !allPhotos.isEmpty());
    }

    private void setControlsEnabled(boolean enabled) {
        thresholdSeek.setEnabled(enabled);
        autoSelectButton.setEnabled(enabled);
        clearSelectButton.setEnabled(enabled);
        autoSelectButton.setAlpha(enabled ? 1f : 0.5f);
        clearSelectButton.setAlpha(enabled ? 1f : 0.5f);
    }

    private void updateSummaryText() {
        if (scanning) {
            return;
        }
        int groups = currentGroups.size();
        int grouped = Grouping.countGroupedImages(currentGroups);
        String text = "共扫描 " + allPhotos.size() + " 张 · 找到 " + groups + " 组 / " + grouped + " 张相似图片";
        if (skippedCount > 0) {
            text += "（跳过 " + skippedCount + " 张）";
        }
        if (isPartialPhotoAccess()) {
            text += "\n当前仅授权了部分照片";
        }
        summaryText.setText(text);
    }

    private void scheduleRegroup() {
        if (regroupRunnable != null) {
            mainHandler.removeCallbacks(regroupRunnable);
        }
        regroupRunnable = new Runnable() {
            @Override
            public void run() {
                if (destroyed || scanning || allPhotos.isEmpty()) {
                    return;
                }
                final int gen = ++regroupGeneration;
                final float t = threshold;
                final List<Fingerprint> snapshot = new ArrayList<>(allPhotos);
                scanExecutor.execute(() -> {
                    final List<Grouping.Group> groups = Grouping.build(snapshot, t);
                    mainHandler.post(() -> {
                        if (destroyed || scanning || gen != regroupGeneration) {
                            return;
                        }
                        if (Math.abs(threshold - t) > 0.0001f) {
                            return;
                        }
                        currentGroups = groups;
                        pruneSelection();
                        refreshUiAfterGroups();
                    });
                });
            }
        };
        mainHandler.postDelayed(regroupRunnable, 180);
    }

    private void pruneSelection() {
        Set<Long> visible = new HashSet<>();
        for (Grouping.Group group : currentGroups) {
            for (Grouping.GroupItem item : group.items) {
                visible.add(item.fp.id);
            }
        }
        selectedIds.retainAll(visible);
    }

    // ============================== 选择 / 删除 ==============================

    private void autoSelectExtras() {
        int added = 0;
        for (Grouping.Group group : currentGroups) {
            for (Grouping.GroupItem item : group.items) {
                if (!item.best) {
                    selectedIds.add(item.fp.id);
                    added++;
                }
            }
        }
        adapter.notifyDataSetChanged();
        updateBottomBar();
        if (added > 0) {
            showToast("已勾选 " + added + " 张多余图片，可手动取消");
        } else {
            showToast("当前没有可勾选的多余项");
        }
    }

    private void updateBottomBar() {
        boolean hasGroups = !currentGroups.isEmpty() && !scanning;
        bottomBar.setVisibility(hasGroups ? View.VISIBLE : View.GONE);
        if (!hasGroups) {
            return;
        }
        int count = selectedIds.size();
        selectedCountText.setText(count > 0 ? "已选 " + count + " 张" : "已选 0 张");
        if (updatingAfterDelete) {
            trashButton.setText("正在更新…");
            trashButton.setBackground(rounded(COLOR_DISABLED, 12));
            trashButton.setTextColor(Color.WHITE);
            return;
        }
        trashButton.setText(count > 0 ? "移入回收站 (" + count + ")" : "移入回收站");
        trashButton.setBackground(rounded(count > 0 ? COLOR_DANGER : COLOR_DISABLED, 12));
        trashButton.setTextColor(Color.WHITE);
    }

    private void confirmTrash() {
        if (selectedIds.isEmpty() || updatingAfterDelete) {
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        final List<Long> ids = new ArrayList<>();
        for (Fingerprint fp : allPhotos) {
            if (selectedIds.contains(fp.id)) {
                uris.add(fp.uri);
                ids.add(fp.id);
            }
        }
        if (uris.isEmpty()) {
            return;
        }
        final int count = uris.size();
        new AlertDialog.Builder(this)
                .setTitle("移入回收站确认")
                .setMessage("确定把选中的 " + count + " 张图片移入系统回收站吗？\n\n只移到系统回收站，不会永久删除；之后可在相册的“最近删除/回收站”中恢复。")
                .setPositiveButton("移入回收站", (dialog, which) -> launchTrashRequest(uris, ids))
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchTrashRequest(final List<Uri> uris, final List<Long> ids) {
        pendingTrashIds = new ArrayList<>(ids);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
                startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
            } catch (IntentSender.SendIntentException | IllegalArgumentException | SecurityException e) {
                pendingTrashIds.clear();
                showToast("无法打开系统回收站确认框：" + e.getClass().getSimpleName());
            }
        } else {
            // Android 10 没有统一的回收站确认 API，尝试直接删除；若系统拦截则提示用户升级/手动处理
            final List<Uri> fUris = new ArrayList<>(uris);
            scanExecutor.execute(() -> {
                List<Long> okIds = new ArrayList<>();
                for (int i = 0; i < fUris.size(); i++) {
                    try {
                        if (getContentResolver().delete(fUris.get(i), null, null) > 0) {
                            okIds.add(ids.get(i));
                        }
                    } catch (Exception ignored) {
                    }
                }
                final List<Long> success = okIds;
                mainHandler.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    if (success.isEmpty()) {
                        pendingTrashIds.clear();
                        showToast("Android 10 无法批量移入回收站，请升级系统或在相册中手动删除");
                    } else {
                        pendingTrashIds = new ArrayList<>(success);
                        finishTrashSuccess();
                    }
                });
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TRASH) {
            return;
        }
        if (resultCode == RESULT_OK) {
            finishTrashSuccess();
        } else {
            pendingTrashIds.clear();
            showToast("已取消");
        }
    }

    private void finishTrashSuccess() {
        final List<Long> deleted = new ArrayList<>(pendingTrashIds);
        pendingTrashIds.clear();
        if (deleted.isEmpty()) {
            return;
        }
        Set<Long> deletedSet = new HashSet<>(deleted);
        List<Fingerprint> remaining = new ArrayList<>();
        for (Fingerprint fp : allPhotos) {
            if (!deletedSet.contains(fp.id)) {
                remaining.add(fp);
            }
        }
        allPhotos = remaining;
        selectedIds.removeAll(deletedSet);
        updatingAfterDelete = true;
        updateBottomBar();
        showToast("已移入系统回收站 " + deleted.size() + " 张");
        final int gen = ++regroupGeneration;
        final float t = threshold;
        final List<Fingerprint> snapshot = new ArrayList<>(allPhotos);
        scanExecutor.execute(() -> {
            final List<Grouping.Group> groups = Grouping.build(snapshot, t);
            mainHandler.post(() -> {
                if (destroyed || scanning || gen != regroupGeneration) {
                    return;
                }
                currentGroups = groups;
                pruneSelection();
                refreshUiAfterGroups();
            });
        });
    }

    // ============================== 缩略图 / 预览 ==============================

    private void loadThumbnail(final Fingerprint fp, final ImageView imageView) {
        imageView.setTag(fp.id);
        Bitmap cached = thumbCache.get(fp.id);
        if (cached != null) {
            imageView.setImageBitmap(cached);
            return;
        }
        imageView.setImageDrawable(null);
        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = getContentResolver().loadThumbnail(fp.uri, new Size(320, 320), null);
            } catch (Exception e) {
                try {
                    ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), fp.uri);
                    bmp = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                        Size size = info.getSize();
                        int maxDim = Math.max(size.getWidth(), size.getHeight());
                        if (maxDim > 320) {
                            double scale = 320.0 / maxDim;
                            decoder.setTargetSize(Math.max(1, (int) Math.round(size.getWidth() * scale)),
                                    Math.max(1, (int) Math.round(size.getHeight() * scale)));
                        }
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
                } catch (Exception ignored) {
                }
            }
            if (bmp == null) {
                return;
            }
            final Bitmap result = bmp;
            thumbCache.put(fp.id, result);
            mainHandler.post(() -> {
                if (destroyed) {
                    return;
                }
                Object tag = imageView.getTag();
                if (tag instanceof Long && ((Long) tag) == fp.id) {
                    imageView.setImageBitmap(result);
                }
            });
        });
    }

    private void showPreviewDialog(final Fingerprint fp, final float similarity, final boolean isBest) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(COLOR_CARD, 18));
        box.setClipToOutline(true);

        FrameLayout imageWrap = new FrameLayout(this);
        imageWrap.setBackgroundColor(Color.parseColor("#111827"));
        final ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageWrap.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final ProgressBar loading = new ProgressBar(this);
        loading.setIndeterminate(true);
        FrameLayout.LayoutParams loadingLp = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER);
        imageWrap.addView(loading, loadingLp);
        box.addView(imageWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(310)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView name = makeText(fp.name, 15, COLOR_TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);
        String simText = isBest ? "建议保留 · 最清晰" : "与最清晰图相似度 " + String.format(Locale.US, "%.1f%%", similarity * 100f);
        TextView sim = makeText(simText, 12, isBest ? COLOR_GREEN : COLOR_ACCENT, true);
        info.addView(sim, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 0));
        String meta = fp.width + "×" + fp.height + " · " + formatBytes(fp.sizeBytes)
                + " · 清晰度 " + Math.round(fp.sharpness)
                + (fp.bucket == null || fp.bucket.isEmpty() ? "" : " · " + fp.bucket);
        TextView metaView = makeText(meta, 12, COLOR_MUTED, false);
        metaView.setLineSpacing(dpf(2), 1.12f);
        info.addView(metaView, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 6, 0, 0));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView galleryBtn = makeButton("在相册中打开", Color.parseColor("#F0F3F8"), COLOR_TEXT, 13, true);
        galleryBtn.setGravity(Gravity.CENTER);
        galleryBtn.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(fp.uri, "image/*");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(intent);
                dialog.dismiss();
            } catch (Exception e) {
                showToast("没有可打开图片的相册应用");
            }
        });
        TextView closeBtn = makeButton("关闭", COLOR_ACCENT, Color.WHITE, 13, true);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        btnRow.addView(galleryBtn, lp(0, dp(42)));
        ((LinearLayout.LayoutParams) galleryBtn.getLayoutParams()).weight = 1;
        btnRow.addView(closeBtn, lpm(0, dp(42), 10, 0, 0, 0));
        ((LinearLayout.LayoutParams) closeBtn.getLayoutParams()).weight = 1;
        info.addView(btnRow, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 14, 0, 0));
        box.addView(info);

        dialog.setContentView(box);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            try {
                ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), fp.uri);
                bmp = ImageDecoder.decodeBitmap(source, (decoder, info1, src) -> {
                    Size size = info1.getSize();
                    int maxDim = Math.max(size.getWidth(), size.getHeight());
                    if (maxDim > 1280) {
                        double scale = 1280.0 / maxDim;
                        decoder.setTargetSize(Math.max(1, (int) Math.round(size.getWidth() * scale)),
                                Math.max(1, (int) Math.round(size.getHeight() * scale)));
                    }
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            } catch (Exception ignored) {
            }
            final Bitmap result = bmp;
            mainHandler.post(() -> {
                if (destroyed) {
                    return;
                }
                loading.setVisibility(View.GONE);
                if (result != null) {
                    image.setImageBitmap(result);
                } else {
                    name.setText(fp.name + "（无法预览）");
                }
            });
        });
    }

    // ============================== 列表适配器 ==============================

    private class GroupAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return currentGroups.size();
        }

        @Override
        public Object getItem(int position) {
            return currentGroups.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            return buildGroupView(currentGroups.get(position));
        }
    }

    private View buildGroupView(final Grouping.Group group) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(COLOR_CARD, 16, 1, COLOR_LINE));
        card.setElevation(dp(1));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12), dp(10), dp(10), dp(8));
        TextView title = makeText("相似组 #" + group.index, 15, COLOR_TEXT, true);
        head.addView(title);
        TextView countPill = makePill(group.items.size() + " 张", Color.parseColor("#EEF2F9"), Color.parseColor("#54617A"), 11);
        head.addView(countPill, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 7, 0, 0, 0));
        TextView scorePill = makePill("平均 " + formatScore(group.avgScore) + "%", COLOR_ACCENT_SOFT, ACCENT_TEXT(), 11);
        head.addView(scorePill, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6, 0, 0, 0));
        View spacer = new View(this);
        head.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView quick = makePill("选本组多余", COLOR_ACCENT_SOFT, ACCENT_TEXT(), 11);
        quick.setPadding(dp(8), dp(5), dp(8), dp(5));
        quick.setClickable(true);
        quick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int added = 0;
                for (Grouping.GroupItem item : group.items) {
                    if (!item.best) {
                        selectedIds.add(item.fp.id);
                        added++;
                    }
                }
                adapter.notifyDataSetChanged();
                updateBottomBar();
                if (added > 0) {
                    showToast("已勾选本组 " + added + " 张");
                }
            }
        });
        head.addView(quick);
        card.addView(head);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setPadding(dp(12), 0, dp(12), dp(12));
        scroll.setClipToPadding(false);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (Grouping.GroupItem item : group.items) {
            strip.addView(buildItemCard(item), lpm(dp(146), ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 10, 0));
        }
        scroll.addView(strip);
        card.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private View buildItemCard(final Grouping.GroupItem item) {
        final Fingerprint fp = item.fp;
        final boolean selected = selectedIds.contains(fp.id);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(selected ? COLOR_DANGER_SOFT : COLOR_CARD, 14,
                selected ? 2 : 1, selected ? COLOR_DANGER : COLOR_LINE));
        card.setClipToOutline(true);
        card.setClickable(true);
        card.setLongClickable(true);
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selectedIds.contains(fp.id)) {
                    selectedIds.remove(fp.id);
                } else {
                    selectedIds.add(fp.id);
                }
                adapter.notifyDataSetChanged();
                updateBottomBar();
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showPreviewDialog(fp, item.similarity, item.best);
                return true;
            }
        });

        FrameLayout thumbWrap = new FrameLayout(this);
        thumbWrap.setBackgroundColor(Color.parseColor("#EDF1F7"));
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setPadding(dp(2), dp(2), dp(2), dp(2));
        thumbWrap.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        loadThumbnail(fp, image);

        LinearLayout checkWrap = new LinearLayout(this);
        checkWrap.setOrientation(LinearLayout.HORIZONTAL);
        checkWrap.setGravity(Gravity.CENTER_VERTICAL);
        checkWrap.setBackground(rounded(Color.parseColor("#F2FFFFFF"), 8));
        checkWrap.setPadding(dp(3), dp(3), dp(6), dp(3));
        checkWrap.setClickable(false);
        checkWrap.setFocusable(false);
        CheckBox checkBox = new CheckBox(this);
        checkBox.setChecked(selected);
        checkBox.setText("删除");
        checkBox.setTextSize(11);
        checkBox.setTextColor(Color.parseColor("#374151"));
        checkBox.setButtonTintList(new ColorStateList(
                new int[][]{ {android.R.attr.state_checked}, {} },
                new int[]{ COLOR_DANGER, Color.parseColor("#6B7280") }));
        checkBox.setClickable(false);
        checkBox.setFocusable(false);
        checkBox.setMinWidth(0);
        checkBox.setMinimumWidth(0);
        checkBox.setPadding(0, 0, 0, 0);
        checkBox.setScaleX(0.9f);
        checkBox.setScaleY(0.9f);
        checkWrap.addView(checkBox);
        FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        checkLp.setMargins(dp(5), dp(5), 0, 0);
        thumbWrap.addView(checkWrap, checkLp);

        TextView badge;
        if (item.best) {
            badge = makePill("建议保留", COLOR_GREEN, Color.WHITE, 10);
        } else {
            badge = makePill("相似度 " + Math.round(item.similarity * 100f) + "%", Color.parseColor("#CC172033"), Color.WHITE, 10);
        }
        badge.setPadding(dp(6), dp(3), dp(6), dp(3));
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        badgeLp.setMargins(0, dp(5), dp(5), 0);
        thumbWrap.addView(badge, badgeLp);
        card.addView(thumbWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(9), dp(8), dp(9), dp(9));
        TextView name = makeText(fp.name, 12, COLOR_TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(name);
        TextView meta = makeText(fp.width + "×" + fp.height + " · " + formatBytes(fp.sizeBytes), 10, COLOR_MUTED, false);
        meta.setSingleLine(true);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(meta, lpm(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 4, 0, 0));
        card.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    // ============================== 工具函数 ==============================

    private void showToast(String message) {
        if (!destroyed) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    private static String formatScore(double score) {
        if (Math.abs(score - Math.rint(score)) < 0.05) {
            return String.valueOf((int) Math.rint(score));
        }
        return String.format(Locale.US, "%.1f", score);
    }

    private static String shorten(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, Math.max(1, maxLength - 1)) + "…";
    }
}