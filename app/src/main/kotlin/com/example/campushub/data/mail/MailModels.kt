package com.example.campushub.data.mail

import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.Base64
import kotlinx.serialization.Serializable

@Serializable
data class MailFolderInfo(
  val fullName: String,
  val displayName: String,
  val isInbox: Boolean = false,
  val isSystemTrashOrSent: Boolean = false,
)

@Serializable
data class MailAccount(
  val id: String,
  val displayName: String,
  val email: String,
  val appPassword: String,
  val imapHost: String,
  val imapPort: Int = 993,
  val colorIndex: Int = 0,
  val enabledFolders: List<String> = listOf("INBOX"),
  val knownFolders: List<MailFolderInfo> = emptyList(),
)

data class MailHeader(
  val uid: Long,
  val subject: String,
  val fromDisplay: String,
  val sentDateText: String,
  val sentDate: LocalDate,
  val isUnread: Boolean,
  val hasAttachments: Boolean,
  val accountId: String = "",
  val accountName: String = "",
  val accountColorIndex: Int = 0,
  val folderFullName: String = "INBOX",
  val folderDisplayName: String = "收件箱",
  val sentEpochMillis: Long = 0L,
) {
  val stableKey: String
    get() = "${accountId}_${folderFullName}_$uid"
}

data class MailAttachment(
  val partIndex: Int,
  val fileName: String,
  val mimeType: String,
  val sizeBytes: Long,
)

data class MailDetail(
  val uid: Long,
  val subject: String,
  val fromDisplay: String,
  val toDisplay: String,
  val sentDateText: String,
  val sentDate: LocalDate,
  val bodyText: String,
  val bodyBlocks: List<MailBodyBlock> = emptyList(),
  val inlineImageFiles: Map<String, String> = emptyMap(),
  val attachments: List<MailAttachment> = emptyList(),
  val accountId: String = "",
  val accountName: String = "",
  val folderFullName: String = "INBOX",
  val folderDisplayName: String = "收件箱",
)

data class MailProviderPreset(
  val key: String,
  val label: String,
  val imapHost: String,
  val imapPort: Int,
  val colorIndex: Int,
  val passwordHint: String,
  val unsupportedBasicAuthHint: String? = null,
) {
  companion object {
    val TONGJI =
      MailProviderPreset(
        key = "tongji",
        label = "同济邮箱",
        imapHost = "imap.tongji.edu.cn",
        imapPort = 993,
        colorIndex = 0,
        passwordHint = "请在 mail.tongji.edu.cn → 设置 → 安全设置 → 客户端专用密码 中生成专用密码",
      )

    val QQ =
      MailProviderPreset(
        key = "qq",
        label = "QQ 邮箱",
        imapHost = "imap.qq.com",
        imapPort = 993,
        colorIndex = 1,
        passwordHint = "请在 mail.qq.com → 设置 → 账号与安全 → 安全设置 → 开启 IMAP 服务 并生成 16 位授权码",
      )

    val NETEASE_163 =
      MailProviderPreset(
        key = "163",
        label = "163 邮箱",
        imapHost = "imap.163.com",
        imapPort = 993,
        colorIndex = 2,
        passwordHint = "请在网页端邮箱设置 → POP3/SMTP/IMAP 中开启 IMAP 服务并填写客户端授权密码",
      )

    val GMAIL =
      MailProviderPreset(
        key = "gmail",
        label = "Gmail",
        imapHost = "imap.gmail.com",
        imapPort = 993,
        colorIndex = 3,
        passwordHint = "请开启两步验证后在 Google 账号安全设置中生成 16 位「应用专用密码」",
      )

    val ICLOUD =
      MailProviderPreset(
        key = "icloud",
        label = "iCloud",
        imapHost = "imap.mail.me.com",
        imapPort = 993,
        colorIndex = 4,
        passwordHint = "请在 account.apple.com 安全设置中生成「App 专用密码」",
      )

    val CUSTOM =
      MailProviderPreset(
        key = "custom",
        label = "自定义 IMAP",
        imapHost = "",
        imapPort = 993,
        colorIndex = 5,
        passwordHint = "请填写对应邮箱服务商提供的 IMAP SSL 服务器地址与客户端授权密码",
      )

    val OUTLOOK_UNSUPPORTED =
      MailProviderPreset(
        key = "outlook",
        label = "Outlook",
        imapHost = "outlook.office365.com",
        imapPort = 993,
        colorIndex = 0,
        passwordHint = "微软个人 Outlook/Hotmail 已停用密码及应用密码认证，当前版本仅支持标准 IMAP 授权码邮箱",
        unsupportedBasicAuthHint =
          "微软个人 Outlook / Hotmail / Live 邮箱已全面停用传统密码与 IMAP 基础认证，需后续接入 OAuth2；当前版本暂支持同济、QQ、163、Gmail、iCloud 及标准 IMAP 邮箱。",
      )

    val QUICK_PRESETS: List<MailProviderPreset> =
      listOf(TONGJI, QQ, NETEASE_163, GMAIL, ICLOUD, CUSTOM)

    fun detectByEmail(email: String): MailProviderPreset {
      val domain = email.trim().substringAfter('@', "").lowercase()
      return when {
        domain == "tongji.edu.cn" || domain.endsWith(".tongji.edu.cn") -> TONGJI
        domain == "qq.com" || domain == "foxmail.com" -> QQ
        domain == "163.com" || domain == "126.com" || domain == "yeah.net" -> NETEASE_163
        domain == "gmail.com" || domain == "googlemail.com" -> GMAIL
        domain == "icloud.com" || domain == "me.com" || domain == "mac.com" -> ICLOUD
        domain in setOf("outlook.com", "hotmail.com", "live.com", "msn.com") ->
          OUTLOOK_UNSUPPORTED
        else -> CUSTOM
      }
    }
  }
}

object ImapFolderCodec {

  private val systemFolderDisplayMap =
    mapOf(
      "sent" to "已发送",
      "sent messages" to "已发送",
      "sent items" to "已发送",
      "已发送" to "已发送",
      "drafts" to "草稿箱",
      "draft" to "草稿箱",
      "草稿箱" to "草稿箱",
      "trash" to "已删除",
      "deleted" to "已删除",
      "deleted messages" to "已删除",
      "deleted items" to "已删除",
      "已删除" to "已删除",
      "junk" to "垃圾邮件",
      "spam" to "垃圾邮件",
      "bulk mail" to "垃圾邮件",
      "垃圾邮件" to "垃圾邮件",
      "广告邮件" to "广告邮件",
      "订阅邮件" to "订阅邮件",
    )

  /**
   * Decodes RFC 3501 IMAP modified UTF-7 folder names (e.g. `&UXZO1mWHTvZZOQ-/&g0l6P3ux-`).
   */
  fun decodeModifiedUtf7(raw: String): String {
    if (!raw.contains('&')) return raw
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
      val ch = raw[i]
      if (ch != '&') {
        sb.append(ch)
        i++
        continue
      }
      val end = raw.indexOf('-', i + 1)
      if (end < 0) {
        sb.append(raw.substring(i))
        break
      }
      if (end == i + 1) {
        sb.append('&')
      } else {
        val encoded = raw.substring(i + 1, end).replace(',', '/')
        val decoded =
          runCatching {
            val padLen = (4 - encoded.length % 4) % 4
            val padded = encoded + "=".repeat(padLen)
            val bytes = Base64.getDecoder().decode(padded)
            String(bytes, StandardCharsets.UTF_16BE)
          }.getOrNull()
        if (decoded != null) {
          sb.append(decoded)
        } else {
          sb.append(raw.substring(i, end + 1))
        }
      }
      i = end + 1
    }
    return sb.toString()
  }

  fun toFolderInfo(rawFullName: String): MailFolderInfo {
    val decoded = decodeModifiedUtf7(rawFullName).trim()
    val isInbox = rawFullName.equals("INBOX", ignoreCase = true) || decoded.equals("INBOX", ignoreCase = true)
    if (isInbox) {
      return MailFolderInfo(
        fullName = rawFullName,
        displayName = "收件箱",
        isInbox = true,
        isSystemTrashOrSent = false,
      )
    }

    val strippedQqPrefix =
      when {
        decoded.startsWith("其他文件夹/") -> decoded.removePrefix("其他文件夹/")
        decoded.startsWith("其他文件夹.") -> decoded.removePrefix("其他文件夹.")
        else -> decoded
      }.ifBlank { decoded }

    val lowerLeaf = strippedQqPrefix.substringAfterLast('/').substringAfterLast('.').lowercase()
    val systemLabel = systemFolderDisplayMap[strippedQqPrefix.lowercase()] ?: systemFolderDisplayMap[lowerLeaf]

    return MailFolderInfo(
      fullName = rawFullName,
      displayName = systemLabel ?: strippedQqPrefix,
      isInbox = false,
      isSystemTrashOrSent = systemLabel != null,
    )
  }

  fun sortFolders(folders: List<MailFolderInfo>): List<MailFolderInfo> =
    folders
      .distinctBy { it.fullName }
      .sortedWith(
        compareBy<MailFolderInfo>(
          { if (it.isInbox) 0 else if (!it.isSystemTrashOrSent) 1 else 2 },
          { it.displayName },
          { it.fullName },
        )
      )
}
