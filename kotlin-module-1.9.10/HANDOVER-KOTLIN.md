# 交接文档 · CellularVip Kotlin 模块（LSPosed）

> 面向接手的人：读完这份就能构建、验证、继续改。
> 最后更新：2026-12-04 · 对应 App **Cellular-Pro 1.9.10 (versionCode 109)**

---

## 1. 这是什么

一个 LSPosed 模块，目标包名 `make.more.r2d2.cellular_pro`。
作用是把 Cellular-Pro 中被权益校验拦住的功能开放，并去掉开屏广告。

**不改 APK、不重签名**，只在进程内 hook。

模块自身包名：`com.abusegpt.cellularpro.unlock`

---

## 2. 环境与构建

| 项 | 值 |
|---|---|
| 语言 | Kotlin 2.0.21，JDK 17（`D:\JDK`，**必须用它**，`JAVA_HOME` 要显式设置） |
| 构建 | Gradle 8.9 + AGP 8.7.3 |
| NDK | 26.3.11579264（只有一个未被使用的原生补丁模块） |
| minSdk / targetSdk | 23 / 35 |
| ABI | arm64-v8a + armeabi-v7a |
| libxposed | API 100–102，`minApiVersion=100` `targetApiVersion=102` |
| 产物 | `app/build/outputs/apk/release/app-release.apk`（约 1.24 MB） |

**构建命令（必须用 PowerShell，不要用 MSYS bash——`$env:USERPROFILE` 会被吃掉，静默失败）：**

```powershell
$env:JAVA_HOME="D:\JDK"
$g=(Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.9-bin\*\gradle-8.9\bin\gradle.bat" |
    Select-Object -First 1).FullName
Set-Location "D:\pojie应用\jiesuo\cellular-vip"
& $g --no-daemon assembleRelease
```

安装 + 生效：

```bash
adb push app/build/outputs/apk/release/app-release.apk /data/local/tmp/cvip.apk
adb shell su -c "pm install -r -d /data/local/tmp/cvip.apk"
adb shell am force-stop make.more.r2d2.cellular_pro   # 必须，模块只在进程启动时注入
adb shell am start -n make.more.r2d2.cellular_pro/make.more.r2d2.cellular_pro.activity.SplashGuideActivity
```

---

## 3. 文件地图

### 正在使用（改这些才有意义）

| 文件 | 作用 |
|---|---|
| `CellularVipModule.kt` | 入口。`onModuleLoaded` / `onPackageLoaded`，进程身份判断，按开关装配各组件 |
| `SelfTest.kt` | **总开关**。每个功能一个布尔，见第 5 节 |
| `Compat.kt` | 启动自检：逐条报告目标类/资源是否命中，失配时打 W 日志 + 弹 Toast |
| `UiUnlock.kt` | 按资源名前缀（`cbox_lock` / `radio_btn` / `edit_` …）解禁控件、隐藏 VIP 标记 |
| `AdBlocker.kt` | 拦截开屏/插屏/激励/横幅广告的 show/load 方法（穿山甲、优量汇、快手） |
| `SignalDetailGate.kt` | hook `openMember`，把门禁拦截分支改成"已开放" |
| `LockFormKeep.kt` | 阻止定时刷新把用户填好的锁定表单冲掉（只针对 `cbox_lock_nr_pci`） |
| `CellLockApply.kt` | 开 5 秒授权窗口，让 `A0B0.m3.x0()/C0()/Y0()` 返回 true |
| `MenuRedirect.kt` | 权益菜单跳转；**资源 id 优先，中文文案兜底** |
| `ExportRedirect.kt` | 信令导出按钮，按资源名 `btn_export` 判定 |
| `AssistGuard.kt` | 拦"账户权益页"（无权益账号直开必 SIGSEGV，改为 Toast 提示） |
| `MLog.kt` | 日志，tag 前缀统一，便于 grep |
| `Specs.kt` / `ReflectX.kt` / `AppContext` 等 | 支撑工具 |

### 存在但**没有被装配**（历史探针，建议后续删除）

`ActivityTrace` · `AssistProbe` · `CellLockRequestProbe` · `ClickSpy` · `GateTrace` ·
`LayoutProbe` · `LicenceProbe` · `LockClickProbe` · `LockPathProbe` · `LockTrace` ·
`MemberFlags` · `MemberForcer` · `MemberPageFix` · `MemberRecord` · `NativeBridge` ·
`NativePatcher` · `PrefsSweeper` · `Probe` · `QuotaReset` · `SelfKillGuard` ·
`SetCheckedProbe` · `SignalRowProbe` · `ToastSpy` · `WatchdogProbe` · `WriteTrace`

> 这些曾经用于定位问题，现在已经从装配里摘掉。留着不影响运行，但别被它们误导——
> **日志里出现它们的名字说明你在跑旧包**。

---

## 4. 注入流程

```
onModuleLoaded  → 绑定 MLog，记录 framework/api 版本（取不到的字段全部 try/catch）
onPackageLoaded → 1) 包名 == TARGET 或 类指纹命中 → 继续，否则 return
                  2) SelfTest.ENABLED
                  3) 按 CORE / SIGNAL / TRACE / SELF_KILL / PATCH / MISC 装配
                  4) AppContext.whenReady → Compat.report（自检）
```

**类指纹**（`looksLikeTarget`）：`A0B0.m3` 与 `...fragment.FragmentLock` 同时存在即认定为目标。
这样改包名的渠道包也能被识别，而不是死比包名字符串。

装配顺序：`UiUnlock → AdBlocker → [AdGateBypass] → Compat` → `SignalDetailGate → LockFormKeep →
[CellLockApply] → MenuRedirect → AssistGuard → [ExportRedirect]` → … → `Engine`

---

## 5. 开关现状（`SelfTest.kt`）

```kotlin
ENABLED               = true    // 总开关
CORE                  = true    // UiUnlock + AdBlocker + Compat
SIGNAL                = true    // 信令/锁定/菜单一组
EXPORT                = true    // 信令导出
CELL_LOCK_APPLY       = true    // 锁小区授权窗口
MEMBER_FIX / MISC     = true
AD_GATE               = false   // 广告墙直达（会改变锁网交互路径，默认关）
CELL_LOCK_DIALOG      = false   // 绕过警告框直接下发（未验证，默认关）
PATCH                 = false   // 原生内存补丁（未验证）
MEMBER_RECORD         = false   // 构造权益记录（会触发看门狗自杀，务必保持关）
TRACE / 各种 SPY      = false   // 全部诊断开关
FORCE_COMPAT_MISMATCH = false   // 仅用于验证自检链路，交付包必须为 false
```

---

## 6. 目标 App 的特征（改动前必读）

- **DEX2C**：约 57% 的方法体是 `ACC_NATIVE`，实现在 `lib/arm64-v8a/libQualcommAdapter.so`，
  由自定义 VM 解释（`vmInterpret` @ `libkotlin.so+0xf31c`）。所以很多逻辑**在 Java 层看不到**。
- **混淆类在默认包**：`A0B0.m3`（许可持有）、`A0B0.cq0`（锁定请求落点）、`A0B0.xy`（进度 Toast）、
  `A0B0.w40`（菜单点击）。**不是** app 包名下。
- **资源名是稳定的，资源 id 会变**：`cbox_lock_nr_pci`、`cbox_lock_nr_bands`、`edit_nr_pci_arfcn`、
  `btn_export`、`tv_reset`、`task_test`、`file_management`。判定一律按名字。
- **锁定语义**：`telephony.registry` 的 `mChannelNumber` 是权威 ARFCN。
  顶栏 `tv_cell` 是**滞后值**，拿它判断会误判（这是本项目踩过的最大的坑之一）。
  NR5G 页的"基本参数 / NR PCI"是实时的。
- **看门狗**：`MonitorActivity$a#handleMessage` → `Process.killProcess`；
  强改 `m3.M0()` 为 true 会在 12–16 秒内被杀——这也是为什么不构造权益状态记录。

---

## 7. 验证状态（不要重复宣称）

### 已验证，有日志/数值证据

| 功能 | 证据 |
|---|---|
| 信令导出 | 文件数 18→20，CSV **2278 行**真实解码内容 |
| 基站工参管理 | 导入后「NR 1 条」，重启保持，`NrBaseDB` 写入 |
| 锁NR频点 / 锁小区 ARFCN 段 | `mChannelNumber` 627264 ↔ 633984 **双向**验证 |
| 信令详情 | 连续 16 次打开，门禁拦截 0 次 |
| 开屏广告拦截 | `ad_suppressed SplashAD#showAd` 8 次 |
| 四个菜单入口 | 逐个 `topResumedActivity` 确认到达目标 Activity |
| 锁网挂锁勾选/取消 | 读回 `checked:false` |
| NR5G / 设备页 | 实时数据 |

### 未验证（**环境不具备**，不是"做了没生效"）

| 项 | 卡在哪 |
|---|---|
| 锁小区 **PCI 段** | ARFCN 段生效、PCI 不变；目标邻区弱 10 dB 且后来列表为空，无法做对照 |
| 锁频段 | 试锁 N78 未换频段，但该位置很可能没有 N78 覆盖，实验不成立 |
| 非开屏广告 | 插屏/激励/横幅从未被触发 |
| 事件页 | 需要一次真实重注册 |

### 明确不可行

- **账户权益页**：无权益账号没有该 UI；直接 `am start AssistActivity` 会 SIGSEGV 循环。
  模块现在拦下来弹 Toast，不要再试图打开它。
- **权益状态伪造**：所有相关组件已禁用/删除，`M0` 强改会被看门狗杀进程。

---

## 8. 踩过的坑（按伤害排序）

1. **Hook 注册顺序**：先注册的 hook 若直接 return 而不 `chain.proceed()`，后面的同名方法 hook 就永远不可见。
   **"日志没出现"≠"方法没被调用"**。
2. **void 方法必须 `return@intercept null`**，否则报
   `Return type mismatch ... expected 'kotlin.Any!', actual 'kotlin.Unit'`。
3. **全局拦 `CompoundButton.setChecked` 会连锁网取消一起拦掉**（实测 291 次误拦）。
   只针对 `cbox_lock_nr_pci` 判定。
4. **锁NR频点曾把 App 打崩**（`FORTIFY: pthread_mutex_lock called on a destroyed mutex`）：
   原因是放行条件用"调用栈里有没有 FragmentLock"判断，范围过宽。改成**纯时间窗口**后稳定。
5. **坐标点击在这个 App 上不可靠**：页签切换、键盘弹出、列表滚动都会让坐标失效。
   用 `resource_id` / `text` 语义定位，别猜坐标。
6. **`tv_cell` 是滞后值**，判定锁定必须读 `mChannelNumber`。
7. **不要用 `input keyevent BACK` 关详情弹窗**，会退出应用（误判成崩溃）。用弹窗内的 `×`。
8. **PowerShell 构建**：MSYS bash 里 `$USERPROFILE` 为空，构建会静默不产出。

---

## 9. 自检与排障

模块每次加载写一份报告：

```bash
adb shell su -c "grep -a compat \$(ls -t /data/adb/lspd/log/modules_*.log | head -1)"
```

正常：

```
event=compat app=1.9.10(109) sdk=36 api=102 framework=LSPosed 2.2.1
event=compat_summary classes=12/12 res=6/6
```

排障顺序：

1. 有没有 `compat_summary`？**没有 = 模块根本没加载**（LSPosed < 2.0 / 作用域没勾）
2. 有没有 `present=false`？有 = App 版本或渠道包不匹配
3. `12/12` 但某功能无效 = 该功能自身的问题，按第 7 节确认是否本来就未验证

---

## 10. 已知边界

- 只对 **1.9.10** 承诺。其它版本即使自检部分命中，未命中的功能就是不生效（但能看见是哪几条）。
- 需要 **LSPosed API 100+（2.0 及以上）**；1.9.x 是 API 93，完全不同的接口体系，不支持。
- 若用户的 APK 被渠道重混淆，类名会变，自检会显示 `present=false`，需要按新版本重做映射。

---

## 11. 发布位置

| 内容 | 位置 |
|---|---|
| 源码副本 | `CellularPro-Unlocker/kotlin-module-1.9.10/` |
| 安装包 | `CellularPro-Unlocker/release/CellularVip-LSPosed-1.0.0-for-1.9.10-arm64-armv7.apk` |
| Release | tag `kotlin-1.0.0-1.9.10`（**标为预发布**，避免抢走主线模块的 `latest`） |

> 主线模块（Java，Play/普通双构建 2.0.16.1）是另一套东西，别混。见仓库根 README。

---

## 12. 接手第一件事

```bash
# 1. 构建并装到设备
# 2. 强制停止 App 后打开
# 3. 确认自检 12/12
# 4. 用「锁NR频点 → 等 30 秒 → 读 mChannelNumber」复现一次已验证路径，确认环境没问题
adb shell dumpsys telephony.registry | grep -o 'mChannelNumber=[0-9-]*'
```

环境确认没问题之后再动功能。**任何"看起来生效了"的结论都必须有数值或 UI 证据**——
这个项目已经因为"只看了一眼顶栏"得出过错误结论，后来被双向验证推翻。
