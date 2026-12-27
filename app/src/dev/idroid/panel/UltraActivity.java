package dev.idroid.panel;

import java.io.File;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** The iDroid Ultra control centre: 120 Hz lock, root tuning, privacy dot, orientation, gestures and model spoof. */
public final class UltraActivity extends Activity {
    private Ui ui;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView statusLine;
    private SharedPreferences prefs;
    private static final int REQ_PICK_CRED = 4411;
    private static final int REQ_FACE = 7303;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(AppLanguage.wrap(ThemePrefs.wrap(base)));
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        WindowBrightness.apply(this);
        prefs = UltraPrefs.prefs(this);
        ui = new Ui(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(12), dp(16), dp(4));
        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_ui_back);
        back.setColorFilter(ui.accent);
        back.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        back.setPadding(dp(6), 0, dp(10), 0);
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = new TextView(this);
        title.setText("iDroid Ultra");
        title.setTextSize(28);
        title.setTextColor(ui.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title);
        root.addView(bar);

        scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(28));
        scroll.addView(body);
        ui.column(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        if (saved == null) {
            // Apply once when opening the centre so root-backed defaults are in place.
            UltraRoot.applyAsync(this, this::render);
        }
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void reapply() {
        UltraRoot.applyAsync(this, this::render);
    }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        int y = scroll == null ? 0 : scroll.getScrollY();
        body.removeAllViews();

        LinearLayout hero = ui.card(body, "iDroid Ultra 控制中心");
        ui.noteRow(hero, "0.10 原包基线 · 全功能集成版",
                "0.10-254-gdbfcdce + 作者 App Store/iCloud 补丁 + Ultra 内核/性能/隐私/手势/机型增强");
        statusLine = ui.label(hero, "", 13, ui.textSecondary);
        statusLine.setPadding(dp(16), dp(6), dp(16), dp(14));
        updateStatus();
        ui.switchRow(hero, "开机自动应用 Ultra 设置", "启动 iDroid 时自动执行 Root 调优、隐私覆盖与高帧率锁定",
                prefs.getBoolean("apply_on_boot", true), (b, on) -> prefs.edit().putBoolean("apply_on_boot", on).apply());
        ui.row(hero, "更新源", Updater.url(this).isEmpty() ? "未设置 · 点此填写" : Updater.url(this),
                v -> Updater.editUrl(this, this::render));
        ui.button(hero, "检查更新", v -> Updater.checkAndDownload(this));

        // ---- 120 fps + performance ----
        LinearLayout perf = ui.card(body, "性能与帧率");
        ui.switchRow(perf, "强制全局 120 帧", "锁定显示模式、窗口图层与 iOS 刷新节奏为 120 Hz，绕过电池保护/自动降频；空闲时也保持面板 120 Hz 请求",
                UltraPrefs.forceFps(this), (b, on) -> {
                    prefs.edit().putBoolean("force_fps_on", on).apply();
                    reapply();
                });
        ui.row(perf, "强制帧率目标", "当前：" + UltraPrefs.forcedHz(this) + " 帧（Redmi Turbo 4 Pro 屏幕最高 120 Hz）",
                v -> choose("强制帧率目标", new String[]{"60 帧", "90 帧", "120 帧（推荐）", "144 帧", "165 帧"},
                        fpsIndex(UltraPrefs.forcedHz(this)), which -> {
                            int hz = new int[]{60, 90, 120, 144, 165}[which];
                            prefs.edit().putInt("force_fps_hz", hz).putBoolean("force_fps_on", true).apply();
                            reapply();
                        }));
        ui.switchRow(perf, "持续刷新率校准", "前台每秒校准一次；防止 HyperOS 空闲降到 60/0 或热节流偷偷改模式",
                UltraPrefs.refreshGuard(this), (b, on) -> prefs.edit().putBoolean("refresh_guard", on).apply());
        ui.row(perf, "性能档位", "当前：" + UltraPrefs.perfLabel(UltraPrefs.perfProfile(this)) + "（CPU / GPU governor 由 Root 写入）",
                v -> choose("性能档位", new String[]{"极致性能", "均衡", "省电", "关闭（恢复原始 governor）"},
                        perfIndex(UltraPrefs.perfProfile(this)), which -> {
                            String[] vals = {UltraPrefs.PERF_EXTREME, UltraPrefs.PERF_BALANCED, UltraPrefs.PERF_POWER, UltraPrefs.PERF_OFF};
                            prefs.edit().putString("perf_profile", vals[which]).apply();
                            reapply();
                        }));
        ui.switchRow(perf, "Root CPU / GPU 调优", "极致档将 CPU/GPU governor 切到 performance，并关闭 EAS 能量感知；首次运行会备份原始 governor，可一键还原",
                UltraPrefs.rootBoost(this), (b, on) -> {
                    prefs.edit().putBoolean("root_boost", on).apply();
                    reapply();
                });
        ui.switchRow(perf, "iDroid 进程高优先级", "Root renice -8 并将 oom_score_adj 设为 -1000，减少后台回收和掉帧",
                UltraPrefs.processPriority(this), (b, on) -> {
                    prefs.edit().putBoolean("process_priority", on).apply();
                    reapply();
                });
        ui.switchRow(perf, "关闭 Android 系统动画", "将三项动画缩放设为 0，进一步降低合成开销；关闭时恢复 1.0",
                UltraPrefs.disableAnim(this), (b, on) -> {
                    prefs.edit().putBoolean("disable_anim", on).putBoolean("anim_changed_by_ultra", true).apply();
                    reapply();
                });
        ui.button(perf, "立即应用 Root 性能优化", v -> reapply());
        ui.button(perf, "释放后台内存（am kill-all）", v -> {
            new Thread(() -> {
                RootShell.Result r = RootShell.run("am kill-all >/dev/null 2>&1; sync; echo 3 > /proc/sys/vm/drop_caches 2>/dev/null; echo CLEAN_OK", 6000);
                runOnUiThread(() -> toast(r.out.contains("CLEAN_OK") ? "已清理后台并释放缓存" : "清理失败"));
            }, "ultra-mem-clean").start();
        });
        ui.button(perf, "查看 CPU / GPU 调频状态", v -> {
            new Thread(() -> {
                RootShell.Result r = RootShell.run(
                        "echo CPU:; for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do "
                                + "[ -f \"$f\" ] && echo \"${f#/sys/devices/system/cpu/}: $(cat \"$f\")\"; done; "
                                + "echo GPU:; for f in /sys/class/kgsl/kgsl-3d0/devfreq/governor /sys/class/devfreq/*/governor; do "
                                + "[ -f \"$f\" ] && echo \"$f: $(cat \"$f\")\"; done", 6000);
                runOnUiThread(() -> new android.app.AlertDialog.Builder(UltraActivity.this)
                        .setTitle("CPU / GPU 调频状态")
                        .setMessage(r.out.isEmpty() ? "没有读到调频节点" : r.out)
                        .setPositiveButton(android.R.string.ok, null).show());
            }, "ultra-gov-status").start();
        });
        ui.button(perf, "重启 iOS（应用内核/机型伪装）", v -> {
            try {
                Kernel.restart(getApplicationContext());
                toast("已请求重启 iOS");
            } catch (Throwable e) {
                toast("重启失败：" + e.getMessage());
            }
        });
        ui.footer(perf, "提示：强制 120 帧会同时压住 SurfaceFlinger 图层帧率、ADPF hint 与 ikernel --refresh；Redmi Turbo 4 Pro 的 120 Hz 模式会在空闲时继续被请求。系统动画加速只作用于安卓窗口/过渡动画，不再把 iOS 的「减弱动态效果」打开，避免 iOS 26 液态玻璃被简化。");

        // ---- display, privacy, orientation ----
        LinearLayout display = ui.card(body, "显示 · 隐私 · 方向");
        ui.switchRow(display, "隐藏澎湃隐私指示器（绿点）", "内置 Xposed/LSPosed 隐私隐藏模块 + RRO + DeviceConfig 三重方案：拦截 HyperOS MiuiPrivacyController 与 AOSP PrivacyConfig，关闭相机/麦克风/定位/投屏绿点",
                UltraPrefs.hidePrivacyDot(this), (b, on) -> {
                    prefs.edit().putBoolean("hide_privacy_dot", on).apply();
                    reapply();
                });
        ui.noteRow(display, "隐私指示器状态", UltraRoot.privacyStatus(this));
        ui.button(display, "打开 LSPosed / Vector 管理器（如未生效请确认模块已启用）", v -> {
            android.content.Intent it = getPackageManager().getLaunchIntentForPackage("org.lsposed.manager");
            if (it == null) it = getPackageManager().getLaunchIntentForPackage("org.matrix.vector.manager");
            if (it == null) { toast("未安装 LSPosed / Vector 管理器；请先安装 LSPosed 后重启一次"); return; }
            try { startActivity(it); } catch (Throwable e) { toast("无法打开管理器：" + e.getMessage()); }
        });
        ui.row(display, "方向锁修复模式", "当前：" + UltraPrefs.orientLabel(UltraPrefs.orientationMode(this)),
                v -> choose("方向锁修复模式", new String[]{"修复方向锁（推荐）", "强制竖屏", "仅跟随安卓方向锁", "关闭（恢复原始行为）"},
                        orientIndex(UltraPrefs.orientationMode(this)), which -> {
                            String[] vals = {UltraPrefs.ORIENT_FIX, UltraPrefs.ORIENT_PORTRAIT, UltraPrefs.ORIENT_SYSTEM, UltraPrefs.ORIENT_OFF};
                            prefs.edit().putString("orientation_mode", vals[which]).apply();
                            toast("返回 iDroid 后生效");
                            render();
                        }));
        ui.footer(display, "隐私绿点：APK 内已打包经典 Xposed 模块 PrivacyXposed（可被 LSPosed / Vector 加载），开启后会由 root 自动写入 LSPosed 作用域 com.android.systemui 并重启 SystemUI；同时安装 RRO 并设置 DeviceConfig 兜底。若 HyperOS 的 LSPosed 常驻配置尚未重载，重启一次手机即可完全生效。\n\n方向锁修复：检测到安卓「自动旋转」关闭（方向锁定开启）时，直接把 Activity 锁成竖屏，不再相信 iOS 上报的旋转状态；澎湃 4 和 iOS 26 同时锁定也不会再跟着重力感应旋转。");

        // ---- gesture shield ----
        LinearLayout gesture = ui.card(body, "手势屏蔽（内置 EmuGuard）");
        ui.switchRow(gesture, "启用模拟器手势屏蔽", "在屏幕左右边缘加透明触摸拦截条，吞掉 Android 返回/边栏手势；从系统层之外实现，不依赖 LSPosed",
                UltraPrefs.gestureShield(this), (b, on) -> {
                    prefs.edit().putBoolean("gesture_shield", on).apply();
                    if (!on) GestureShield.setLocked(this, false);
                    render();
                });
        ui.switchRow(gesture, "启动时默认锁定", "开启后每次进入 iDroid 都会自动锁定边缘手势，音量上+下可随时切换",
                UltraPrefs.gestureDefaultLock(this), (b, on) -> {
                    prefs.edit().putBoolean("gesture_default_lock", on).apply();
                    render();
                });
        ui.row(gesture, "当前手势盾状态", UltraPrefs.gestureLocked(this) ? "已锁定 · 点击切换为解锁" : "未锁定 · 点击切换为锁定",
                v -> {
                    boolean n = !UltraPrefs.gestureLocked(this);
                    prefs.edit().putBoolean("gesture_locked", n).apply();
                    toast(n ? "手势已锁定（返回 iDroid 生效）" : "手势已解锁");
                    render();
                });
        ui.button(gesture, "检查 / 授予悬浮窗权限", v -> {
            if (Settings.canDrawOverlays(this)) {
                toast("悬浮窗权限已授予");
            } else {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Throwable e) {
                    toast("请手动在系统设置中授予「显示在其他应用上层」");
                }
            }
        });
        ui.footer(gesture, "原「模拟器手势屏蔽 1.6」通过 Xposed hook InsetsPolicy/DisplayPolicy 并按音量上+下切换；本内置版保留同一组合键与锁定语义，并用应用层边缘 Overlay 实现，不需 Xposed。若系统自带的返回手势从更宽区域触发，可把屏幕边缘设为手势导航并保持本开关开启。");

        // ---- model spoof ----
        LinearLayout model = ui.card(body, "机型伪装（内核插件）");
        ui.row(model, "iOS 识别机型", "当前：" + UltraPrefs.modelLabel(UltraPrefs.modelSpoof(this)) + " · " + UltraPrefs.modelSpoof(this),
                v -> {
                    final String[] keys = new String[UltraPrefs.MODELS.length];
                    final String[] labels = new String[UltraPrefs.MODELS.length];
                    int checked = 0;
                    String cur = UltraPrefs.modelSpoof(this);
                    for (int i = 0; i < keys.length; i++) {
                        keys[i] = UltraPrefs.MODELS[i][0];
                        labels[i] = UltraPrefs.MODELS[i][1] + "（" + keys[i] + "）";
                        if (keys[i].equals(cur)) checked = i;
                    }
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("选择伪装机型（重启 iOS 生效）")
                            .setSingleChoiceItems(labels, checked, (d, which) -> {
                                prefs.edit().putString("model_spoof", keys[which]).apply();
                                d.dismiss();
                                toast("已选择 " + UltraPrefs.modelLabel(keys[which]) + "，重启 iOS 生效");
                                render();
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                });
        ui.noteRow(model, "固件基线", "iPhone14,7 · iOS 27.2.1 · 24B156（伪装只改 sysctl/IOKit 上报字段，不替换固件）");
        ui.button(model, "重启 iOS 使机型生效", v -> {
            try {
                Kernel.restart(getApplicationContext());
                toast("已请求重启 iOS");
            } catch (Throwable e) {
                toast("重启失败：" + e.getMessage());
            }
        });
        ui.footer(model, "机型伪装通过 ikernel 启动参数 --spoof-model/--spoof-board 注入：覆盖 hw.machine / hw.model / hw.target / IOKit DeviceTree 的 model 与 compatible。部分系统组件仍会按真实 A15 硬件表现，属于正常现象。");

        // ---- native iOS Lock Screen + 2D Face ID ----
        File lockRoot = LockStore.guestRoot(this);
        LockStore.ensureConfig(getApplicationContext(), lockRoot);
        LinearLayout lock = ui.card(body, "iOS 原生锁屏 · 2D 面容 ID（SpringBoard 注入）");
        ui.switchRow(lock, "进入 iOS 原生锁屏", "启动 iOS 后先停留在系统锁屏，上滑调起 iOS 密码键盘或自动 2D 面容识别；关闭则上滑直接进入主屏幕",
                LockStore.isEnabled(lockRoot), (b, on) -> {
                    LockStore.setEnabled(lockRoot, on);
                    toast(on ? "已启用：重启 iOS 后停留在原生锁屏" : "已关闭原生密码锁（上滑直接进入）");
                    render();
                });
        ui.noteRow(lock, "当前状态", LockStore.describe(this) + "\n" + FaceLite.summary(this));
        ui.noteRow(lock, "初始密码", "默认 123456（6 位，匹配 iOS 26 原生键盘）；进入 iOS「设置 → 面容 ID 与密码」可原生开启/修改/关闭密码，也可在「设置 Face ID」里直接录入 2D 面容");
        ui.switchRow(lock, "跟随本机锁屏 / 电源键自动锁住 iOS", "检测到澎湃锁屏或按下电源键熄屏时，通知 iOS 原生 SpringBoard 立即进入锁屏；亮屏后需解锁 iOS",
                UltraPrefs.hostLockSync(this), (b, on) -> {
                    prefs.edit().putBoolean("host_lock_sync", on).apply();
                    toast(on ? "已启用：本机锁屏时 iOS 自动锁定" : "已关闭本机锁屏联动");
                    render();
                });
        ui.switchRow(lock, "启用 2D 面容 ID 解锁", "2D 前置摄像头 16×16 灰度向量比对（强兼容方案）；锁屏出现后自动向前置摄像头验证",
                UltraPrefs.faceEnabled(this) && LockStore.faceReady(lockRoot), (b, on) -> {
                    if (on && !FaceLite.hasTemplate(this)) {
                        UltraPrefs.setFaceEnabled(this, false);
                        LockStore.setFaceReady(lockRoot, false);
                        toast("请先点下方「录入 2D 面容」");
                    } else {
                        UltraPrefs.setFaceEnabled(this, on);
                        LockStore.setFaceReady(lockRoot, on && FaceLite.hasTemplate(this));
                        toast(on ? "2D 面容 ID 已启用" : "2D 面容 ID 已关闭");
                    }
                    render();
                });
        ui.button(lock, "修改锁屏密码", v -> promptTwo("修改锁屏密码",
                "新密码（4~8 位数字）", "再输入一次", "", "",
                (one, two) -> {
                    if (one == null || !one.matches("[0-9]{4,8}")) {
                        toast("密码需为 4~8 位数字");
                        return;
                    }
                    if (!one.equals(two)) {
                        toast("两次输入不一致");
                        return;
                    }
                    LockStore.setPin(lockRoot, one);
                    toast("锁屏密码已修改（重启 iOS 生效）");
                    render();
                }));
        ui.button(lock, "录入 2D 面容（前置摄像头）", v -> enrollFace());
        ui.footer(lock, "原生链路：fwprep job -lockscreen 每 boot 移除 SBDontLockEver → SpringBoard 进入系统自带锁屏；libidroid_lock.dylib 接管 SBFMobileKeyBag / Settings 的密码校验、改密、关闭密码与 Face ID 录入入口，密码和 2D 面容均在 iOS「设置 → 面容 ID 与密码」内原生设置。宿主监听安卓锁屏/电源键熄屏并写入锁屏指令，SpringBoard 收到后调用系统 lockUIFromSource:1 立即锁定。");

        // ---- Android gallery ----
        LinearLayout gallery = ui.card(body, "安卓全相册 → iOS 直通");
        ui.noteRow(gallery, "权限与同步状态", GalleryBridge.status(this));
        ui.button(gallery, "授予安卓相册权限（全部照片 / 视频）", v -> GalleryBridge.requestPermissions(this));
        ui.button(gallery, "挂载安卓相册到 iOS「文件」", v -> {
            if (!GalleryBridge.hasPermission(this)) {
                toast("请先授予安卓相册权限");
                GalleryBridge.requestPermissions(this);
                return;
            }
            AndroidFolder.enableGallery(getApplicationContext(), Device.current(this));
            toast("已挂载：打开 iOS「文件」→ Android → 全部照片与视频 / 相册");
            body.postDelayed(this::render, 700);
        });
        ui.button(gallery, "挂载安卓内部存储（只读）到 iOS「文件」", v -> {
            if (!android.os.Environment.isExternalStorageManager()) {
                toast("请授予「所有文件访问」权限");
                try {
                    startActivity(new android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    try {
                        startActivity(new android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    } catch (Exception e2) { toast("无法打开所有文件访问设置"); }
                }
                return;
            }
            AndroidFolder.enableInternal(getApplicationContext(), Device.current(this));
            toast("已挂载：打开 iOS「文件」→ Android → 内部存储");
            body.postDelayed(this::render, 700);
        });
        ui.switchRow(gallery, "剪贴板双向同步（自动）", "安卓复制的文字 iOS 可直接粘贴；iOS 复制的文字安卓也能粘贴（iDroid 在前台时生效）",
                UltraPrefs.clipSync(this), (b, on) -> {
                    prefs.edit().putBoolean("clip_sync", on).apply();
                    if (on) UltraClipSync.start(this); else UltraClipSync.stop();
                    toast(on ? "剪贴板双向同步已开启" : "剪贴板双向同步已关闭");
                    render();
                });
        ui.switchRow(gallery, "同步视频（占用更多存储）", "同步到 iOS 照片目录时是否也复制视频文件；关闭则只同步照片",
                GalleryBridge.syncVideo(this), (b, on) -> {
                    GalleryBridge.setSyncVideo(getApplicationContext(), on);
                    render();
                });
        ui.switchRow(gallery, "自动同步新增照片 / 视频", "相册权限已授予时，每 45 秒检查 MediaStore 并增量复制到 iOS DCIM/100APPLE",
                GalleryBridge.autoSync(this), (b, on) -> {
                    GalleryBridge.setAutoSync(getApplicationContext(), on);
                    if (on) GalleryBridge.start(getApplicationContext());
                    render();
                });
        ui.button(gallery, "立即同步全部相册到 iOS 照片库", v -> {
            if (!GalleryBridge.hasPermission(this)) {
                toast("请先授予安卓相册权限");
                GalleryBridge.requestPermissions(this);
                return;
            }
            boolean started = GalleryBridge.syncAll(getApplicationContext(), this::render);
            toast(started ? "已开始后台同步，可返回桌面等待" : "同步已在运行中");
            body.postDelayed(this::render, 1500);
        });
        ui.footer(gallery, "双重方案：①「文件直通」把 MediaStore 全部照片/视频按「全部照片与视频 / 相册」虚拟目录挂进 iOS 文件 App，不占额外空间、随时可看；②「同步到 iOS 照片库」增量复制到 guest private/var/mobile/Media/DCIM/100APPLE，iOS「照片」App 在重启/重新索引后显示全部安卓照片。所有相册内容只在本机读取，不上传。");

        // ---- Apple store / automatic decrypt ----
        LinearLayout store = ui.card(body, "Apple 账号 · App Store 自动解密");
        ui.switchRow(store, "自动导入凭证并自动解密", "后台每秒检测 fairplay-inbox 与 guest 凭证目录；发现有效 .cred 后写入 0600 权限、置 armed 标记并调用 /v1/fairplay/scan",
                StoreAuto.autoImportEnabled(this), (b, on) -> {
                    prefs.edit().putBoolean("auto_import_cred", on).apply();
                    if (on) StoreAuto.maybeAutoAsync(this, this::render);
                    render();
                });
        ui.noteRow(store, "内置解密服务状态", StoreAuto.status(this));
        ui.button(store, "选择 .cred 凭证并立即解密", v -> pickCredential());
        ui.button(store, "立即扫描已安装 App 并解密", v -> {
            toast("正在扫描并解密，请稍候…");
            StoreAuto.scanAsync(this, result -> {
                toast(result.contains("HTTP 200") ? "自动解密扫描完成" : "扫描返回异常，请查看状态");
                render();
            });
        });
        ui.button(store, "刷新 Apple 服务状态（redwood 6969 / sapd 8099）", v -> new Thread(() -> {
            String h = StoreAuto.refreshHealth(getApplicationContext());
            runOnUiThread(() -> new android.app.AlertDialog.Builder(UltraActivity.this)
                    .setTitle("Apple 服务自检")
                    .setMessage(h + "\n\n凭证数量：" + StoreAuto.countCreds(getApplicationContext()))
                    .setPositiveButton(android.R.string.ok, null).show());
            render();
        }, "ultra-store-health").start());
        ui.footer(store, "已内置：libidroid_store.dylib / idroid-inject.conf / redwood_anisetted / redwood_fpdec / redwood_bio_ctl / sapd / APNs 注入。把 <user8>_<kid8>.cred 放进 Android/data/dev.idroid.panel/files/fairplay-inbox 会自动导入；凭证必须由 Apple 设备或 Mac 用 idroid-cred 生成，每个 selector 一份，随后全离线解密。");

        // ---- Apple keepalive (no Mac needed) ----
        LinearLayout relay = ui.card(body, "Apple 服务保活");
        ui.switchRow(relay, "Apple 官网常驻保活", "每 15 秒探测 www.apple.com，断网时自动重新发布移动网络/DNS 桥，并在后台驱动凭证自动扫描",
                UltraPrefs.appleKeepalive(this), (b2, on) -> {
                    prefs.edit().putBoolean("apple_keepalive", on).apply();
                    new Thread(() -> AppleLink.start(getApplicationContext()), "ultra-apple-toggle").start();
                    render();
                });
        ui.noteRow(relay, "Apple 连通性", AppleLink.status(this));
        ui.row(relay, "立即检测 Apple 官网", "执行一次 HTTPS 探测并刷新移动网络状态",
                v -> {
                    AppleLink.probeNowAsync(getApplicationContext());
                    toast("正在探测 Apple 官网…");
                    body.postDelayed(this::render, 5500);
                });

        // ---- host SIM telecom bridge ----
        LinearLayout telecom = ui.card(body, "移动通信 · 宿主 SIM 通讯桥");
        ui.noteRow(telecom, "SIM 与移动网络", TelecomBridge.summary(this));
        ui.noteRow(telecom, "iOS 电话拨号直通桥", PhoneBridge.status(this));
        ui.button(telecom, "授予通话 / 短信 / 电话状态权限", v -> {
            TelecomBridge.requestPermissions(this);
            toast("授权后返回本页即可使用宿主 SIM 通话与短信");
        });
        ui.button(telecom, "刷新移动网络 / DNS 桥接", v -> new Thread(() -> {
            String r = TelecomBridge.triggerNetworkRefresh(getApplicationContext());
            runOnUiThread(() -> { toast(r); render(); });
        }, "ultra-net-refresh").start());
        ui.footer(telecom, "拨号 / 短信 / 来电 / 来信已全部走 iOS 原生界面：libidroid_phone.dylib 注入拨号与 ChatKit 发送入口，由宿主 SIM 真发真接；此处仅保留权限与网络桥维护。");

        // ---- diagnostics ----
        LinearLayout diag = ui.card(body, "Root 诊断");
        Boolean rc = RootShell.cached();
        ui.code(diag, "root: " + (Boolean.TRUE.equals(rc) ? "可用" : Boolean.FALSE.equals(rc) ? "不可用 · " + RootShell.suOutput() : "检测中…") + "\n"
                + "状态: " + UltraRoot.status(this) + "\n"
                + "隐私: " + UltraRoot.privacyStatus(this) + "\n"
                + "机型: " + UltraPrefs.modelSpoof(this) + " (" + UltraPrefs.modelBoard(UltraPrefs.modelSpoof(this)) + ")\n"
                + "帧率: " + UltraPrefs.forcedHz(this) + " Hz / force=" + UltraPrefs.forceFps(this) + "\n"
                + "iOS: " + Device.current(this).name + " · " + Device.current(this).system + " " + Device.current(this).version);
        ui.button(diag, "重新检测 Root 并应用", v -> {
            new Thread(() -> {
                RootShell.reset();
                boolean ok = RootShell.available();
                UltraRoot.applyAll(getApplicationContext());
                runOnUiThread(() -> {
                    toast(ok ? "Root 可用，设置已应用" : "Root 不可用");
                    render();
                });
            }, "ultra-root-redetect").start();
        });
        ui.footer(body, "iDroid Ultra " + UltraPrefs.VERSION + " · 包名与数据目录保持 dev.idroid.panel，升级不丢 iOS rootfs 与 App Store 凭证。");

        if (y > 0) scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void updateStatus() {
        if (statusLine == null) return;
        Boolean root = RootShell.cached();
        boolean known = root != null;
        statusLine.setText((Boolean.TRUE.equals(root) ? "● Root 已连接"
                        : Boolean.FALSE.equals(root) ? "● Root 未连接（需要 Magisk / KernelSU 授权）"
                        : "● 正在检测 Root…")
                + "   ·   " + (UltraPrefs.forceFps(this) ? "强制 " + UltraPrefs.forcedHz(this) + " 帧已开" : "强制帧率已关")
                + "   ·   " + UltraRoot.status(this));
        statusLine.setTextColor(Boolean.TRUE.equals(root) ? ui.ok : ui.warn);
    }

    private int fpsIndex(int hz) {
        int[] vals = {60, 90, 120, 144, 165};
        for (int i = 0; i < vals.length; i++) if (vals[i] == hz) return i;
        return 2;
    }

    private int perfIndex(String p) {
        if (UltraPrefs.PERF_BALANCED.equals(p)) return 1;
        if (UltraPrefs.PERF_POWER.equals(p)) return 2;
        if (UltraPrefs.PERF_OFF.equals(p)) return 3;
        return 0;
    }

    private int orientIndex(String m) {
        if (UltraPrefs.ORIENT_PORTRAIT.equals(m)) return 1;
        if (UltraPrefs.ORIENT_SYSTEM.equals(m)) return 2;
        if (UltraPrefs.ORIENT_OFF.equals(m)) return 3;
        return 0;
    }

    private interface Pick {
        void onPick(int which);
    }

    private void choose(String title, String[] options, int checked, Pick pick) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, checked, (d, which) -> {
                    d.dismiss();
                    pick.onPick(which);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickCredential() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(pick, REQ_PICK_CRED);
        } catch (Throwable e) {
            toast("无法打开文件选择器：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_CRED || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        String prefill = StoreAuto.selectorFromUriName(uri);
        promptText("输入凭证 selector", "格式 user:kid（各 8 位十六进制）", prefill == null ? "" : prefill, selector -> {
            final String sel = StoreAuto.parseSelector(selector);
            if (sel == null) {
                toast("selector 格式无效，应为 user:kid");
                return;
            }
            toast("正在导入并触发自动解密…");
            new Thread(() -> {
                String msg;
                try {
                    String name = StoreAuto.importFromUri(getApplicationContext(), uri, sel);
                    msg = "已导入 " + name + "，正在调用自动解密扫描";
                } catch (Throwable e) {
                    msg = "导入失败：" + e.getMessage();
                }
                final String fm = msg;
                runOnUiThread(() -> toast(fm));
                if (fm.startsWith("已导入")) {
                    StoreAuto.scanAsync(getApplicationContext(), result -> {
                        toast(result.contains("HTTP 200") ? "自动解密扫描完成" : "已导入凭证，扫描服务返回异常");
                        render();
                    });
                }
            }, "ultra-cred-import").start();
        });
    }

    private interface TextPick {
        void done(String value);
    }

    private interface TwoPick {
        void done(String first, String second);
    }

    private void promptText(String title, String hint, String initial, TextPick pick) {
        final EditText input = dialogInput(hint, initial);
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String v = input.getText() == null ? "" : input.getText().toString().trim();
                    pick.done(v);
                })
                .show();
    }

    private void promptTwo(String title, String hint1, String hint2, String initial1, String initial2, TwoPick pick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, 0);
        final EditText one = dialogInput(hint1, initial1);
        final EditText two = dialogInput(hint2, initial2);
        box.addView(one);
        box.addView(two);
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> pick.done(
                        one.getText() == null ? "" : one.getText().toString().trim(),
                        two.getText() == null ? "" : two.getText().toString()))
                .show();
    }

    private EditText dialogInput(String hint, String initial) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(initial == null ? "" : initial);
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextColor(0xffeeeeee);
        input.setHintTextColor(0xff888888);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        return input;
    }

    private void enrollFace() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_FACE);
            return;
        }
        toast("请正对前置摄像头，保持面部在画面中央…");
        FaceLite.enroll(getApplicationContext(), (ok, msg, score) -> {
            toast((ok ? "2D 面容录入成功 · " : "录入失败 · ") + msg);
            if (ok) {
                UltraPrefs.setFaceEnabled(getApplicationContext(), true);
                LockStore.setFaceReady(LockStore.guestRoot(getApplicationContext()), true);
            }
            render();
        });
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == GalleryBridge.REQ_PERMS) {
            if (GalleryBridge.hasPermission(this)) {
                AndroidFolder.enableGallery(getApplicationContext(), Device.current(this));
                toast("相册全部权限已授予，并已启用 iOS 文件直通；可点「立即同步」写入照片库");
            } else {
                toast("未获得完整相册权限（如仅选了部分照片，请重试并选择「允许所有」）");
            }
            render();
        } else if (request == REQ_FACE) {
            boolean ok = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (ok) enrollFace();
            else toast("未授予相机权限，无法使用 2D 面容");
            render();
        }
    }

    private void applyRelayAsync(String toastText) {
        new Thread(() -> {
            UltraRelay.start(getApplicationContext());
            runOnUiThread(() -> {
                if (toastText != null) toast(toastText);
                render();
            });
        }, "ultra-relay-apply").start();
    }

}
