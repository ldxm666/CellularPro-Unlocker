# 第 5 轮：锁小区在 Java 层的可能性已经被排除

## 一、静态分析结论（子 agent，反汇编 VM 字节码）

对 `doAction` 的 3192 字节 blob（RVA 0x32a086）做了解析：

- 158 条调用指令（157× `0xae` + 1× `0xf2`），**0 条字段指令**。
- **没有任何调用落在 `A0B0.m3` 区间** → "后台线程二次判定会员"这个假设**不成立**。
  `doAction` 内部没有残余会员判定，也不读任何锁状态/测试标志字段。
- **没有 Handler/Thread/Runnable/Looper/Executor**；异地执行走协程
  （`z3.b(Continuation)`、`xn.run()`、`j7.s(...)`）——`doAction` 自己就是续体被恢复执行的方法体。
- 最像"下发锁定"的调用是 **`A0B0.cq0.S(Integer[], boolean)`（31 次）**；
  `xy.o(I)` / `xy.n(I)` 与「指令正在处理中」Toast 语义吻合。
- 真正的 RIL 写入在 `zs.d` / `gw.*` 之后的链路里，未确证具体位置。

**结论：Java 层无门可守。** 继续在 FragmentLock 上加 hook 不会改变结果。

## 二、动态验证：确实拦不住

我加了一个探针去观察 `A0B0.cq0.S` 的实参，想区分"值根本没传进来"还是"传进去被 vendor 丢"。

结果：
- 类名踩了两次坑（`make.more...A0B0$cq0` → `make.more...A0B0.cq0` → 正确是默认包下的 **`A0B0.cq0`**），
  第三次才挂上（`event=cellreq_ready`，无 missing）。
- 触发锁小区后，`cbox_lock_nr_pci → showWarningDialog → doAction` 全部执行，
  **但 `cq0.S` 一次都没有在 Java 层被观察到**。

结合本项目早前已确认的机制（DEX2C 的方法经函数指针直接分派，Java hook 对 native 之间的调用无效），
这说明 `cq0.S` 是 VM 内部直接调用的，Java 探针看不到它。
**在 Java 层继续加探针没有意义。**

## 三、本轮真正修好的东西

**一个会崩 App 的自造 bug。** 上一版把 `C0()/Y0()` 的放行条件写成「调用栈含 FragmentLock」，
但锁NR频点也在这个 Fragment 里，导致它的判定被误放行，App 直接 abort：

```
FORTIFY: pthread_mutex_lock called on a destroyed mutex
```

改为只认锁小区挂锁自己打开的时间窗后，同样操作进程存活、不再崩。

## 四、本轮真正验证过的功能

**信令导出**（完整证据链，不是只看 ready 行）：
`export_click id=2131296376` → `export_invoked args=true,true,true` →
导出目录文件数 16→18 → 新增 `.pcap` + `.CSV` → CSV **2278 行**真实解码信令。

此前审计把它标为"可能恒不触发"，现已排除该疑虑。

## 五、锁小区的最终判断

| 层面 | 状态 |
|---|---|
| 会员门禁 | 已绕过（x0/C0/Y0 在窗口内放行，有日志） |
| doAction 内部 | 无残余门禁（静态分析确认） |
| 命令下发 | 未观察到到达 RIL/vendor；`mChannelNumber` 始终不变 |
| Java 层可做的 | **已到极限** |

要再往前走，只有两条路：
1. 在模块自带 so 里对 `libkotlin.so` 的 `vmInterpret`（+0xf31c）做 PLT/inline hook，
   在 VM 解释层过滤 `cq0.S` 的实参；
2. 换一台机器或让真会员账号验证——如果会员账号同样锁不住，那这功能在这台设备上本来就不成立。

## 六、交付可交付性

- 信令导出：**已验证为真**
- 工参管理（导入→落库→重启保留）：**已验证为真**
- 锁网取消勾选：**已修复并验证**
- 锁小区：**未生效，且已证明 Java 层无法解决**
- AdBlocker / SignalDetailGate：仅链路级证据，未做端到端验证
