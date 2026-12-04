# 锁小区排查记录（持续更新）

## 现状

| 项目 | 状态 |
|---|---|
| 锁网取消勾选 | ✅ 已修复并验证 |
| 锁网频段锁定 | ✅ 可用（用户确认） |
| 锁小区 | ❌ 仍未生效 |

## 已确证的链路事实

点「锁NR5G小区」挂锁时：

```
lock_step cbox_lock_nr_pci()
lic_call  M0 -> false          ← 会员判定，反复调用
paywall_suppressed caller=FragmentLock
<结束：没有 doActionPrepare / doAction，没有下发 modem 命令>
```

结论：`A0B0.m3.M0()` 是这条路径的判定位，且在 `cbox_lock_nr_pci()` **内部**就 return 了，
所以"只拦弹窗"（paywall_suppressed）没用——这和用户观察到的现象完全一致。
锁网走的是另一个入口、不问 M0，所以锁网正常。

## 已试过的两条路（都不够）

### 1. 跳过入口、直接调 doAction
```
celllock_bypass → celllock_applied → doActionPrepare() → doAction()
```
链路跑到了，但 `doAction` **没有下发任何指令**（`checkLockNrPci` 从未触发，PCI 不变）。
原因：`doAction` 需要的字段是在会员判定**之后**才准备的，跳过入口就丢了。

### 2. 只在 FragmentLock 调用栈里让 M0 返回 true
```
event=celllock_allow  ×3
```
会员判定已放行，但 **`doAction` 依然没有执行**，PCI 仍是 190。

说明 M0 是必要条件但不是充分条件——放行后链路上还有别的地方中断了。

## 下一步（明确的两个疑点）

1. **`FragmentLock#showAD` 有没有被调用？**
   `AdGateBypass` 的日志显示它挂的是 `FragmentLock#showAD -> doAction`，
   即正常流程应该是 `cbox → showAD → doAction`。如果 showAD 没被调用，
   说明中断点在 showAD 之前；如果调用了但没进 doAction，说明是我们的 hook 没生效。
2. `checkLockNrPci` 的真实签名可能不是 2 个参数，导致 `LockTrace` 挂空、
   日志里看不到它——需要按名称枚举所有重载再确认。

## 环境备注
- 构建必须用 pwsh 调用 gradle；MSYS bash 里 `$USERPROFILE` 展开为空，会静默构建失败。
- 日志已轮换到 `modules_2026-12-04T18:57:39.888883.log`，grep 时注意取最新文件。
