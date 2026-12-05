package com.arabicsmart.keyboard.vault

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** تخزين دائم ذري لسجل الخزنة (غلافان). لا يحوي VMK مكشوفًا ولا الرقم السري. */
interface VaultStore {

    /** null إن لم توجد خزنة. [IOException] عند خطأ قراءة. */
    fun read(): ByteArray?

    /** كتابة ذرية تستبدل السجل السابق كاملًا أو لا تغيّره. */
    fun write(data: ByteArray)
}

/** سجل الخزنة: غلاف الرقم السري وغلاف الجهاز، يُستبدل أحدهما دون الآخر بكتابة ذرية للسجل كله. */
class VaultRecord(val pinEnvelope: ByteArray, val deviceEnvelope: ByteArray) {

    fun encode(): ByteArray {
        val buffer = ByteBuffer.allocate(MAGIC.size + 4 + pinEnvelope.size + 4 + deviceEnvelope.size)
            .order(ByteOrder.BIG_ENDIAN)

        buffer.put(MAGIC)
        buffer.putInt(pinEnvelope.size)
        buffer.put(pinEnvelope)
        buffer.putInt(deviceEnvelope.size)
        buffer.put(deviceEnvelope)

        return buffer.array()
    }

    fun withPinEnvelope(newPin: ByteArray): VaultRecord = VaultRecord(newPin, deviceEnvelope)

    companion object {

        private val MAGIC = "ASKREC1\u0000".toByteArray(Charsets.ISO_8859_1)
        private const val MAX_ENVELOPE = 4096

        /** يرمي ENVELOPE_CORRUPT عند أي شكل غير صالح. */
        fun decode(raw: ByteArray): VaultRecord {
            if (raw.size < MAGIC.size + 8) {
                throw VaultException(VaultError.ENVELOPE_CORRUPT, "record too short")
            }

            val buffer = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
            val magic = ByteArray(MAGIC.size)
            buffer.get(magic)

            if (!magic.contentEquals(MAGIC)) {
                throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad record magic")
            }

            val pinLength = buffer.int

            if (pinLength <= 0 || pinLength > MAX_ENVELOPE || buffer.remaining() < pinLength + 4) {
                throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad record")
            }

            val pin = ByteArray(pinLength)
            buffer.get(pin)

            val deviceLength = buffer.int

            if (deviceLength <= 0 || deviceLength > MAX_ENVELOPE || buffer.remaining() != deviceLength) {
                throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad record")
            }

            val device = ByteArray(deviceLength)
            buffer.get(device)

            return VaultRecord(pin, device)
        }
    }
}

/** كتابة ملف ذرية: مؤقت في المجلد نفسه + fsync + نقل ذري يستبدل الهدف. */
internal object AtomicFiles {

    fun write(target: File, data: ByteArray) {
        val dir = target.absoluteFile.parentFile ?: throw IOException("no parent directory")

        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("cannot create directory")
        }

        val temp = File(dir, target.name + ".tmp")

        try {
            FileOutputStream(temp).use { out ->
                out.write(data)
                out.flush()
                out.fd.sync()
            }

            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }
}

class FileVaultStore(private val file: File) : VaultStore {

    override fun read(): ByteArray? = if (file.isFile) file.readBytes() else null

    override fun write(data: ByteArray) {
        AtomicFiles.write(file, data)
    }
}
