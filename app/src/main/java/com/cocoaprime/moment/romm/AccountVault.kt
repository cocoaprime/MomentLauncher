package com.cocoaprime.moment.romm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface Accounts {
    fun load(): ServerAccount?
    fun save(account: ServerAccount)
    fun erase()
}

/** One authenticated account. The private origin and HTTP opt-in are protected with the token. */
internal class AccountVault(
    context: Context,
    namespace: String = "romm",
    private val cache: RemoteCache? = null,
) : Accounts {
    private val alias = context.packageName + "." + namespace + ".v1"
    private val record = AtomicFile(File(context.noBackupFilesDir, "$namespace.account"))
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return generator.generateKey()
    }

    @Synchronized override fun load(): ServerAccount? {
        if (!record.baseFile.exists()) return null
        val key = keyStore().getKey(alias, null) as? SecretKey ?: throw ConnectionIssue(Problem.STORE)
        val data = record.openRead().use { source ->
            val length = source.channel.size()
            require(length in 29..8192)
            ByteArray(length.toInt()).also { DataInputStream(source).readFully(it) }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(alias.toByteArray())
        val bytes = cipher.doFinal(data, 12, data.size - 12)
        try {
            return DataInputStream(ByteArrayInputStream(bytes)).use {
                val address = ServerAddress.parse(it.readUTF(), it.readBoolean())
                val account = ServerAccount(ServerLogin(address, it.readUTF()), it.readLong())
                require(it.read() == -1)
                account
            }
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized override fun save(account: ServerAccount) {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: newKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == 12)
        cipher.updateAAD(alias.toByteArray())
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeUTF(account.login.address.base)
            it.writeBoolean(account.login.address.plainHttp)
            it.writeUTF(account.login.token)
            it.writeLong(account.userId)
        }
        val bytes = buffer.toByteArray()
        val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
        val stream = record.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(encrypted)
            // Clear another account’s previews before the new profile can be reopened.
            cache?.activate(account.key)
            record.finishWrite(stream)
        } catch (error: Exception) {
            record.failWrite(stream)
            throw error
        }
    }

    @Synchronized override fun erase() {
        cache?.activate(null)
        record.delete()
        keyStore().deleteEntry(alias)
        check(!record.baseFile.exists())
    }
}
