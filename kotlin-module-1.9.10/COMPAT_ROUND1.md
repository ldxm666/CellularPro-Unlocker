# 通用适配性排查

## 第 2 轮补充

### 4. 菜单路由改为「id 优先、文案兜底」

原来四个菜单入口全靠**中文文案**匹配（`"工参管理"`、`"业务测试"` …）。
用户把 App 语言切成英文、或官方改文案，这些匹配就全部落空 —— 又一个"装了没效果"。

实测发现其中两行本来就有稳定 id：
- `task_test` → `TestPlanActivity`
- `file_management` → `FileManageActivity`

现已改为**先按资源 id 匹配**，命中就直接跳转，文案只作为没有 id 的行（工参管理、LOG回放）的兜底。

验证日志：

```
event=menu_redirect via=id -> make.more.r2d2.cellular_pro.test.activity.TestPlanActivity
```

`topResumedActivity` 同步切到 `TestPlanActivity`，确认命中。

### 5. 失配时给用户一条可见提示

之前失配只有日志，用户不看日志就等于没提示。现在自检发现缺目标时，
额外弹一次 Toast：

```
CellularVip: 目标不匹配 (9/12 类, 5/6 资源)，功能可能无效；详见 LSPosed 日志
```

只在失配时弹，正常情况不打扰。本机实测 `compat_incomplete=0`，确认无误报。

---

用户反馈："装上模块还是用不了。"

## 一、环境基线（本机实测）

| 项目 | 值 |
|---|---|
| App versionName | 1.9.10 |
| App versionCode | 109 |
| minSdk / targetSdk（App） | 23 / 30 |
| 模块 minSdk / targetSdk | 23 / 35 |
| LSPosed | 2.2.1，API 102 |
| 系统 SDK | 36 |
| ABI | arm64-v8a |

模块自身 minSdk 23，低于绝大多数用户的系统版本，**安装层面不会挡人**。

## 二、"装上没效果"的根因分析

模块完全依赖**混淆后的名字**（`A0B0.m3`、`FragmentLock`、`cbox_lock_nr_pci` …）。
这些名字属于 1.9.10 这一个构建；换版本/换渠道包后名字就变了，而模块里
**没有任何版本校验**，所以不会报错，只会静默什么都不做 —— 这正是用户描述的现象。

按"最可能先失效"排序：

1. **包名必须完全相等才激活** —— 渠道包改了包名时，整模块直接 `return`，一条日志都没有。
2. **`A0B0.m3`（许可持有类）** —— 锁小区依赖它的 `x0/C0/Y0` 三个短名。
3. **`cbox_lock_nr_pci` / `showWarningDialog` / `doAction`** —— 锁小区入口链路。
4. **`showAD` / `doAction`（AdGateBypass）** —— 失效后锁网从"直达"退回"看广告"。
5. **`UiUnlock` 的资源名前缀表** —— 最安静的失效点，连日志都没有。

统计：硬编码整数资源 id 仅 2 处（且都已改成"按资源名优先、整数兜底"），
其余约 50 处全部是按名字查找。

## 三、本轮做的三项改造

### 1. 进程身份不再只看包名

原来：`if (pkg != TARGET_PACKAGE) return` —— 渠道包直接不干活，且无任何提示。

现在：包名不等时，用**类指纹**判断（`A0B0.m3` + `FragmentLock` 同时存在即认定为目标），
并记一条 `event=compat_package_mismatch expected=… actual=…`。

### 2. 唯一那处硬编码资源 id 改成按名判定

`LockFormKeep` 原来用 `self.id == 2131296425` 认锁小区复选框。
数字 id 在重签名/重打包后会变，改成先比资源名 `cbox_lock_nr_pci`，整数只作兜底。

### 3. 新增启动自检报告（Compat）

每次加载写一份清单，逐条列出目标类/资源是否找到：

```
event=compat app=1.9.10(109) sdk=36 api=102 framework=LSPosed 2.2.1
event=compat_class present=true  name=A0B0.m3 role="licence holder (cell-lock predicates)"
event=compat_res   present=true  name=cbox_lock_nr_pci id=2131296425 role="cell-lock padlock"
event=compat_summary classes=12/12 res=6/6
```

任一目标缺失时额外打 W 级日志：

```
event=compat_incomplete classes=9/12 res=5/6 app=1.9.11(110) — this build was made for
1.9.10; targets above with present=false are the ones that will not work on this app version
```

这样"装了没效果"就从"完全没线索"变成"日志里直接指出哪几条目标没找到"。

## 四、实测验证（本机）

```
event=compat app=1.9.10(109) sdk=36 api=102 framework=LSPosed 2.2.1
event=compat_summary classes=12/12 res=6/6
```

12 个类、6 个资源全部命中，说明改造没有破坏现有适配。

## 五、对用户的排查指引（已写入 README）

1. 作用域是否勾选 `Cellular-Pro`
2. 是否在装完后强制停止过 App
3. 自检日志里是否有 `present=false`
4. LSPosed 是否 ≥ 2.2.1（低于此不支持 API 102）
5. 是否渠道包/改包名版本（看 `compat_package_mismatch`）

## 六、仍然存在的边界

- 模块只对 **1.9.10** 承诺可用；其它版本即使装上、即使自检显示部分命中，
  未命中的功能就是不生效——现在至少能在日志里看见是哪几条。
- LSPosed API 102 是硬要求，低于 2.2.1 的框架不会加载本模块。
- 仅 arm64-v8a。
