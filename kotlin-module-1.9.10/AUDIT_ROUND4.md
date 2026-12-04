# 第 4 轮：又一个自造 bug + 一项功能确认为真

## 一、修掉的自造 bug（严重）

上一版把 `C0()/Y0()` 的放行条件写成「调用栈里出现 FragmentLock 就放行」。
但 **锁NR频点也在这个 Fragment 里**，于是它的判定同样被误放行，App 走进异常分支后硬崩：

```
FORTIFY: pthread_mutex_lock called on a destroyed mutex (0x756800eaf8)
```

进程直接 abort，不是看门狗杀的那种。

修复：放行条件改为**只认锁小区挂锁自己打开的时间窗**（`System.currentTimeMillis() < allowUntil`），
删掉 `|| fromLock()` 这个栈判断。

验证：同样的「锁NR频点」操作，修复后进程存活（pid 21289/28658），不再崩溃。

## 二、确认为真的功能：信令导出

这是本轮唯一一个拿完整证据链验过的功能（**不是看日志 ready 行**）：

| 证据 | 内容 |
|---|---|
| 点击事件 | `event=export_click id=2131296376` |
| 真正调用 | `event=export_invoked args=true,true,true` |
| 文件变化 | 导出目录文件数 **16 → 18** |
| 新文件 | `2026-12-04_20_31_01_signal_ms1.pcap` 与同名 `.CSV` |
| 内容 | CSV 共 **2278 行**，表头 `"TIME","TYPE","SIGNAL","DETAILED"`，正文是真实解码的 RRC 信令 |

第 1 轮审计把 `ExportRedirect` 标为"存疑（可能恒不触发）"，**现在可以摘掉这个问号：它确实工作。**

## 三、锁小区：判别实验没能给出结论

用「锁NR频点」（纯 ARFCN、不同 handler）做判别：
点击后进程不死，但 `mChannelNumber` 仍然是 **627264**，没有变成我设的 633984。

### 基线实验（关掉 AdGateBypass 后）

把 `SelfTest.AD_GATE` 置 false（即不让模块替代 `showAD → doAction`），
用**原版流程**点「锁NR频点」填 633984：

- 进程存活（pid 26732），不崩
- 字段保留 633984
- `mChannelNumber` 仍然是 **627264**

并且**重启 App 后该挂锁是未选中状态**，字段也回到空——
说明 App 自己都没有把这次锁定"登记"下来。

这排除了"我的 AdGateBypass 替错了后续步骤"这个可能：
模块不介入时，锁定同样不生效。

含义收敛为一种：**这台设备上，这个 App 的锁定指令没有到达电台**（或根本没发出）。
要么是功能需要额外前提（测试会话 / vendor 服务 / 会员态下的另一条通路），
要么是这台机器的 modem 不支持。


## 四、下一步

1. 等静态分析子 agent 给出 `doAction` 是否把工作投递到别的线程 / 是否需要全局锁状态标志。
2. 若确认需要"测试进行中"这类前提，就先启动一次测试再锁。
3. 若静态分析确认 Java 层无解，则转 native：hook stub `0xffcd4`(C0) / `0xffd50`(Y0)，
   或在 `vmInterpret`（libkotlin.so+0xf31c）里按 idx `0xd3f`/`0xd41` 过滤。

## 五、当前可交付性判断

- 信令导出：**已验证为真**
- 工参管理（导入→落库→重启保留）：**已验证为真**
- 锁网频段：用户自述可用，我未独立复验
- 锁小区：**未生效**
- 其余 A 类（AdBlocker / AdGateBypass / SignalDetailGate）：仅"链路执行到"级证据，未做端到端验证

**结论：还不能交付为"所有功能已验证有效"。**
