package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.clip.ClipDekPinRotationCoordinator
import com.arabicsmart.keyboard.clip.ClipDekRotationGate
import com.arabicsmart.keyboard.clip.ClipDekRotationItem
import com.arabicsmart.keyboard.clip.ClipDekRotationRecord
import com.arabicsmart.keyboard.clip.ClipDekRotationStorage
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.SecureRow
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.KdfParams
import com.arabicsmart.keyboard.vault.PinRotationMode
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ClipDekPinRotationCoordinatorTest {

    private class MemoryStorage : ClipDekRotationStorage {
        val rows = LinkedHashMap<Long, ClipMeta>()
        val wraps = LinkedHashMap<Long, ByteArray?>()
        var record: ClipDekRotationRecord? = null
        val items = LinkedHashMap<Long, ClipDekRotationItem>()
        var failInsertFor: Long? = null
        var failCommit = false
        var candidateMutationAfterStage: (() -> Unit)? = null

        override fun lockedActiveRowsForRotation(): List<ClipMeta> =
            rows.values.filter { it.storageState == StorageState.ACTIVE && it.locked }.sortedBy { it.id }

        override fun readSecureForRotation(clipId: Long): SecureRow? =
            if (rows.containsKey(clipId)) SecureRow(null, null, wraps[clipId]?.copyOf()) else null

        override fun readDekRotationRecord(): ClipDekRotationRecord? = record?.copy()

        override fun readDekRotationItems(): List<ClipDekRotationItem> =
            items.values.map { it.copy(newDekWrap = it.newDekWrap.copyOf()) }

        override fun beginDekRotation(record: ClipDekRotationRecord) {
            check(this.record == null)
            this.record = record.copy()
            items.clear()
        }

        override fun insertDekRotationItem(item: ClipDekRotationItem) {
            if (item.clipId == failInsertFor) error("synthetic staged-item failure")
            check(record?.state == ClipDekPinRotationCoordinator.PREPARING)
            check(!items.containsKey(item.clipId))
            items[item.clipId] = item.copy(newDekWrap = item.newDekWrap.copyOf())
        }

        override fun markDekRotationReady() {
            check(record?.state == ClipDekPinRotationCoordinator.PREPARING)
            val ids = lockedActiveRowsForRotation().map { it.id }.toSet()
            check(record!!.expectedCount == ids.size && items.keys == ids)
            record = record!!.copy(state = ClipDekPinRotationCoordinator.READY)
            candidateMutationAfterStage?.invoke()
        }

        override fun abortDekRotation() {
            items.values.forEach { it.newDekWrap.fill(0) }
            items.clear()
            record = null
        }

        override fun commitDekRotationAtomically() {
            val current = checkNotNull(record)
            check(current.state == ClipDekPinRotationCoordinator.READY)
            val active = lockedActiveRowsForRotation().map { it.id }.toSet()
            check(active.size == current.expectedCount && items.keys == active)
            for ((id, item) in items) {
                val old = checkNotNull(wraps[id])
                check(sha256(old) == item.sourceWrapSha256)
            }
            if (failCommit) error("synthetic atomic commit failure")

            // No mutation occurs until every precondition has passed.
            val replacements = items.mapValues { it.value.newDekWrap.copyOf() }
            for ((id, replacement) in replacements) {
                wraps[id]?.fill(0)
                wraps[id] = replacement
            }
            abortDekRotation()
        }
    }

    private data class Rig(
        val storage: MemoryStorage,
        val gate: ClipDekRotationGate,
        val coordinator: ClipDekPinRotationCoordinator,
        val keyPair: KeyPair,
        val vaultId: ByteArray,
        val vmk: ByteArray,
        val oldPinWrapKey: ByteArray,
        val newPinWrapKey: ByteArray,
        val sourcePinEnvelope: ByteArray,
        val targetPinEnvelope: ByteArray,
        val deks: Map<Long, ByteArray>
    )

    private fun rig(count: Int = 3): Rig {
        val random = SecureRandom()
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val vaultId = ByteArray(ClipDekEnvelope.VAULT_ID_BYTES).also(random::nextBytes)
        val vmk = ByteArray(32).also(random::nextBytes)
        val oldKey = ByteArray(32).also(random::nextBytes)
        val newKey = ByteArray(32).also(random::nextBytes)
        val sourcePin = pinEnvelope(vaultId, vmk, oldKey, random)
        val targetPin = pinEnvelope(vaultId, vmk, newKey, random)
        val storage = MemoryStorage()
        val deks = LinkedHashMap<Long, ByteArray>()

        for (id in 1L..count.toLong()) {
            val dek = ByteArray(ClipDekEnvelope.DEK_BYTES).also(random::nextBytes)
            deks[id] = dek
            storage.rows[id] = ClipMeta(
                id = id,
                createdAt = id,
                updatedAt = id,
                pinned = false,
                pinPos = 0,
                lineCount = 1,
                charCount = 1,
                byteCount = 1L,
                preview = "",
                bodyFile = "clip-$id.bin",
                storageState = StorageState.ACTIVE,
                locked = true
            )
            storage.wraps[id] = ClipDekEnvelope.create(dek, oldKey, keyPair.public, vaultId, id)
        }

        val gate = ClipDekRotationGate()
        val coordinator = ClipDekPinRotationCoordinator(
            storageProvider = { storage },
            gate = gate,
            recoveryRewrap = { envelope, newWrapKey, expectedVaultId, clipId ->
                ClipDekEnvelope.rewrapPinFromRecovery(
                    envelope, keyPair.private, newWrapKey, expectedVaultId, clipId
                )
            }
        )
        return Rig(storage, gate, coordinator, keyPair, vaultId, vmk, oldKey, newKey, sourcePin, targetPin, deks)
    }

    private fun pinEnvelope(vaultId: ByteArray, vmk: ByteArray, key: ByteArray, random: SecureRandom): ByteArray {
        val params = KdfParams(
            KdfParams.VERSION_1,
            KdfParams.MIN_ITERATIONS,
            ByteArray(KdfParams.SALT_BYTES).also(random::nextBytes)
        )
        return VaultEnvelope.build(
            VaultEnvelope.TYPE_PIN,
            vaultId,
            params,
            AesGcmEnvelopeCipher(key, random),
            vmk
        )
    }

    private fun runChange(rig: Rig, commit: () -> Unit = {}) {
        rig.coordinator.rotate(
            rig.sourcePinEnvelope,
            rig.targetPinEnvelope,
            rig.vaultId,
            rig.oldPinWrapKey,
            rig.newPinWrapKey,
            PinRotationMode.CHANGE,
            commit
        )
    }

    private fun assertAllOpenWithNewPin(rig: Rig) {
        for ((id, expectedDek) in rig.deks) {
            val wrapped = checkNotNull(rig.storage.wraps[id])
            val opened = ClipDekEnvelope.openForPin(wrapped, rig.newPinWrapKey, rig.vaultId, id)
            try {
                assertArrayEquals(expectedDek, opened)
            } finally {
                opened.fill(0)
            }
            try {
                ClipDekEnvelope.openForPin(wrapped, rig.oldPinWrapKey, rig.vaultId, id).fill(0)
                fail("an active DEK envelope remained wrapped by the old PIN")
            } catch (expected: VaultException) {
                assertEquals(VaultError.ENVELOPE_CORRUPT, expected.error)
            }
        }
    }

    @Test
    fun changePinWithSeveralLockedClipsRewrapsEveryEnvelope() {
        val rig = rig(4)
        var pinCommitted = false

        runChange(rig) { pinCommitted = true }

        assertTrue(pinCommitted)
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
        assertAllOpenWithNewPin(rig)
    }

    @Test
    fun noLockedClipsKeepsDirectVaultPinWriteAndDoesNotCreateJournal() {
        val rig = rig(0)
        var committed = false

        runChange(rig) { committed = true }

        assertTrue(committed)
        assertNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
        assertFalse(rig.gate.isBlocked())
    }

    @Test
    fun failureWhilePreparingOneEnvelopeLeavesOldPinAndAllOldWraps() {
        val rig = rig(3)
        val before = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        rig.storage.failInsertFor = 2L
        var pinCommitted = false

        try {
            runChange(rig) { pinCommitted = true }
            fail("expected preparation failure")
        } catch (_: Exception) {
            // Expected: PREPARING journal is discarded against the unchanged source PIN envelope.
        }

        assertFalse(pinCommitted)
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
        for ((id, old) in before) assertArrayEquals(old, rig.storage.wraps[id])
    }

    @Test
    fun missingLockedClipEnvelopeFailsClosedBeforeChangingPin() {
        val rig = rig(2)
        rig.storage.wraps[2L]?.fill(0)
        rig.storage.wraps[2L] = null
        var pinCommitted = false

        try {
            runChange(rig) { pinCommitted = true }
            fail("expected missing DEK envelope rejection")
        } catch (_: VaultException) {
            // Expected.
        }

        assertFalse(pinCommitted)
        assertNull(rig.storage.record)
        assertFalse(rig.gate.isBlocked())
        assertNotNull(rig.storage.wraps[1L])
    }

    @Test
    fun corruptLockedClipEnvelopeFailsClosedWithoutChangingPin() {
        val rig = rig(2)
        rig.storage.wraps[2L]!![50] = (rig.storage.wraps[2L]!![50].toInt() xor 1).toByte()
        val before = rig.storage.wraps[1L]!!.copyOf()
        var pinCommitted = false

        try {
            runChange(rig) { pinCommitted = true }
            fail("expected corrupt DEK envelope rejection")
        } catch (_: VaultException) {
            // Expected.
        }

        assertFalse(pinCommitted)
        assertArrayEquals(before, rig.storage.wraps[1L])
        assertNull(rig.storage.record)
        assertFalse(rig.gate.isBlocked())
    }

    @Test
    fun recoveryAfterPreparingJournalAndSourcePinDiscardsTheStage() {
        val rig = rig(3)
        rig.gate.blockAndRevoke()
        rig.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                sha256(rig.sourcePinEnvelope),
                sha256(rig.targetPinEnvelope),
                3
            )
        )
        val old = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        val first = rig.storage.wraps[1L]!!.copyOf()
        rig.storage.insertDekRotationItem(
            ClipDekRotationItem(1L, sha256(first), ClipDekEnvelope.rewrapPin(
                first, rig.oldPinWrapKey, rig.newPinWrapKey, rig.vaultId, 1L
            ))
        )

        assertTrue(rig.coordinator.recover(rig.sourcePinEnvelope))
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
        for ((id, wrap) in old) assertArrayEquals(wrap, rig.storage.wraps[id])
    }

    @Test
    fun recoveryAfterPartialPreparingStageNeverCommitsAnyEnvelope() {
        val rig = rig(3)
        rig.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                sha256(rig.sourcePinEnvelope),
                sha256(rig.targetPinEnvelope),
                3
            )
        )
        val old = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        assertTrue(rig.coordinator.recover(rig.sourcePinEnvelope))
        for ((id, wrap) in old) assertArrayEquals(wrap, rig.storage.wraps[id])
        assertNull(rig.storage.record)
    }

    @Test
    fun recoveryFromReadyJournalAfterVaultWriteCompletesAllSqliteEnvelopes() {
        val rig = rig(3)
        rig.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                sha256(rig.sourcePinEnvelope),
                sha256(rig.targetPinEnvelope),
                3
            )
        )
        for ((id, old) in rig.storage.wraps.toMap()) {
            val source = checkNotNull(old)
            val newWrap = ClipDekEnvelope.rewrapPin(
                source, rig.oldPinWrapKey, rig.newPinWrapKey, rig.vaultId, id
            )
            rig.storage.insertDekRotationItem(ClipDekRotationItem(id, sha256(source), newWrap))
        }
        rig.storage.markDekRotationReady()
        rig.gate.blockAndRevoke()

        assertTrue(rig.coordinator.recover(rig.targetPinEnvelope))
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertAllOpenWithNewPin(rig)
    }

    @Test
    fun unknownVaultPinFingerprintPreservesJournalAndKeepsLockedClipsBlocked() {
        val rig = rig(1)
        rig.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                sha256(rig.sourcePinEnvelope),
                sha256(rig.targetPinEnvelope),
                1
            )
        )
        rig.gate.blockAndRevoke()
        val unknown = rig.targetPinEnvelope.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }

        assertFalse(rig.coordinator.recover(unknown))
        assertTrue(rig.gate.isBlocked())
        assertNotNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
    }

    @Test
    fun resetPinRecoveryUsesKeystorePrivateOperationAndRewrapsEveryClip() {
        val rig = rig(3)
        var committed = false
        rig.coordinator.rotate(
            rig.sourcePinEnvelope,
            rig.targetPinEnvelope,
            rig.vaultId,
            oldPinWrapKey = null,
            newPinWrapKey = rig.newPinWrapKey,
            mode = PinRotationMode.RESET
        ) { committed = true }

        assertTrue(committed)
        assertFalse(rig.gate.isBlocked())
        assertAllOpenWithNewPin(rig)
    }

    @Test
    fun resetPinRecoveryFailureMidGroupLeavesOldPinAndAllOldEnvelopes() {
        val rig = rig(3)
        var calls = 0
        val failing = ClipDekPinRotationCoordinator(
            { rig.storage },
            rig.gate
        ) { envelope, newKey, vaultId, clipId ->
            calls++
            if (calls == 2) throw VaultException(VaultError.AUTH_REQUIRED, "authentication expired")
            ClipDekEnvelope.rewrapPinFromRecovery(envelope, rig.keyPair.private, newKey, vaultId, clipId)
        }
        val old = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        var committed = false

        try {
            failing.rotate(
                rig.sourcePinEnvelope,
                rig.targetPinEnvelope,
                rig.vaultId,
                null,
                rig.newPinWrapKey,
                PinRotationMode.RESET
            ) { committed = true }
            fail("expected recovery authentication failure")
        } catch (error: VaultException) {
            assertEquals(VaultError.AUTH_REQUIRED, error.error)
        }

        assertFalse(committed)
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        for ((id, wrap) in old) assertArrayEquals(wrap, rig.storage.wraps[id])
    }

    @Test
    fun atomicSqliteCommitFailureLeavesAllOldWrapsAndKeepsGateClosedUntilRetry() {
        val rig = rig(3)
        val old = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        rig.storage.failCommit = true
        var pinCommitted = false

        try {
            runChange(rig) { pinCommitted = true }
            fail("expected durable commit failure")
        } catch (_: Exception) {
            // PIN envelope was written, but session/access stays unavailable while READY is unresolved.
        }

        assertTrue(pinCommitted)
        assertTrue(rig.gate.isBlocked())
        assertEquals(ClipDekPinRotationCoordinator.READY, rig.storage.record?.state)
        for ((id, wrap) in old) assertArrayEquals(wrap, rig.storage.wraps[id])

        rig.storage.failCommit = false
        assertTrue(rig.coordinator.recover(rig.targetPinEnvelope))
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertAllOpenWithNewPin(rig)
    }

    @Test
    fun stageContainsOnlyEncryptedEnvelopeAndSourceFingerprintNotDekOrPinKey() {
        val rig = rig(1)
        rig.coordinator.rotate(
            rig.sourcePinEnvelope,
            rig.targetPinEnvelope,
            rig.vaultId,
            rig.oldPinWrapKey,
            rig.newPinWrapKey,
            PinRotationMode.CHANGE
        ) {
            val item = rig.storage.readDekRotationItems().single()
            assertFalse(contains(item.newDekWrap, rig.deks.getValue(item.clipId)))
            assertFalse(contains(item.newDekWrap, rig.newPinWrapKey))
            assertEquals(64, item.sourceWrapSha256.length)
        }
        assertFalse(rig.gate.isBlocked())
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..(haystack.size - needle.size)) {
            var match = true
            for (index in needle.indices) {
                if (haystack[start + index] != needle[index]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            digest.forEach { append((it.toInt() and 0xff).toString(16).padStart(2, '0')) }
        }
    }

    @Test
    fun recoveryAfterReadyButBeforeVaultWriteAbortsThePreparedRotation() {
        val rig = rig(3)
        val old = rig.storage.wraps.mapValues { it.value!!.copyOf() }
        rig.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                sha256(rig.sourcePinEnvelope),
                sha256(rig.targetPinEnvelope),
                3
            )
        )
        for ((id, previous) in rig.storage.wraps.toMap()) {
            val source = checkNotNull(previous)
            val rewrapped = ClipDekEnvelope.rewrapPin(
                source, rig.oldPinWrapKey, rig.newPinWrapKey, rig.vaultId, id
            )
            rig.storage.insertDekRotationItem(
                ClipDekRotationItem(id, sha256(source), rewrapped)
            )
        }
        rig.storage.markDekRotationReady()
        rig.gate.blockAndRevoke()

        assertTrue(rig.coordinator.recover(rig.sourcePinEnvelope))
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertTrue(rig.storage.items.isEmpty())
        for ((id, previous) in old) assertArrayEquals(previous, rig.storage.wraps[id])
    }

    @Test
    fun vaultWriteExceptionWithUnknownCompletionKeepsReadyJournalUntilActualFingerprintRecovery() {
        val rig = rig(3)
        val before = rig.storage.wraps.mapValues { it.value!!.copyOf() }

        try {
            runChange(rig) {
                // Simulate an atomic VaultStore replacement followed by an exception before return.
                throw IllegalStateException("simulated post-replacement write exception")
            }
            fail("expected uncertain vault write failure")
        } catch (_: IllegalStateException) {
            // Expected: the coordinator must not guess source and discard READY.
        }

        assertTrue(rig.gate.isBlocked())
        assertEquals(ClipDekPinRotationCoordinator.READY, rig.storage.record?.state)
        for ((id, old) in before) assertArrayEquals(old, rig.storage.wraps[id])

        assertTrue(rig.coordinator.recover(rig.targetPinEnvelope))
        assertFalse(rig.gate.isBlocked())
        assertNull(rig.storage.record)
        assertAllOpenWithNewPin(rig)
    }
}
