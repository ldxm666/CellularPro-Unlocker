package com.abusegpt.cellularpro.unlock

/**
 * Hook table for Cellular Pro 1.9.10 (make.more.r2d2.cellular_pro).
 *
 * `A0B0.m3.k0().M0()` is the membership predicate the readable code actually
 * consumes — the signal-detail adapter calls it directly before deciding whether
 * to spend a free try:
 *
 *     if (!A0B0.m3.k0().M0()) { ...quota check... this.a.openMember(true); return; }
 *
 * Forcing it true removes the "am I entitled" branch at its root, so every
 * screen that asks the same question takes the member path. Because the native
 * layer reaches this method through JNI, the hook also fires when the decision
 * is made from inside libQualcommAdapter.so.
 *
 * `isExpire()` is kept as a second, independent signal ("licence not expired"),
 * since the two are not the same question.
 */
object Specs {

    const val TARGET_PACKAGE = "make.more.r2d2.cellular_pro"

    private const val FRAGMENT = "make.more.r2d2.cellular_pro.fragment"

    /** Classes whose native no-arg booleans are traced for discovery. */
    val PROBE_CLASSES: List<String> = emptyList()

    val HOOKS: List<HookSpec> = listOf(
        // M0 is deliberately NOT forced here.
        //
        // The app polls this predicate about twice a second. Answering "yes, member"
        // while `A0B0.m3.a` (the actual member record) is null is an inconsistent
        // state: the same poll loop then terminates the process a few seconds after
        // the monitor screen appears, which is what made launches look random.
        // The record is supplied instead (MemberRecord), so M0 answers yes because
        // it genuinely reads a record, not because it is overridden.
        HookSpec(
            id = "isExpire",
            classes = listOf("$FRAGMENT.ViewPagerFragment"),
            method = "isExpire",
            paramCount = 0,
            returnType = Boolean::class.javaPrimitiveType,
            force = Force.FALSE,
            reason = "membership predicate inherited by every tab fragment",
            logResult = true,
            skipOriginal = true,
        ),
    )
}
