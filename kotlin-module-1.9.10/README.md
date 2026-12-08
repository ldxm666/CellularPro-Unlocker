# Cellular-Pro 功能门禁适配模块

LSPosed 模块（libxposed API 102），作用于 `make.more.r2d2.cellular_pro`。

**本文件只写有证据支撑的内容。** 每条功能后面标注了验证方式；没验证过的不写"可用"。

---

## 安装

1. 手机需 LSPosed 2.2.1+（仅支持 API 102）。
2. 安装 `app-release.apk`。
3. LSPosed 中启用模块，作用域勾选 `Cellular-Pro`。
4. 强行停止 Cellular-Pro 后重新打开。

无需任何设备侧配置文件，装上即生效。

---

## 适配范围（重要）

模块是针对 **Cellular-Pro 1.9.10（versionCode 109）** 这一版做的。它靠混淆后的名字工作
（`A0B0.m3`、`FragmentLock`、`cbox_lock_nr_pci` 等），换一个版本这些名字就变了。

| 项目 | 要求 |
|---|---|
| App 版本 | 1.9.10 / versionCode 109（其它版本不保证） |
| LSPosed | **2.0 及以上（API 100+）**——已把 `minApiVersion` 从 102 降到 100 |
| ABI | arm64-v8a + armeabi-v7a（32 位设备也能装） |
| Android | 模块 minSdk 23；实际还要求 LSPosed 支持的系统版本 |

> **LSPosed 1.9.x 用的是 API 93，属于上一代接口，本模块无法在其上加载。**
> 若你的管理器显示 LSPosed 1.9.x，请先升级到 2.x，否则会出现"装了但毫无反应"。

### 装上没效果？先看这条日志

模块启动时会写一份自检报告，把每个目标类/资源是否找到逐条列出：

```
adb shell su -c "grep -a compat \$(ls -t /data/adb/lspd/log/modules_*.log | head -1)"
```

正常应看到：

```
event=compat app=1.9.10(109) sdk=36 api=102 framework=LSPosed 2.2.1
event=compat_summary classes=12/12 res=6/6
```

若出现 `event=compat_incomplete classes=x/12` 或某条 `present=false`，
说明你的 App 版本与模块不匹配，那几条对应的功能就是不会生效的。

### 装了没效果的常见原因（按可能性排序）

1. **作用域没勾**：LSPosed 里启用模块后，必须把 `Cellular-Pro` 加入作用域。
2. **没有强制停止**：模块只在进程启动时注入，装完/改完要 `am force-stop` 再打开 App。
3. **App 版本不符**：见上面的自检日志，`present=false` 的就是元凶。
4. **LSPosed 版本太低**：低于 2.2.1 不支持 API 102，模块不会被加载。
5. **渠道包/改包名版本**：模块现在用类指纹（`A0B0.m3` + `FragmentLock`）识别进程，
   包名不同也能认出来，但日志会记一条 `event=compat_package_mismatch`。



## 功能状态

### 已验证有效

| 功能 | 验证方式 |
|---|---|
| **信令导出**（CSV + pcap） | 点击导出 → 日志 `export_invoked args=true,true,true` → 导出目录文件数 16→18 → 新增 `.pcap`/`.CSV`，CSV 2278 行真实解码 RRC 信令 |
| **基站工参管理** | 菜单跳转 → `CsvMgrActivity`；导入 CSV（字段配对）→ 「NR 1 条」；重启后仍为 1 条；`NrBaseDB` 写入时间与导入时刻一致 |
| **锁NR频点（ARFCN）** | 锁定到 633984 后 `mChannelNumber` 从 627264 变为 633984；点「清除锁定」后 40 秒内回到 627264 —— 一进一出双向验证，证明指令确实作用在 modem 层 |
| **锁小区（ARFCN 段）** | 同上；重启后 `cbox_lock_nr_pci` 仍为勾选，App 记录了该锁定 |
| **NR5G 页 / 设备页** | 基本参数、邻区列表、服务小区测量、设备信息均实时刷新且数值合理 |
| **信令详情** | 冻结列表后点行弹出详情窗（真实解码内容：Pkt Version / RRC Release / NR Cell Global ID / PCI / Frequency / ue-Identity）。连续打开 **16 次**，日志 `showDetailed(N)` 每次都有记录，**门禁拦截 0 次**，进程存活 |
| **锁网频段** | 用户自述可用；频段挂锁可正常勾选/取消（取消功能本轮修复并验证） |
| **权益菜单入口（4 项逐个验证）** | 工参管理→`CsvMgrActivity`、LOG回放→`FileSelectActivity`、业务测试→`TestPlanActivity`、文件管理→`FileManageActivity`，均以 `topResumedActivity` 实测确认 |
| **广告抑制** | 广告加载/展示被拦截（`show/loadAD` 直接返回） |

### 部分可用 / 有限制

| 功能 | 状态 |
|---|---|
| **锁小区（PCI 段）** | ARFCN 段生效，PCI 段不变。目标邻区实测比服务小区弱约 10 dB（-99.6 vs -89.6）、SINR 测不出，modem 拒绝驻留属正常行为。**未最终区分是实现未生效还是信号质量问题** |
| **事件页** | 需要发生重注册/RACH 才有记录；锁定后网络稳定时为空，属正常 |
| **信令详情（配额）** | 已验证连续 16 次打开无任何限制。若后续版本改动配额逻辑需重测 |
| **账户权益页** | 该页面对无权益账号不加载界面；主动拉起会让进程崩溃。模块选择**拦截**并提示，而不是让你点进去卡死 |

### 明确不可用

| 功能 | 原因 |
|---|---|
| **锁小区（按 PCI）** | ARFCN 段可用，PCI 段开关后驻留 PCI 不变。已确认不是"命令没发出去"——同一路径下 ARFCN 会真实改变并在清除后回退。目标邻区弱 10 dB 是当前最可能的解释；需换一个更强的邻区或具备完整权益的账号对比才能定性 |
| **权益状态** | 本模块**不构造权益状态**。所有"构造权益状态"的组件（MemberForcer / MemberFlags / PrefsSweeper / MEMBER_RECORD / PATCH）均已停用或删除——它们要么无效，要么会触发反篡改自检导致进程自杀 |

---

## 本轮修掉的问题

1. **锁网无法取消勾选**：`LockFormKeep` 曾全局拦截 `CompoundButton.setChecked`，把锁网挂锁的取消也拦掉了（日志 291 次 `lockkeep_check_blocked`）。已收窄到锁小区那一个复选框。
2. **锁NR频点导致崩溃**：权益判定放行条件曾写成"调用栈含 FragmentLock"，导致锁频点也被误放行，App `FORTIFY: pthread_mutex_lock called on a destroyed mutex` 硬崩。改为只认锁小区入口打开的时间窗。
3. **`UiUnlock` 无限递归**：在 `setVisibility` 拦截器里再设 visibility 会重入自身，直到 StackOverflow 被 `catch(Throwable)` 吞掉，导致隐藏 VIP 标记不可靠。已加重入保护。
4. **清理装配**：移除了 10 个只记日志的探针（LockTrace / LockPathProbe / LicenceProbe / CellLockRequestProbe / WatchdogProbe / AssistProbe / LayoutProbe / LockClickProbe / GateTrace / ActivityTrace）和 3 个无效组件（QuotaReset / PrefsSweeper / MemberRecord）。它们不产生功能，只增加崩溃面。

---

## 已知限制

- **锁小区**：见上，Java 层无解。要突破需在 native 层 hook `libkotlin.so` 的 VM 解释器（`+0xf31c`），风险与工作量显著更高。
- **该设备是否支持 PCI 锁**：未确认。若具备完整权益的账号同样锁不住，则属功能/硬件限制，与本模块无关。
- 混淆类位于默认包（`A0B0.m3`、`A0B0.cq0`），换版本后方法名与资源 id 可能变化；`LockFormKeep` 中硬编码了 `cbox_lock_nr_pci` 的资源 id。
