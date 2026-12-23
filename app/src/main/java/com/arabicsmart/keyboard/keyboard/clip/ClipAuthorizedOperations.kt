package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.vault.VaultSessionAccessToken

/** Opaque short-lived authorization context. It retains only the authority-issued ticket. */
/** تذكرة فتح مبهمة لا تحتفظ إلا بهوية السلطة والمعرّف ورمز الجلسة والجيل. */
internal interface ClipUnlockTicket {
    val authorityIdentity: Any
    val clipId: Long
    val vaultToken: VaultSessionAccessToken
    val clipGeneration: java.math.BigInteger
}

internal class ClipUnlockContext internal constructor(private val ticket: ClipUnlockTicket) {
    private val consumed = java.util.concurrent.atomic.AtomicBoolean(false)

    internal fun <T> consume(block: (ClipUnlockTicket) -> T): T {
        if (!consumed.compareAndSet(false, true)) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
        return block(ticket)
    }
}

internal class ClipOperationContext internal constructor(private val ticket: ClipAccessTicket) {
    internal fun <T> withAuthorizedEffect(
        authority: ClipAccessAuthority,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T = authority.withAuthorizedEffect(ticket, clipId, operation, block)
}

internal sealed class ClipOperationStart {
    data class Issued(val context: ClipOperationContext) : ClipOperationStart()
    data class Denied(val reason: ClipAccessDeniedException.Reason) : ClipOperationStart()
    object NotFound : ClipOperationStart()
}

/** Private composition contract; deliberately separate from the public ClipOperations API. */
internal interface ClipAuthorizedOperations {
    fun beginAuthorizedOperation(clipId: Long, operation: ClipAccessOperation): ClipOperationStart

    fun <T> withAuthorizedEffect(
        context: ClipOperationContext,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T
}
