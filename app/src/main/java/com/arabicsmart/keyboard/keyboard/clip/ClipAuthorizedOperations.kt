package com.arabicsmart.keyboard.clip

/** Opaque short-lived authorization context. It retains only the authority-issued ticket. */
internal class ClipOperationContext internal constructor(internal val ticket: ClipAccessTicket)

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
