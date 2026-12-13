package com.example.campushub.data.mail

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.campushub.data.auth.AesGcmCipher
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

data class MailConfig(
  val email: String = "",
  val appPassword: String = "",
  val imapHost: String = DEFAULT_IMAP_HOST,
  val imapPort: Int = DEFAULT_IMAP_PORT,
) {
  companion object {
    const val DEFAULT_IMAP_HOST = "imap.tongji.edu.cn"
    const val DEFAULT_IMAP_PORT = 993
  }
}

class MailConfigStore(context: Context) {
  private val prefs =
    context.applicationContext.getSharedPreferences("mail_config", Context.MODE_PRIVATE)
  private val json = Json { ignoreUnknownKeys = true }

  fun loadAccounts(): List<MailAccount> {
    val encoded = prefs.getString(KEY_ENCRYPTED_ACCOUNTS, null)
    if (!encoded.isNullOrBlank()) {
      val decrypted =
        runCatching {
          val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
          val key = getExistingSecretKey() ?: return emptyList()
          val plaintext = AesGcmCipher.decrypt(encrypted, key).toString(Charsets.UTF_8)
          json.decodeFromString(ListSerializer(MailAccount.serializer()), plaintext)
        }.getOrNull()
      if (decrypted != null) {
        return decrypted
      }
    }

    // Seamless one-time migration from legacy plaintext single-account config.
    val legacyEmail = prefs.getString(KEY_EMAIL, "")?.trim().orEmpty()
    val legacyPassword = prefs.getString(KEY_APP_PASSWORD, "")?.trim().orEmpty()
    if (legacyEmail.isNotEmpty() && legacyPassword.isNotEmpty()) {
      val legacyHost =
        prefs.getString(KEY_IMAP_HOST, MailConfig.DEFAULT_IMAP_HOST)
          ?.trim()
          ?.ifEmpty { MailConfig.DEFAULT_IMAP_HOST }
          ?: MailConfig.DEFAULT_IMAP_HOST
      val legacyPort = prefs.getInt(KEY_IMAP_PORT, MailConfig.DEFAULT_IMAP_PORT)
      val preset = MailProviderPreset.detectByEmail(legacyEmail)
      val migrated =
        MailAccount(
          id = UUID.randomUUID().toString(),
          displayName = preset.label.takeIf { preset.key != "custom" } ?: legacyEmail.substringBefore('@'),
          email = legacyEmail,
          appPassword = legacyPassword,
          imapHost = legacyHost,
          imapPort = legacyPort,
          colorIndex = preset.colorIndex,
          enabledFolders = listOf("INBOX"),
        )
      saveAccounts(listOf(migrated))
      prefs
        .edit()
        .remove(KEY_EMAIL)
        .remove(KEY_APP_PASSWORD)
        .remove(KEY_IMAP_HOST)
        .remove(KEY_IMAP_PORT)
        .apply()
      return listOf(migrated)
    }

    return emptyList()
  }

  fun saveAccounts(accounts: List<MailAccount>) {
    val serialized =
      json.encodeToString(ListSerializer(MailAccount.serializer()), accounts).toByteArray(Charsets.UTF_8)
    val encrypted = AesGcmCipher.encrypt(serialized, getOrCreateSecretKey())
    val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
    prefs.edit().putString(KEY_ENCRYPTED_ACCOUNTS, encoded).commit()
  }

  fun upsertAccount(account: MailAccount): List<MailAccount> {
    val current = loadAccounts().toMutableList()
    val idx = current.indexOfFirst { it.id == account.id }
    if (idx >= 0) {
      current[idx] = account
    } else {
      current.add(account)
    }
    saveAccounts(current)
    return current
  }

  fun deleteAccount(accountId: String): List<MailAccount> {
    val updated = loadAccounts().filterNot { it.id == accountId }
    saveAccounts(updated)
    return updated
  }

  fun loadLastScope(): String = prefs.getString(KEY_LAST_SCOPE, SCOPE_ALL) ?: SCOPE_ALL

  fun saveLastScope(scope: String) {
    prefs.edit().putString(KEY_LAST_SCOPE, scope).apply()
  }

  private fun getExistingSecretKey(): SecretKey? {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
    return entry?.secretKey
  }

  private fun getOrCreateSecretKey(): SecretKey {
    getExistingSecretKey()?.let { return it }
    val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec =
      KeyGenParameterSpec.Builder(
        KEY_ALIAS,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    keyGenerator.init(spec)
    return keyGenerator.generateKey()
  }

  companion object {
    const val SCOPE_ALL = "ALL"

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "campushub_mail_accounts_aes_v1"
    private const val KEY_ENCRYPTED_ACCOUNTS = "encrypted_accounts_v1"
    private const val KEY_LAST_SCOPE = "last_selected_scope"

    // Legacy plaintext keys kept only for seamless migration.
    private const val KEY_EMAIL = "email"
    private const val KEY_APP_PASSWORD = "app_password"
    private const val KEY_IMAP_HOST = "imap_host"
    private const val KEY_IMAP_PORT = "imap_port"

    fun resolveInitialScope(accounts: List<MailAccount>, savedScope: String?): String {
      if (accounts.isEmpty()) return SCOPE_ALL
      if (accounts.size == 1) return accounts.first().id
      val candidate = savedScope?.trim().orEmpty()
      if (candidate == SCOPE_ALL || accounts.any { it.id == candidate }) {
        return candidate
      }
      return SCOPE_ALL
    }
  }
}
