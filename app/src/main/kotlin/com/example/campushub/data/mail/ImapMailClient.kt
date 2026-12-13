package com.example.campushub.data.mail

import com.example.campushub.util.FileOpener
import com.sun.mail.imap.IMAPStore
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Properties
import javax.mail.Address
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeUtility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AccountFetchResult(
  val headers: List<MailHeader>,
  val folders: List<MailFolderInfo>? = null,
)

class ImapMailClient {

  private val listDateFormatter = DateTimeFormatter.ofPattern("MM/dd HH:mm")
  private val detailDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

  suspend fun listFolders(account: MailAccount): Result<List<MailFolderInfo>> =
    withContext(Dispatchers.IO) {
      val validationError = validateAccountInput(account)
      if (validationError != null) {
        return@withContext Result.failure(IllegalArgumentException(validationError))
      }
      runCatching {
        withStore(account) { store ->
          readFoldersFromStore(store)
        }
      }.recoverCatching { throw mapMailException(it, account) }
    }

  suspend fun fetchAccountMessages(
    account: MailAccount,
    folderFullNames: List<String>,
    perFolderLimit: Int = 20,
    alsoListFolders: Boolean = false,
  ): Result<AccountFetchResult> =
    withContext(Dispatchers.IO) {
      val validationError = validateAccountInput(account)
      if (validationError != null) {
        return@withContext Result.failure(IllegalArgumentException(validationError))
      }

      runCatching {
        withStore(account) { store ->
          val discoveredFolders = if (alsoListFolders) readFoldersFromStore(store) else null
          val availableCatalog = discoveredFolders ?: account.knownFolders
          val targets = folderFullNames.distinct().ifEmpty { listOf("INBOX") }
          val allHeaders = mutableListOf<MailHeader>()

          for (folderName in targets) {
            val folder = runCatching { store.getFolder(folderName) }.getOrNull() ?: continue
            val exists = runCatching { folder.exists() }.getOrDefault(false)
            if (!exists) continue

            val folderDisplay =
              availableCatalog.firstOrNull { it.fullName.equals(folderName, ignoreCase = true) }?.displayName
                ?: ImapFolderCodec.toFolderInfo(folderName).displayName

            runCatching {
              folder.open(Folder.READ_ONLY)
              try {
                val total = folder.messageCount
                if (total > 0) {
                  val start = (total - perFolderLimit + 1).coerceAtLeast(1)
                  val messages = folder.getMessages(start, total)
                  val uidFolder = folder as? UIDFolder

                  val profile =
                    FetchProfile().apply {
                      add(FetchProfile.Item.ENVELOPE)
                      add(FetchProfile.Item.FLAGS)
                      add(FetchProfile.Item.CONTENT_INFO)
                      if (uidFolder != null) add(UIDFolder.FetchProfileItem.UID)
                    }
                  folder.fetch(messages, profile)

                  messages.reversed().forEachIndexed { index, msg ->
                    val uid = uidFolder?.getUID(msg) ?: (total - index).toLong()
                    val sent = msg.sentDate ?: msg.receivedDate ?: Date()
                    val (localDate, dateLabel) = formatDate(sent, listDateFormatter)
                    allHeaders.add(
                      MailHeader(
                        uid = uid,
                        subject = decodeSubject(msg.subject),
                        fromDisplay = formatAddresses(msg.from),
                        sentDateText = dateLabel,
                        sentDate = localDate,
                        isUnread = !msg.isSet(Flags.Flag.SEEN),
                        hasAttachments = hasLikelyAttachment(msg),
                        accountId = account.id,
                        accountName = account.displayName,
                        accountColorIndex = account.colorIndex,
                        folderFullName = folderName,
                        folderDisplayName = folderDisplay,
                        sentEpochMillis = sent.time,
                      )
                    )
                  }
                }
              } finally {
                runCatching { folder.close(false) }
              }
            }
          }

          AccountFetchResult(
            headers = allHeaders.sortedByDescending { it.sentEpochMillis },
            folders = discoveredFolders,
          )
        }
      }.recoverCatching { throw mapMailException(it, account) }
    }

  suspend fun fetchMessageDetail(
    account: MailAccount,
    folderFullName: String,
    uid: Long,
    inlineImageDir: File,
  ): Result<MailDetail> =
    withContext(Dispatchers.IO) {
      runCatching {
        withStore(account) { store ->
          val folder = store.getFolder(folderFullName.ifBlank { "INBOX" })
          val openedReadWrite =
            runCatching {
              folder.open(Folder.READ_WRITE)
              true
            }.getOrElse {
              folder.open(Folder.READ_ONLY)
              false
            }
          try {
            val uidFolder = folder as? UIDFolder ?: error("服务器不支持 UID 访问")
            val msg = uidFolder.getMessageByUID(uid) ?: error("找不到对应邮件（UID=$uid）")
            if (openedReadWrite) {
              runCatching { msg.setFlag(Flags.Flag.SEEN, true) }
            }

            val fileKeyPrefix = "${account.id.hashCode()}_${folderFullName.hashCode()}_$uid"
            val accumulator = MimeContentAccumulator(filePrefix = fileKeyPrefix, inlineImageDir = inlineImageDir)
            walkPart(msg, accumulator, captureInlineBytes = true)

            val htmlCombined = accumulator.htmlTexts.joinToString("\n").trim()
            val bodyBlocks =
              if (htmlCombined.isNotEmpty()) {
                MailBodyParser.parseHtml(htmlCombined, accumulator.inlineImageFiles.keys)
              } else {
                buildList {
                  val plain = accumulator.plainTexts.joinToString("\n\n").trim()
                  if (plain.isNotEmpty()) add(MailBodyBlock.TextBlock(plain))
                  for (cid in accumulator.inlineImageFiles.keys) {
                    add(MailBodyBlock.ImageBlock(MailImageSource.Cid(cid)))
                  }
                }
              }.ifEmpty {
                listOf(MailBodyBlock.TextBlock("（该邮件无文本正文内容）"))
              }

            val plainSummary =
              bodyBlocks
                .filterIsInstance<MailBodyBlock.TextBlock>()
                .joinToString("\n\n") { it.text }
                .trim()
                .ifBlank { "（该邮件主要包含图片内容）" }

            val sent = msg.sentDate ?: msg.receivedDate ?: Date()
            val (localDate, dateLabel) = formatDate(sent, detailDateFormatter)
            val folderDisplay =
              account.knownFolders.firstOrNull { it.fullName.equals(folderFullName, ignoreCase = true) }?.displayName
                ?: ImapFolderCodec.toFolderInfo(folderFullName).displayName

            MailDetail(
              uid = uid,
              subject = decodeSubject(msg.subject),
              fromDisplay = formatAddresses(msg.from),
              toDisplay = formatAddresses(msg.getRecipients(Message.RecipientType.TO)),
              sentDateText = dateLabel,
              sentDate = localDate,
              bodyText = plainSummary,
              bodyBlocks = bodyBlocks,
              inlineImageFiles = accumulator.inlineImageFiles,
              attachments = accumulator.attachments,
              accountId = account.id,
              accountName = account.displayName,
              folderFullName = folderFullName,
              folderDisplayName = folderDisplay,
            )
          } finally {
            runCatching { folder.close(false) }
          }
        }
      }.recoverCatching { throw mapMailException(it, account) }
    }

  suspend fun downloadAttachment(
    account: MailAccount,
    folderFullName: String,
    uid: Long,
    partIndex: Int,
    destFile: File,
  ): Result<File> =
    withContext(Dispatchers.IO) {
      runCatching {
        withStore(account) { store ->
          val folder = store.getFolder(folderFullName.ifBlank { "INBOX" })
          folder.open(Folder.READ_ONLY)
          try {
            val uidFolder = folder as? UIDFolder ?: error("服务器不支持 UID 访问")
            val msg = uidFolder.getMessageByUID(uid) ?: error("找不到对应邮件")
            val fileKeyPrefix = "${account.id.hashCode()}_${folderFullName.hashCode()}_$uid"
            val accumulator = MimeContentAccumulator(filePrefix = fileKeyPrefix, inlineImageDir = destFile.parentFile)
            walkPart(msg, accumulator, captureInlineBytes = false)

            val targetPart =
              accumulator.attachmentParts.getOrNull(partIndex) ?: error("未找到指定附件")
            destFile.parentFile?.mkdirs()
            targetPart.inputStream.use { input ->
              destFile.outputStream().use { output -> input.copyTo(output) }
            }
            destFile
          } finally {
            runCatching { folder.close(false) }
          }
        }
      }.recoverCatching { throw mapMailException(it, account) }
    }

  private fun validateAccountInput(account: MailAccount): String? {
    val cleanEmail = account.email.trim()
    val cleanPwd = account.appPassword.trim()
    if (cleanEmail.isEmpty() || cleanPwd.isEmpty()) {
      return "请填写完整邮箱和授权码/专用密码"
    }
    val preset = MailProviderPreset.detectByEmail(cleanEmail)
    if (preset.unsupportedBasicAuthHint != null && account.imapHost.contains("office365", ignoreCase = true)) {
      return preset.unsupportedBasicAuthHint
    }
    return null
  }

  private fun readFoldersFromStore(store: Store): List<MailFolderInfo> {
    val rawFolders = runCatching { store.defaultFolder.list("*") }.getOrNull().orEmpty()
    val mapped =
      rawFolders.mapNotNull { folder ->
        val holdsMessages = runCatching { (folder.type and Folder.HOLDS_MESSAGES) != 0 }.getOrDefault(false)
        if (!holdsMessages) return@mapNotNull null
        ImapFolderCodec.toFolderInfo(folder.fullName)
      }
    val sorted = ImapFolderCodec.sortFolders(mapped)
    return if (sorted.isNotEmpty()) sorted else listOf(ImapFolderCodec.toFolderInfo("INBOX"))
  }

  private inline fun <T> withStore(account: MailAccount, block: (Store) -> T): T {
    val cleanHost = account.imapHost.trim()
    val props =
      Properties().apply {
        put("mail.store.protocol", "imaps")
        put("mail.imaps.host", cleanHost)
        put("mail.imaps.port", account.imapPort.toString())
        put("mail.imaps.ssl.enable", "true")
        put("mail.imaps.connectiontimeout", "15000")
        put("mail.imaps.timeout", "20000")
      }
    val session = Session.getInstance(props)
    val store = session.getStore("imaps")
    try {
      store.connect(cleanHost, account.imapPort, account.email.trim(), account.appPassword.trim())
      if (store is IMAPStore) {
        // Required by NetEase 163/126 servers to avoid "NO SELECT Unsafe Login".
        runCatching {
          store.id(mapOf("name" to "TJ Hub", "version" to "0.7.0", "vendor" to "TJ Hub"))
        }
      }
      return block(store)
    } finally {
      runCatching { store.close() }
    }
  }

  private fun walkPart(
    part: Part,
    acc: MimeContentAccumulator,
    captureInlineBytes: Boolean,
  ) {
    val disposition = runCatching { part.disposition }.getOrNull()
    val rawFileName = runCatching { part.fileName }.getOrNull()?.let(::decodeMimeWord)
    val cleanMime = runCatching { part.contentType }.getOrNull().orEmpty().substringBefore(';').trim().lowercase()
    val contentId =
      runCatching { part.getHeader("Content-ID")?.firstOrNull() }
        .getOrNull()
        ?.let(MailBodyParser::normalizeCid)
        ?.takeIf { it.isNotBlank() }
    val isImage = cleanMime.startsWith("image/") || runCatching { part.isMimeType("image/*") }.getOrDefault(false)

    // Inline images (multipart/related with Content-ID or inline disposition) belong in the body, not attachments.
    val isInlineImage =
      isImage &&
        (contentId != null || Part.INLINE.equals(disposition, ignoreCase = true))

    if (isInlineImage) {
      val key = contentId ?: "inline_${acc.inlineImageFiles.size}"
      if (captureInlineBytes && acc.inlineImageDir != null) {
        runCatching {
          acc.inlineImageDir.mkdirs()
          val ext = extensionForMime(cleanMime, rawFileName)
          val safeKey = FileOpener.sanitizeFileName(key, "img")
          val targetFile = File(acc.inlineImageDir, "${acc.filePrefix}_$safeKey.$ext")
          if (!targetFile.exists() || targetFile.length() == 0L) {
            part.inputStream.use { input ->
              targetFile.outputStream().use { output -> input.copyTo(output) }
            }
          }
          acc.inlineImageFiles[key] = targetFile.absolutePath
        }
      }
      return
    }

    val isAttachment =
      Part.ATTACHMENT.equals(disposition, ignoreCase = true) ||
        (!rawFileName.isNullOrBlank() &&
          !part.isMimeType("text/plain") &&
          !part.isMimeType("text/html") &&
          !part.isMimeType("multipart/*"))

    if (isAttachment) {
      val idx = acc.attachmentParts.size
      acc.attachmentParts.add(part)
      acc.attachments.add(
        MailAttachment(
          partIndex = idx,
          fileName = rawFileName?.ifBlank { null } ?: "附件_${idx + 1}",
          mimeType = cleanMime,
          sizeBytes = part.size.toLong(),
        )
      )
      return
    }

    when {
      part.isMimeType("multipart/*") -> {
        val multipart = runCatching { part.content as? Multipart }.getOrNull() ?: return
        for (i in 0 until multipart.count) {
          walkPart(multipart.getBodyPart(i), acc, captureInlineBytes)
        }
      }
      part.isMimeType("text/plain") -> {
        val text = runCatching { part.content?.toString() }.getOrNull().orEmpty()
        if (text.isNotBlank()) acc.plainTexts.add(text)
      }
      part.isMimeType("text/html") -> {
        val html = runCatching { part.content?.toString() }.getOrNull().orEmpty()
        if (html.isNotBlank()) acc.htmlTexts.add(html)
      }
    }
  }

  private fun extensionForMime(mime: String, fileName: String?): String {
    val fromName = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
    if (fromName.length in 2..5 && fromName.all(Char::isLetterOrDigit)) return fromName
    return when (mime) {
      "image/png" -> "png"
      "image/gif" -> "gif"
      "image/webp" -> "webp"
      else -> "jpg"
    }
  }

  private fun hasLikelyAttachment(msg: Message): Boolean {
    val contentType = runCatching { msg.contentType }.getOrNull().orEmpty().lowercase()
    return contentType.contains("multipart/mixed")
  }

  private fun formatDate(date: Date, formatter: DateTimeFormatter): Pair<LocalDate, String> {
    val zoned = Instant.ofEpochMilli(date.time).atZone(ZoneId.systemDefault())
    return zoned.toLocalDate() to zoned.format(formatter)
  }

  private fun mapMailException(t: Throwable, account: MailAccount): Throwable {
    if (t is AuthenticationFailedException) {
      val preset = MailProviderPreset.detectByEmail(account.email)
      return IllegalStateException(
        "「${account.displayName}」认证失败：${preset.passwordHint}"
      )
    }
    return t
  }

  private class MimeContentAccumulator(
    val filePrefix: String,
    val inlineImageDir: File?,
  ) {
    val plainTexts = mutableListOf<String>()
    val htmlTexts = mutableListOf<String>()
    val inlineImageFiles = LinkedHashMap<String, String>()
    val attachments = mutableListOf<MailAttachment>()
    val attachmentParts = mutableListOf<Part>()
  }

  companion object {
    fun decodeSubject(raw: String?): String {
      val clean = raw?.trim().orEmpty()
      if (clean.isEmpty()) return "（无主题）"
      return decodeMimeWord(clean).ifBlank { "（无主题）" }
    }

    fun formatAddresses(addresses: Array<Address>?): String {
      if (addresses.isNullOrEmpty()) return "未知发件人"
      return addresses.joinToString(", ") { addr ->
        if (addr is InternetAddress) {
          val personal = addr.personal?.let(::decodeMimeWord)?.trim().orEmpty()
          if (personal.isNotEmpty()) "$personal <${addr.address}>" else addr.address ?: addr.toString()
        } else {
          addr.toString()
        }
      }
    }

    private fun decodeMimeWord(text: String): String =
      runCatching { MimeUtility.decodeText(text) }.getOrDefault(text)
  }
}
