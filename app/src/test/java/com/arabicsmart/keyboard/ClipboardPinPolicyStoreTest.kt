package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipboardPinPolicy
import com.arabicsmart.keyboard.clip.ClipboardPinPolicyStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipboardPinPolicyStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun missingOrInvalidValueHasNoImplicitDefault() {
        val file = File(temporaryFolder.root, "policy.properties")
        assertNull(ClipboardPinPolicyStore(file).load())
        file.writeText("pin_request_policy=invalid")
        assertNull(ClipboardPinPolicyStore(file).load())
    }

    @Test fun allPoliciesSurviveStoreRecreation() {
        val file = File(temporaryFolder.root, "policy.properties")
        for (policy in ClipboardPinPolicy.values()) {
            assertTrue(ClipboardPinPolicyStore(file).save(policy))
            assertEquals(policy, ClipboardPinPolicyStore(file).load())
        }
    }

    @Test fun storedValuesAreNonSecret() {
        assertTrue(ClipboardPinPolicy.values().all { it.storedValue.none { ch -> ch in '0'..'9' } })
    }
}
