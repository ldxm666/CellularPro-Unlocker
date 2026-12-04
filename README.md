<div align="center">

# CellularPro Unlocker

**装一个模块，把 CellularPro 里被会员挡住的地方打开。**

不改 APK，不重签名，不用手动敲命令，不绑定机型。

[![Release](https://img.shields.io/badge/release-v3.2-2ea043?style=flat-square)](https://github.com/ldxm666/CellularPro-Unlocker/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)]()
[![LSPosed](https://img.shields.io/badge/LSPosed-API%20102-fc8d62?style=flat-square)]()
[![Version](https://img.shields.io/badge/target-2.0.16.1-8b949e?style=flat-square)]()

</div>

---

> **另有一个面向 1.9.10 的独立模块**（源码 + 安装包），见 [`kotlin-module-1.9.10/`](kotlin-module-1.9.10/)。
> 它与本页主线模块目标版本不同，详见下方「[另一个模块：面向 1.9.10](#另一个模块面向-1910-的独立实现)」。

## v3.2 更新了什么（装了没反应？装的是普通版的话，这版才是解药）

v3.1 把目标包名写死成 **Play 版** `make.more.r2d2.play.cellular_pro`，`scope.list` 里也只有它。

用**普通版** `make.more.r2d2.cellular_pro` 的用户，模块**根本不会加载**：不报错、不提示、不生效，
看起来就跟没装一样。v3.2 起两个构建都支持：

- 包名判断改为集合，`play` 与非 `play` 都接受
- 外部目录 / 落盘文件路径跟随当前进程包名
- `scope.list` 补上普通版

顺手补了仓库里缺失的构建依赖（`Nat.java`、`jni/libcpmem.so`、`native/libcpuhook.so`）——
在这之前，仓库里的源码**编译不过**。

---
## v3.1 更新了什么（性能修复，建议所有 v3.0 用户升级）

v3.0 里带了一套**诊断用的重钩子**，是我为了查锁网问题加的，忘了在发布前拆掉。它会拖死主线程：

- 在 `FragmentLock` 和 `ge` 上挂了 169 个方法钩子，每次调用都要**走一遍调用栈**
- 锁页一交互就开 12 秒窗口，期间 `onAutoRefresh()`、`ge.cs()` 这种每秒几十次的轮询全部走栈 + 拼串 + 写盘
- `View.setEnabled` 钩子每次调用都要查资源名

表现就是：**锁页待一会儿，RSRP / SINR 不刷新了，整个界面卡住。**

v3.1 把这些全部拆掉：

- 移除 169 个追踪钩子
- 移除 `View.setEnabled` 钩子（真正起作用的是 `onAttachedToWindow`，保留）
- 会员放行从「每次拍栈」改成**一个布尔标记**，只在模块调用锁网方法期间置位
- 移除 logcat 镜像写入

功能一个没少，主线程负载砍掉一大截。

---
## v3.0 更新了什么

这一版是**推倒重来**的一版。v2.0 只是绕开了两个入口，v3.0 把会员门整个拆了。

### 1. 锁网页面全部控件解锁

之前锁网页那些复选框、输入框全是灰的，点不动——因为它们在布局里就写死了 `enabled="false"`，不是运行时禁用的。这一版在控件挂上窗口的那一刻就把它改回可点、可编辑：

- 锁 PCI / 锁 EARFCN
- 锁 NR 小区 / 锁 NR 频点 / 锁 NR 频段
- 锁 LTE 频段 / WCDMA 频段 / GSM 频段
- 锁 NSA、全选、`+/-`、小区列表

### 2. 点锁网不再弹会员框

锁网按钮的点击被一层转发器接管，点下去会先去查会员，不通过就弹窗。这一版直接跳过转发器、调用它背后真正的方法，会员框不再出现。

### 3. 会员判定只在需要的地方放行

v2.0 之所以闪退，是因为全局硬改会员判定，App 的自检会直接把进程杀掉。这一版改成**按调用栈局部放行**：只有当调用来自锁网页那几个方法时，才把判定改成「已授权」，其他任何地方一律返回原值。

结果：该放行的地方放行了，自检看到的还是真实值，进程不再退出。

### 4. 信令导出修好了

v2.0 的导出靠反射爬列表，某些机型 / 某些页面状态下爬不到行，就会提示「没有可导出的信令」。这一版加了一条兜底：从 `TextView` 的文本更新里直接攒行，两条路任一条拿到数据就能导出。

### 5. 彻底设备无关

模块里**没有任何硬编码地址、偏移、机型判断**。全部走 Java 层方法查找 + 资源 ID 名匹配，换一台机器、换一个系统版本，装上去就生效。

> **一句实话**：锁网控件解锁了、会员框也不弹了，但**锁命令是否真的下发到基带，取决于 App 自己的原生层**。实测在这台机器上 App 只发出查询、不发写锁命令，服务小区不会变。这一层在 App 的 VMP 虚拟机里，模块不碰、也碰不到。详见下面「关于锁网」。

---

## 一分钟上手

**前提**：手机已 root，装了 **LSPosed**（API 102，LSPosed 1.9.x 以上），并且已经装了 **CellularPro 2.0.16.1**（包名 `make.more.r2d2.play.cellular_pro`）。

1. 下载 [`CellularPro_df_LSP_v3.1.apk`](https://github.com/ldxm666/CellularPro-Unlocker/releases/latest/download/CellularPro_df_LSP_v3.1.apk)
2. 安装，打开 **LSPosed** → 模块 → 启用 **CellularPro Unlocker**
3. 作用域只勾 **CellularPro**
4. 强行停止 CellularPro，再重新打开

打开 App 后模块就在工作了，不需要额外设置。

---

## 怎么用

### 锁网

1. 切到 **锁网** 页
2. 勾上要锁的项（PCI / 频段 / NR 小区…），填好数值
3. 不会再弹会员框，直接进 App 原本的流程

> 控件能点、流程能走，但**能不能锁上是另一回事**，见下节。

### 导出信令

1. 切到 **信令** 页，停几秒让列表出数据
2. 点右上角 **导出** 图标
3. 文件生成在：

```
Android/data/make.more.r2d2.play.cellular_pro/files/CellularPro/export/signaling_<时间戳>.csv
```

4. UTF-8 带 BOM，Excel / WPS 直接双击打开，三列：**时间 / 制式 / 消息**

导出后会提示导出了多少条，以及文件的完整路径。

### 测试计划

点顶部 **任务** 图标，直接进入测试计划页面，可以自己配任务、设次数。

---

## 关于锁网（请务必看这一段）

模块解锁的是**界面和入口**，不是**基带能力**。

把锁网命令真正写进基带的那段代码，在 App 的原生库里（整个 APK 是 VMP 保护的，11,000 多个方法都在虚拟机里跑）。模块在 Java 层，够不到那里。

实测现象：

- 点锁网 → 会员框不再出现 → App 内部的锁流程走完
- App 向它的 root 守护进程只发出**查询**（查询支持的频段、查询已锁项），**从不发出写锁命令**
- 服务小区 PCI 不变

也就是说：**这一版把门打开了，但门后面有没有路，取决于 App 自己。** 如果你那边锁得上，说明你的 App 版本 / 机型走了另一条路径；锁不上不是模块没生效。

---

## 关于会员

模块不写任何会员字段，不改会员状态，不碰服务器配置。它只在**锁网页那几个方法的调用栈里**临时把判定改成「已授权」，方法一返回就恢复原样。

所以会员状态页该显示什么还显示什么，不会掉，也不会被封。

---

## 常见问题

**装完没反应？**
检查 LSPosed 里模块是否启用、作用域是否勾了 CellularPro，然后强行停止 App 再打开。

**锁网控件还是灰的？**
先切到锁网页再切回来，让页面重建一次；控件是在挂载时解锁的。

**导出点了没文件？**
先在「信令」页停几秒再点。文件在 `Android/data/make.more.r2d2.play.cellular_pro/files/CellularPro/export/`。

**会闪退吗？**
v3.0 的放行是局部的，不会触发 App 的自检。如果遇到闪退，把 LSPosed 日志里带 `CProUnlock` 的行贴出来。

**升级 App 后失效？**
模块绑定的是 2.0.16.1，App 大版本更新后可能需要适配。

---

## 卸载

LSPosed 里停用模块 → 卸载 APK → 强行停止 CellularPro。没有残留文件，也不改 App 本身。

---

## 另一个模块：面向 1.9.10 的独立实现

除本页主线模块外，仓库还附了一套**独立编写**的 Kotlin 模块，只针对 **Cellular-Pro 1.9.10（versionCode 109）**：

| 内容 | 位置 |
|---|---|
| 源码 | [`kotlin-module-1.9.10/`](kotlin-module-1.9.10/) |
| 安装包 | [`release/CellularVip-LSPosed-1.0.0-for-1.9.10-arm64-armv7.apk`](release/CellularVip-LSPosed-1.0.0-for-1.9.10-arm64-armv7.apk) |

> ⚠️ **两者目标版本不同，不要混装。** 主线模块面向 2.0.16.1；这套只对 1.9.10 有效。

它的定位不是"更强"，而是**可诊断**：启动时把每个目标类/资源是否命中逐条写进日志，失配时额外弹一次 Toast。
这样"装了没效果"能立刻分清是框架问题、作用域问题，还是版本不匹配。

```
event=compat app=1.9.10(109) sdk=36 api=102 framework=LSPosed 2.2.1
event=compat_summary classes=12/12 res=6/6
```

功能范围、逐项验证证据与已知限制，见 [`kotlin-module-1.9.10/README.md`](kotlin-module-1.9.10/README.md)。

## 兼容性

| 项目 | 说明 |
|---|---|
| App 版本 | CellularPro 2.0.16.1 |
| 包名 | `make.more.r2d2.play.cellular_pro` |
| 系统 | Android 8.0 及以上 |
| 框架 | LSPosed（libxposed API 102） |
| 架构 | arm64-v8a / arm64 通用（模块本身不含设备相关代码） |

---

## 历史版本

- **v1.0**：KernelSU 打 so 补丁的方案。会让 App 起不来（原生自检），**已废弃，不要再用**。
- **v2.0**：改为纯 LSPosed 模块，绕开导出和测试计划两个入口，稳定可用。
- **v3.0**：锁网页控件全解锁、会员框拆掉、局部放行不闪退、导出加兜底、彻底设备无关。