package com.abusegpt.cellularpro.unlock

/**
 * Per-component switches, used to attribute behaviour.
 *
 * The app runs an anti-tamper watchdog that kills its own process shortly after the
 * monitor screen opens. With the module fully disabled the app is stable for minutes,
 * so the watchdog is reacting to something the module does. Rather than guess which
 * hook it is, each group can be enabled on its own and the app observed:
 * a group that makes the process die is a group the watchdog notices.
 *
 * Measured so far:
 *  - all off            -> stable (60 s+, no exits)
 *  - all on             -> process killed by MonitorActivity$a within ~5-20 s
 */
object SelfTest {
    /** Master switch. False loads the module but installs nothing. */
    const val ENABLED: Boolean = true

    /** Proven-safe core: unlock the lock screen and remove the ad wall. */
    const val CORE: Boolean = true

    /** Signal-detail quota bypass. */
    const val SIGNAL: Boolean = true

    /** Passive activity/step tracing. */
    const val TRACE: Boolean = false

    /** Process-kill guards. */
    const val SELF_KILL: Boolean = false

    /** Native instruction patches. */
    /**
     * Native instruction patches, driven by `files/cvip_patch.txt`.
     *
     * Used now only to neuter the app's own watchdog
     * (`MonitorActivity$a#handleMessage`), not to fake member state: patching the
     * `m3` booleans made the app kill itself.
     */
    const val PATCH: Boolean = false

    /**
     * Export interception. Verified working: tapping the toolbar export writes
     * "<ts>_signal_ms1.CSV" and ".pcap" under /sdcard/Alarms/CellularPro/export/signaling/.
     */
    const val EXPORT: Boolean = true

    /** Supply a forged member record.
     *
     *  Two measurements, both needed:
     *  - alone, at startup: **stable** (48 s+, `record_injected` logged) — the earlier
     *    "record injection kills the process" claim was wrong, it only happened combined
     *    with `PATCH`;
     *  - together with opening `AssistActivity` (会员状态): **process dies**. The page
     *    shows a member record the server knows nothing about, and the app treats that
     *    inconsistency as tampering.
     *
     *  So it stays OFF: it cannot deliver the one thing it was for. */
    const val MEMBER_RECORD: Boolean = false

    /**
     * Record every toast. Used to observe limits that announce themselves in text.
     *
     * Measured with the indoor test running: two toasts ~40 s apart, no toast at the
     * two-minute mark, and the app kept running past it. No local 2-minute cut-off was
     * observed, so the cap looks informational (server-side upload quota) rather than a
     * timer. Left OFF for delivery — it logs every toast in the app.
     */
    const val TOAST_SPY: Boolean = false

    /** Trace `setChecked` on the cell-lock checkbox. Diagnostic only. */
    const val SETCHECK_SPY: Boolean = false

    /** Log the id of every clicked view. Diagnostic only — fires on every touch. */
    const val CLICK_SPY: Boolean = false

    /** Hooks every file-stream constructor; diagnostic only, far too noisy to keep on. */
    const val WRITE_TRACE: Boolean = false

    /**
     * Skip `cbox_lock_nr_pci()` and call `doAction()` directly.
     *
     * Measured: this makes the chain reach `doAction()` but the lock still does not
     * apply — `doAction()` reads values prepared *after* the entitlement test, so
     * skipping the entry throws those away. Off while `LicenceProbe` identifies the
     * predicate that actually rejects the cell lock.
     */
    const val CELL_LOCK_APPLY: Boolean = true

    /**
     * Replace the confirmation dialog with `doActionPrepare()` + `doAction()`.
     *
     * Measured: both methods are found and invoked this way (`celllock_steps prep=true
     * act=true`) but the radio still receives nothing, which suggests `doAction` reads the
     * confirmation result set by the dialog. Off means the real dialog is shown and the
     * user confirms it themselves.
     */
    const val CELL_LOCK_DIALOG: Boolean = false

    /**
     * Replace `FragmentLock.showAD()` with a direct `doAction()` call.
     *
     * Off for the baseline test: the band/ARFCN lock also routes through `showAD`, and the
     * substitute hardcodes `doAction`, which may be the wrong follow-up for those paths.
     * Leaving it off shows whether the app's own lock works before the module touches it.
     */
    const val AD_GATE: Boolean = false

    /**
     * Report one deliberately missing target so the compatibility warning + toast can be
     * exercised. MUST stay false in the delivered build: it exists only to prove the
     * diagnostics fire, never to fake a real mismatch.
     */
    const val FORCE_COMPAT_MISMATCH: Boolean = false

    /** NPE guards around the licence holder. */
    /**
     * Null-safety guards around the licence holder.
     *
     * A/B measured: with them the member-status page opens blank and the app survives for
     * a while; without them the process dies immediately (native SIGSEGV, SEGV_ACCERR).
     * They do not make the page render — its content needs server-side member data — but
     * they are what keeps 会员状态 from killing the app outright.
     */
    const val MEMBER_FIX: Boolean = true

    /** Quota counters and gate tracing. */
    const val MISC: Boolean = true
}
