# iDroid Ultra 1.0.0 发布说明（Release Notes）

> **Fork 声明**：本项目是 [tiann/iDroid](https://github.com/tiann/iDroid) 上游 `0.10` 基线（commit `dbfcdce`，`0.10-254-gdbfcdce`）的独立分支，
> 分支名 `ultra-merge`，发布版本 **1.0.0**（首个正式开源发布；预发布迭代 v1–v6.13 全部并入本版本）。
> 与上游及 Apple Inc. 均无隶属关系；"iPhone / iOS / Face ID / FairPlay" 等商标归 Apple Inc. 所有。

| 项目 | 值 |
| --- | --- |
| 包名 | `dev.idroid.panel` |
| versionName | `1.0.0` |
| versionCode | `20261237` |
| Git tag | `v1.0.0` |
| 基线 commit | `dbfcdce`（上游 0.10-254） |
| 首个 Ultra commit | `aa894e9`（Ultra v1 on dbfcdce） |
| APK | `iDroid-Ultra-1.0.0.apk`（40,107,272 B） |
| APK SHA-256 | `a4c67ba84b0e4b0a18c7d66607e8c2e001af72bcecda7a9a5a23938833ecc039` |
| 签名 | APK Signature Scheme v2 / v3（同一 keystore，可覆盖安装旧 Ultra v6.x 版） |
| 最低 Android | 8.0（API 26，d8 min-api 26） |
| 目标设备验证 | Redmi Turbo 4 Pro（澎湃 OS 4，已 Root）；其余骁龙/Adreno 机型理论兼容 |

---

## 一、相对上游基线的全部修改清单

### A. 注入框架与 iOS 原生锁屏（核心新增）

新增 `guest/lock/idroid-lock.c`（约 1600 行）与持久化编译桩 `guest/lock/stubs/`
（`libSystem.B.dylib / libobjc.A.dylib / libdispatch.dylib / Foundation` 桩库 + `resign_adhoc` 重签工具及源码）。
产物 `libidroid_lock.dylib` 经 `DYLD_INSERT_LIBRARIES` 注入 **SpringBoard 与 Preferences** 两个进程
（`build/assets/daemons/idroid-inject.conf`）。

- **arm64e 兼容**：`LC_DYLD_CHAINED_FIXUPS`（lld `-fixup_chains`）+ cpusubtype `0x80000002` patch + ad-hoc 重签；
  宿主内核侧 PAC 全禁（`prctl(PR_PAC_SET_ENABLED_KEYS, 0xf, 0)`），`objc_msgSend` 以普通指针调用。
- **密码校验接管**（iOS 26 实测入口，含方法编码日志自证）：
  - `SBFMobileKeyBag`：`unlockWithOptions:error:`、`createStashBagWithOptions:completion:(completionQueue:)`、
    `hasPasscodeSet`、`hasBeenUnlockedSinceBoot`、`isLocked/isUnlocked`、`maxUnlockAttempts`、`beginRecovery:` 等；
  - `SBLockScreenManager`：`_attemptUnlockWithPasscode:mesa:finishUIUnlock:completion:`、
    `_attemptUnlockWithPasscode:mesa:finishUIUnlock:`、`_attemptUnlockWithPasscode:finishUIUnlock:`、
    `attemptUnlockWithPasscode:finishUIUnlock:completion:`、`attemptUnlockWithPasscode:`、
    `passcodeEntryTransientOverlayViewController:authenticatePasscode:`；
    入口处校验 PIN 并发放"放行凭证"（grant flag），`unlockWithOptions:` 消费凭证，杜绝空密码误判；
  - 解锁收尾走系统自己的 `_finishUIUnlockFromSource:withOptions:` / `unlockUIFromSource:withOptions:`，
    **不伪造覆盖层锁屏**。
- **keybag 队列安全**：以 `class_getInstanceVariable(SBFMobileKeyBag,"_queue")` 取私有串行队列
  `com.apple.springboard.keybag`，所有 keybag 状态通知统一 `dispatch_async_f` 到该队列（修复 libdispatch 断言崩溃）。
- **原生数字密码盘**：三层保障——`MCPasscodeManager / MCProfileConnection` 的
  `currentUnlockScreenType / unlockScreenTypeForPasscodeCharacteristics:(outSimplePasscodeType:)` 等策略 hook 返回数字盘类型；
  `SBUIPasscodeLockViewWithKeyboard initWithLightStyle:` 类簇替换为数字盘实例；
  `SBUIPasscodeLockViewFactory` 四个工厂方法强制 style=1。
- **Settings 原生集成**：`DevicePINController` 的改密/验密/关密（`setPIN:completion:`、`attemptValidationWithPIN:`、
  `pinIsAcceptable:outError:`、`_removePinWithOldPassword:`）接管到宿主 PIN 存储；
  向密码页注入原生 `PSSpecifier` 行：**设置 Face ID / Face ID 解锁开关 / 清除 Face ID 数据**（带防重复守卫）；
  生物识别能力门（`biometricType / isPearlSupported / …`）强制返回"支持"。
- **宿主联动**：`LockStore.java`（PIN 加盐 SHA-256 存储、boot 清理）、`LockBridge.java`（面容/录入/清除文件桥）、
  `HostLockSync.java`（安卓锁屏/电源键熄屏 → 写 `lock-host-request` → SpringBoard `lockUIFromSource:1`）。
- **文件协议**（guest `/private/var/idroid/`）：`lock.conf`、`lock-state`、`lock-face-request/result`、
  `lock-enroll-request/result`、`lock-face-clear-request/result`、`lock-host-request`、`lock-host-locked`、
  `lock-refresh-request`、`lock-fail-count`、`lock-hook.log`。
- 启动链：`fwprep job -lockscreen` 每 boot 移除 `SBDontLockEver`，让系统自带锁屏生效。

### B. 2D Face ID（非 SE 的兼容方案）

- `FaceLite.java`：前置摄像头 NV21 → 中心裁切 16×16 灰度向量（去均值）→ 余弦相似度，阈值默认 0.80；
  无 ML/GMS 依赖，跨 HyperOS 版本可用。
- 锁屏出现后 `face_thread` 自动请求宿主验证，匹配成功经 `__faceid__` token + grant 走原生解锁收尾；
  宿主熄屏期间不尝试；每次尝试/结果写日志。
- 录入入口：iOS 设置→密码页原生行，或面板"录入 2D 面容"（相机授权入口）。

### C. 电话 / 短信 / 来电来信桥（`libidroid_phone.dylib` v2 + 宿主）

- 注入进程：`MobilePhone, SpringBoard, InCallService, Preferences`。
- **拨出**：`UIApplication openURL:(options:)`、`LSApplicationWorkspace openSensitiveURL/openURL`、
  以及**全类扫描** `dialWithRequest:(completion:)` / `launchAppForDialRequest:(completion:)` / `dialPhoneNumber:`
  （仅非 SpringBoard 进程扫描，跳过 Swift 类；预发布 v6.12 修复扫描致 SpringBoard 崩溃循环，已并入 1.0.0）；
  `tel:` scheme 解析与百分号解码；写 `phone-request` → `PhoneBridge.java` 用宿主 SIM `ACTION_CALL` 真拨。
- **短信发送**：ChatKit/IMCore `CKConversation sendMessage:` / `sendMessage:newComposition:` /
  `sendMessage:onService:newComposition:` hook，提取正文与收件人写 `sms-request` → `CommBridge.java` 经宿主 `SmsManager` 真发。
- **来电/来信**：宿主 `PhoneStateListener` 响铃写 `call-incoming`、动态注册 `SMS_RECEIVED` 写 `sms-incoming`；
  guest SpringBoard 内 `banner_thread` 经 `UserNotifications` 发 **iOS 原生 banner**；来电同时在宿主原生来电界面接听。
- **能力门**：`TUCallCapabilities` 5 个静态支持查询强制 YES（移除会驱动状态机的 14 个旧门防系统断言崩溃；预发布 v6.12 修复，已并入 1.0.0）。
- 宿主新增 `TelecomBridge.java`（SIM/信号/短信能力）、`CommBridge.java`；
  Manifest 新增 `READ_CALL_LOG`（来电号码），权限组：电话状态/号码/通话记录/拨打/发送/读取/接收短信。

### D. iOS 内蜂窝在网显示

- `CTTelephonyNetworkInfo`：`subscriberCellularProvider / serviceSubscriberCellularProviders /
  currentRadioAccessTechnology / serviceCurrentRadioAccessTechnology` hook，
  构造 `CTCarrier`（运营商名来自宿主每 20s 写入的 `carrier-info`，MCC 460）与 LTE RAT 字典。
- 状态栏：`UIStatusBarSignalStrengthItemView _updateWithRaw:bars:enableRSSI:showFailure:useSmallBars:` 强制 4 格；
  `UIStatusBarServiceItemView setServiceString:` 替换"无服务"为运营商名。
- 设置→蜂窝页、控制中心随之显示运营商与 LTE。

### E. 性能：全局 120Hz 链路

- `UltraRoot.java`（Root 脚本）：extreme 档 CPU 全核 governor `performance` + **scaling_min_freq 锁到 max**、
  GPU（kgsl-3d0 / devfreq）governor `performance` + **min_freq 锁到 max**、`sched_boost=1`、
  `sched_util_clamp_min=1024`、`sched_energy_aware=0`；均衡/省电档自动 `unfloor` 还原（min_freq 有备份文件）；
  `peak/min_refresh_rate` 写目标 Hz；进程 `renice -8` + `oom_score_adj -1000`。
- `DisplayLink.java`：guest 显示层 `Surface.setFrameRate(hz, FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)`（API 30+），
  面板钉在 120Hz 不随内容回落。
- `MainActivity.java`：extreme 档 `Window.setSustainedPerformanceMode(true)` 抗热降频。
- `Gpu.java / PanelView.java`：`forceFps` 开启时绕过省电模式 60Hz 上限与小核 GPU 启发式，guest `--refresh` 锁目标 Hz。
- 内核/图形侧（继承自 Ultra v1 并持续迭代，`kernel/` 51 个文件、`guest/` 13 个跟踪文件＋新增 lock/phone 目录）：PAC 禁用、QoS/nice、rlimit、SysV sem、TCP endpoints、
  home cores 放置；`gpu/patches/metal2vulkan/*`（Adreno 16-bit storage、AFBC、pipeline 缓存、纹理复用等 15 个 patch）、
  `gpu/patches/reims-vgpu/*`（command buffer 保留、viewport、MSAA、深度模板合并等 15 个 patch）、
  `gpu/host/`（display_out / frame_hint / gpu_perf / vulkan_adapt）；`app/jni/display.c` 零拷贝 SurfaceControl 层与帧 pacing。
- **1.0.0 移除无效项**：安卓"动画缩放 0"不再写入（对 iOS 流畅度无作用），旧改动自动还原。

### F. 隐私绿点隐藏（三层）

- 内置 LSPosed 模块 `overlay/`（`PrivacyXposed.java / LsposedPrivacy.java`，含 MIUI 与 AOSP SystemUI hook）；
- RRO `config` 覆盖 + AOSP `DeviceConfig` 隐私旗标；模块读全局设置 `idroid_privacy_hide`，切换免重启。

### G. 方向锁 / 手势盾 / 机型伪装

- `OrientationLockSync.java`：修复 guest 方向锁失效（多模式）。
- `GestureShield.java`：EmuGuard 移植的边缘手势盾（悬浮窗拦截宿主侧滑），可锁定/解锁。
- `Kernel.java` + `kernel/bsd_sysctl.cpp` 等：7 款 iPhone 机型伪装（sysctl/IOKit 上报字段，不替换固件）。

### H. App Store / iCloud / FairPlay 离线解密

- `guest/store/`：`inject_store26.m`、`fishhook.c/h`、`redwood_anisetted.mm`、`redwood_fpdec.c/h`、
  `redwood_bio_ctl.c`、`store_logic.h`、`idroid-inject.conf`（akd/accountsd/AppStore/installd 等 30+ 进程注入）。
- `StoreAuto.java`：`.cred` 自动导入（`fairplay-inbox`）、已安装 App 自动扫描、**全离线解密与重签**；
  `guest/installer/adhoc_sign.h` 安装期 ad-hoc 重签。
- 中继脚本 `scripts/fairplay-relay-prepare.sh / fairplay-relay-swap.sh`、文档 `docs/fairplay-credential-relay.md`
  （凭证生成仍需一台 Apple 设备或 Mac 一次性产出；解密本身不再需要 Mac）。
- `AppleLink.java` 官网保活（15s 探测、断网自动重发布网络/DNS 桥）；`UltraRelay.java` 本地 NAC 转发运行时保留
  （**1.0.0 已删除其 Mac 配置 UI**）。

### I. 安卓全相册直通

- `GalleryBridge.java / AndroidFolder.java / IosFiles.java / IosFileTree.java`：
  安卓相册挂载到 iOS「文件」、一键同步到 iOS 照片库、自动同步开关。

### J. 面板 / 设置精简（1.0.0）

删除：插件中心①–⑰重复清单、Mac 中继全部配置行、宿主拨号/发短信/看收件箱重复按钮、
宿主备用改 PIN / 测试面容 / 清除面容按钮、"实现方式"等冗余说明、动画缩放设置。
保留：性能档/帧率目标/Root 应用/调频查看/重启 iOS、锁屏开关与联动、面容录入、相册、Apple 保活、
权限授予、网络桥刷新、日志分享与诊断。

### K. 日志与诊断

- `LogShare.java` 分享包新增 `lock-hook.log / phone-hook.log / lock-state`（定位注入问题的关键证据链）。
- 注入库自带方法清单/编码 dump（`log_method_types`）、stage 日志、face/dial/sms 命中日志。

### L. 构建系统

- `scripts/build-ultra-apk.sh`：aapt2 + javac + d8 + NDK 编译 JNI + 打包 `build/assets`（含 daemons）+ zipalign + v2/v3 签名。
- `guest/lock/stubs/`：无 Apple SDK 环境下编译 iOS dylib 的桩库与 `resign_adhoc`（打印 `1=SIGNED`）。
- `build/assets/daemons/`：`libidroid_lock.dylib`、`libidroid_phone.dylib`、`idroid-inject.conf` 等随 APK 分发。
- 其余：`scripts/build-store.sh / build-sapd.sh / build-overlay.sh`、多语言资源补齐（de/vi 等）、
  `KNOWN-ISSUES.md / README.md / docs/*` 更新。

---

## 二、预发布开发迭代历史（v1–v6.13，全部并入 1.0.0）

| 版本 | 内部构建 | 关键变更 |
| --- | --- | --- |
| v1–v6.4 | ultra-1… | Ultra 面板、Root 调度、隐私/方向/手势/机型、相册与通讯桥初版、store 注入与注入库基础（commit `aa894e9` 起） |
| v6.5 | ultra-9 | dyld 加载修复：arm64e/chained fixups、两级绑定、`_dispatch_main_q` 宏 |
| v6.6 | ultra-10 | 修全类扫描向 Class 发 `name` 的 brk 崩溃（改 `class_getName`）；`is_prefs` 排除 SpringBoard；responder 守卫 |
| v6.7 | ultra-11 | keybag 通知改走私有串行队列（修 libdispatch 断言）；进锁屏成功 |
| v6.8 | ultra-12 | hook `attemptUnlockWithPasscode:` 自校验 + 工厂 style=1（实测 iOS 26 不走该入口，未生效） |
| v6.9 | ultra-13 | hook `unlockWithOptions:error:` / `authenticatePasscode:` / stash 系列；不再崩溃但 options 取不到密码 |
| v6.10 | ultra-14 | **grant 凭证 + 5 个真实入口 hook**；数字键盘三层保障；密码校验与数字盘真机验证通过 |
| v6.11 | ultra-15 | Face ID 设置原生行 + 能力门；phone dylib v2（拨号扫描/短信/来电来信 banner）；蜂窝显示 |
| v6.12 | ultra-16 | 修 v6.11 全类扫描致 SpringBoard 崩溃循环：SpringBoard 免扫描、能力门 14→5、stage 日志 |
| v6.13 | ultra-17 | 面板冗余/无效设置清理；CPU/GPU 频率下限锁满 + sched_boost + setFrameRate(120) + 持续性能模式 |
| **1.0.0** | 20261237 | 首个正式开源发布：版本号统一 1.0.0；开源源码包＋Release Notes；新增 `scripts/build-ultra-guest.sh` 免 Mac 重建注入库 |

---

## 三、安装与升级注意事项

1. **覆盖安装**：与旧 Ultra 版同一签名，直接覆盖即可；**不要**与上游原版 iDroid 混装（包名相同但签名不同，需先卸载）。
2. **初始锁屏密码 `123456`**（6 位）。请在 iOS「设置 → 面容 ID 与密码」原生修改；旧版无盐 PIN 哈希自动兼容。
3. **权限一次授全**：相机（面容）、电话状态/号码/通话记录/拨打/发送/读取/接收短信（通讯桥）、
   相册全部照片（直通）、悬浮窗（手势盾）。面板内均有授予入口。
4. **Root 可选但强烈建议**：性能锁频、隐私绿点 RRO/DeviceConfig 层、手势盾 appops 依赖 Root；
   无 Root 时锁屏/通讯/相册/解密仍可用，性能档退化为普通调度。
5. **隐私绿点完整效果需 LSPosed 启用内置模块**（面板有管理器入口）；未启用时仍有 RRO + DeviceConfig 两层。
6. **升级后先点一次「立即应用 Root 性能优化」**，再查看「CPU/GPU 调频状态」确认频率已锁满。
7. 每次 boot 会自动清理锁屏请求文件并写 `locked`；宿主熄屏联动默认开启，可在锁屏分区关闭。
8. 反馈问题请走「设置 → 分享日志」ZIP（含 `lock-hook.log / phone-hook.log / lock-state / ikernel.log`），
   不要只发截图——注入类问题靠日志定位。

## 四、已知限制（如实说明）

- **无模拟基带**：拨号/短信由宿主 SIM 真发真接；iOS 信息气泡可能标"未送达"（IMDaemon 无账号），但对方真实收到；
  来电在**宿主原生来电界面**接听，iOS 内同步 banner 提醒。
- **Face ID 为 2D 兼容方案**（16×16 灰度余弦比对），非 Secure Enclave 生物识别；暗光/侧脸可能失败，阈值 0.80 可调；
  安全性低于真 Face ID，勿用于高敏感场景。
- **FairPlay 凭证**仍需一台 Apple 设备或 Mac **一次性**生成 `.cred`；此后解密/重签全离线、免 Mac。
- **120Hz 不保证所有场景**：宿主侧限频/回落已消除；重负载下若 Deliv 低于 120，瓶颈在 guest 内 iOS 渲染本身
  （下一杠杆为渲染分辨率缩放，默认不启用以保清晰度）。
- **extreme 档功耗与发热明显增加**，长时间游戏建议均衡档；持续性能模式已启用但仍受硬件物理限制。
- 机型伪装只改上报字段，不改变固件与 DRM 行为；部分依赖真实硬件 attestation 的服务仍会识别环境。
- 本分支面向**自有设备的研究与个人使用**；绕过 DRM 解密仅限您合法持有的内容，遵守当地法律。

## 五、构建复现

```sh
export ANDROID_HOME=/path/to/android-sdk JAVA_HOME=/path/to/jdk17 \
       ANDROID_NDK=/path/to/android-ndk-r28c \
       VERSION_CODE=20261237 VERSION_NAME=1.0.0
sh scripts/build-ultra-guest.sh        # 交叉编译 lock/phone dylib + 注入配置落位
sh scripts/build-ultra-apk.sh          # 产物 build/apk/idroid-ultra.apk

# iOS 注入库（无 Apple SDK 环境）：
NDK=$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
S=guest/lock/stubs
$NDK/clang -target arm64-apple-ios16.0 -O2 -dynamiclib -nostdlib -fuse-ld=lld \
  -Wl,-fixup_chains -Wl,-adhoc_codesign \
  -Wl,-install_name,/usr/libexec/libidroid_lock.dylib \
  -Wl,-needed_library,$S/libSystem.B.dylib -Wl,-needed_library,$S/libobjc.A.dylib \
  -Wl,-needed_library,$S/libdispatch.dylib -Wl,-needed_library,$S/Foundation \
  guest/lock/idroid-lock.c -o libidroid_lock.dylib
# patch cpusubtype=0x80000002 后：guest/lock/stubs/resign_adhoc libidroid_lock.dylib libidroid_lock.dylib
```

校验：`apksigner verify --verbose`（v2/v3 true）；`unzip -p apk assets/daemons/libidroid_lock.dylib | sha256sum`
应与 `build/assets/daemons/` 内一致。

## 六、许可证与致谢

- 继承上游 **GPL-3.0-or-later**；本分支全部新增代码同许可证开源。
- 致谢：iDroid 上游作者；iOS-Runtime-Headers 社区 dump；nx789j/hakios-ios26 的解锁入口参考；
  Mesa/turnip、metal2vulkan、reims-vgpu 上游；LSPosed 项目。
- 本项目与 Apple Inc. 无关；iOS/iPhone/Face ID/FairPlay 为 Apple Inc. 商标。
- **免责声明**：按"现状"提供，无任何担保；刷机/注入有风险，请自行备份数据并承担使用后果。