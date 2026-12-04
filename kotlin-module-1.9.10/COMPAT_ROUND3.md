# 通用适配性排查 · 第 3、4 轮

## 第 4 轮：两个安装层面的死角

### 1. APK 只带 arm64-v8a，32 位设备直接装不上

APK 里原本只有 `lib/arm64-v8a/libcellularvip_native.so`。
Android 对只含单一 ABI 原生库的包，在 **armeabi-v7a / x86 设备上会拒绝安装**
（`INSTALL_FAILED_NO_MATCHING_ABIS`）。

而这个 `.so` 在交付配置里**根本不会被加载**（`PATCH=false`，NativePatcher 从不执行）。
也就是说：一个永远不运行的组件，把一大批设备挡在了安装这一步之外。

改为同时构建两个 ABI：

```
lib/arm64-v8a/libcellularvip_native.so    332,168
lib/armeabi-v7a/libcellularvip_native.so  202,588
```

APK 从 1,025,487 增至 1,240,153 字节，换来 32 位设备可安装。

### 2. 确认模块描述符真的打进包里

`META-INF/xposed/module.prop` 与 `java_init.list` 若没进 APK，LSPosed 根本不会把它当模块，
用户看到的就是"装了完全没有反应"。实测包内确实存在，且内容是降门槛后的版本：

```
minApiVersion=100
targetApiVersion=102
exceptionMode=protective
autoHotReload=false
```

### 本机复测

```
event=compat_summary classes=12/12 res=6/6
```

安装成功、40 秒 pid 稳定（2163 / 28945），无回归。

---

用户补充关键信息：**反馈者用的就是同一个应用（1.9.10）**。

这排除了"版本不符"，把矛头指向**框架侧**。

## 一、最可能的真凶：minApiVersion=102

模块清单 `META-INF/xposed/module.prop` 原来是：

```
minApiVersion=102
targetApiVersion=102
```

含义：**LSPosed 框架 API 必须 ≥ 102**（对应 LSPosed 2.2.1+）。
低于这个版本的框架会**直接拒绝加载模块**——不是报错弹窗，而是模块装上去、管理器里也许能看到，
但对目标应用完全不生效。这与"同一个应用，装上还是用不了"完全吻合。

而 LSPosed 1.9.x 用的是 **API 93**（上一代 `XposedBridge` 体系），2.0/2.1 用 API 100/101。
也就是说：**大量现存用户根本达不到 102**。

## 二、本轮改动

### 1. 把 API 门槛从 102 降到 100

```diff
-minApiVersion=102
+minApiVersion=100
 targetApiVersion=102
```

模块用到的 `XposedModule`、`PackageReadyParam`、`hook/Chain/ExceptionMode` 都属于 API 100 的范围，
`targetApiVersion` 仍保持 102，在有新框架的机器上行为不变。

### 2. 框架信息读取做防御

`getApiVersion()` / `getFrameworkName()` / `getFrameworkVersion()` 在更老的框架上可能不存在，
原来直接拼进日志字符串，一旦缺失会抛 `NoSuchMethodError` 并中断模块加载——那会变成"装上就崩"。
现在全部包在 try/catch 里，拿不到就记 `?`。

### 3. 验证诊断链路真的会响

用临时开关人为制造一个缺失目标（`A0B0.does_not_exist`），确认诊断不是摆设：

```
event=compat_summary   classes=12/13 res=6/6
event=compat_incomplete classes=12/13 res=6/6 app=1.9.10(109) — this build was made for
1.9.10; targets above with present=false are the ones that will not work on this app version
```

W 级日志确认触发。开关随后已关闭，交付包内 `FORCE_COMPAT_MISMATCH=false`。

## 三、交付包实测（本机 LSPosed 2.2.1 / API 102）

```
event=module_loaded process=make.more.r2d2.cellular_pro api=102 framework=LSPosed 2.2.1
event=compat_summary classes=12/12 res=6/6
```

降低门槛后模块照常加载，12/12 全部命中，没有回归。

## 四、给用户的判定流程

1. 打开 LSPosed 管理器，看**框架版本**：
   - 1.9.x → **API 93，本模块不可能生效**，必须升级 LSPosed 到 2.x。
   - 2.0/2.1/2.2.1 → 用下面的新版模块，应该能加载。
2. 确认作用域勾选了 `Cellular-Pro`。
3. 装完/改完**强制停止** App 再打开（模块只在进程启动时注入）。
4. 看日志有没有 `event=compat_summary`：
   - 完全没有 → 模块根本没被加载（框架版本或作用域问题）
   - 有但 `present=false` → 目标不匹配（这次已不是这种情况）
   - 有且 12/12 → 模块已生效，具体功能问题另查

## 五、边界

- API 93（LSPosed 1.9.x）**无法支持**：那是完全不同的接口体系，不是降个版本号能解决的。
- 若用户升级到 LSPosed 2.x 后仍无 `compat_summary`，那问题在安装/作用域，需要他提供管理器截图。
