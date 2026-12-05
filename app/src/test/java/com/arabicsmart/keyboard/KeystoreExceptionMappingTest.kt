package com.arabicsmart.keyboard.vault

import java.security.ProviderException
import java.security.UnrecoverableKeyException
import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression tests for AndroidKeyStore failures after the secure device lock is removed. */
class KeystoreExceptionMappingTest {

    @Test
    fun unrecoverableKeystoreKeyIsReportedAsInvalidated() {
        val error = mapKeystoreException(UnrecoverableKeyException("Failed to obtain information about key"))

        assertEquals(VaultError.KEY_INVALIDATED, error.error)
    }

    @Test
    fun wrappedUnrecoverableKeystoreKeyIsReportedAsInvalidated() {
        val cause = UnrecoverableKeyException("Failed to obtain information about key")
        val wrapped = ProviderException("AndroidKeyStore could not load the key", cause)

        val error = mapKeystoreException(wrapped)

        assertEquals(VaultError.KEY_INVALIDATED, error.error)
    }

    @Test
    fun unrelatedKeystoreFailureRemainsCryptoFailure() {
        val error = mapKeystoreException(IllegalStateException("unrelated provider failure"))

        assertEquals(VaultError.CRYPTO_FAILURE, error.error)
    }
}
