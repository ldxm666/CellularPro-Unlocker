# 第 2 轮：锁小区链路已打通，但电台不接受

## 一、这轮修掉的真实 bug

1. **`showWarningDialog` 的 hook 挂错了类**——用的是许可持有者 `A0B0.m3` 去查 `showWarningDialog`，
   日志一直是 `celllock_dialog_missing`。改成查 `FragmentLock` 后 hook 装上了。
2. **编译错误**：`lockCls` 声明在使用点之后，构建静默失败过一次（只看到 Success 是安装旧包）。
3. **Y0/C0 的放行判据太窄**：原来只在调用栈里出现 `FragmentLock` 时返回 true。
   实际 app 会把命令交给工作线程，那个线程栈里没有 FragmentLock → 判据又变 false → 命令被丢弃。
   改为「锁小区入口打开一个 5 秒许可窗口」，窗口内任何线程都放行。

## 二、当前完整链路（有日志）

```
celllock_window_open       ← 点挂锁，开窗
lock_step cbox_lock_nr_pci()
  lic_call x0/Y0 = false → celllock_allow（已放行）
lock_step showWarningDialog()
lock_step doAction()
```

界面出现 App 自己的提示：**「指令正在处理中，请稍后」**。

## 三、仍然失败的判据

- `dumpsys telephony.registry` 的 `mChannelNumber` 始终是 **627264**，
  而我设定的是 **633984**；等待 18 秒后仍未变化。
- 顶栏始终 `N78 / 627264 / 190`。

**结论：命令发出去了，电台没有接受。** 不能视为功能可用。

## 四、已经排除的原因

| 假设 | 排除依据 |
|---|---|
| 会员门禁挡住 | x0/C0/Y0 已放行，链路走到 doAction |
| 输入框没值 | 读回 `edit_nr_pci_arfcn` 文本确认为 `633984` |
| 弹窗阻塞 | 弹窗不再阻塞，doAction 紧随其后执行 |
| 后台线程栈丢失 | 已改为 5 秒时间窗，窗口内全线程放行（`celllock_window_open` 有日志） |
| 缺 doActionPrepare | 强制调用 prep+action 后仍无效果（`celllock_steps prep=true act=true`） |

## 五、下一步候选（按可疑度排序）

1. **`doAction` 是 3192 字节的原生 VM 代码**（静态分析：RVA 0x7c9a4 / blob 0x32a086），
   Java 层能做的已经做完了。再往下必须进 native：hook stub `0xffcd4`(C0) / `0xffd50`(Y0)，
   或在 `vmInterpret`（libkotlin.so+0xf31c）里按 idx `0xd3f`/`0xd41` 过滤。
2. **命令是否真的到达 modem**：抓 `logcat` 里 RIL/QMI 相关行，看有没有 SET_* 请求与失败码。
   如果驱动直接拒绝（比如该 PCI 不属于当前小区/运营商不允许），那就不是破解问题。
3. **换一个可验证的目标值**：先试锁定当前已驻留的小区（ARFCN 627264 / PCI 190），
   如果锁"自己"也不生效，说明整条下发通路根本没通；如果生效，说明是目标值不被接受。

第 3 条成本最低、判别力最强，应优先做。

## 六、审计遗留（来自第 1 轮）

真正生效的组件只有 `CellLockApply`、`LockFormKeep`、`SignalDetailGate`、`AdGateBypass`、
`AdBlocker`、`ExportRedirect`(存疑)。`QuotaReset`/`UiUnlock`/`PrefsSweeper` 等属无效或半失效，
交付前必须修或明确标注。
