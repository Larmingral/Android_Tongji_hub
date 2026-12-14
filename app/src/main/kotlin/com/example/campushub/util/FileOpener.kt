package com.example.campushub.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class SavedDownload(
  val uri: Uri,
  val displayPath: String,
  val fileName: String,
  val mimeType: String,
)

data class CanvasDownloadContext(
  val subFolderSegments: List<String>,
  val locationTag: String,
  val fallbackBaseName: String?,
)

object FileOpener {

  const val PUBLIC_SUBFOLDER = "TJ Hub"
  const val PUBLIC_DISPLAY_DIR = "Download/$PUBLIC_SUBFOLDER"

  private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif")
  private val GENERIC_DOWNLOAD_PATTERN = Regex("^download(?:\\s*\\(\\d+\\))?$")
  private val GENERIC_STEMS =
    setOf(
      "download",
      "downloadfile",
      "file",
      "files",
      "attachment",
      "getfile",
      "preview",
      "view",
      "index",
      "webview_download",
      "notice_attachment",
      "canvas_file",
      "download_file",
      "mail_attachment",
      "image",
    )
  private val CANVAS_COURSE_ID_REGEX = Regex("/courses/(\\d+)", RegexOption.IGNORE_CASE)
  private val CANVAS_GENERIC_TITLE_WORDS =
    setOf(
      "canvas",
      "控制面板",
      "dashboard",
      "主页",
      "home",
      "文件",
      "files",
      "作业",
      "assignments",
      "模块",
      "modules",
      "公告",
      "announcements",
      "讨论",
      "discussions",
      "测验",
      "quizzes",
      "成绩",
      "grades",
      "同济大学",
      "tongji",
      "登录",
      "login",
    )
  private val MIME_TO_EXT =
    mapOf(
      "application/pdf" to "pdf",
      "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
      "application/msword" to "doc",
      "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
      "application/vnd.ms-powerpoint" to "ppt",
      "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
      "application/vnd.ms-excel" to "xls",
      "application/zip" to "zip",
      "application/x-zip-compressed" to "zip",
      "application/x-rar-compressed" to "rar",
      "application/vnd.rar" to "rar",
      "application/x-7z-compressed" to "7z",
      "text/plain" to "txt",
      "text/csv" to "csv",
      "text/html" to "html",
      "image/png" to "png",
      "image/jpeg" to "jpg",
      "image/jpg" to "jpg",
      "image/webp" to "webp",
      "image/gif" to "gif",
      "image/bmp" to "bmp",
      "video/mp4" to "mp4",
      "audio/mpeg" to "mp3",
      "application/vnd.android.package-archive" to "apk",
    )
  private val RFC5987_FILENAME_REGEX =
    Regex("(?i)filename\\*\\s*=\\s*(?:([^']*)'[^']*')?([^;\\r\\n]+)")
  private val QUOTED_FILENAME_REGEX =
    Regex("(?i)(?:^|[;\\s])filename\\s*=\\s*\"([^\"]+)\"")
  private val TOKEN_FILENAME_REGEX =
    Regex("(?i)(?:^|[;\\s])filename\\s*=\\s*([^;\\r\\n\"]+)")
  private val PERCENT_ENCODED_REGEX = Regex("%[0-9a-fA-F]{2}")
  private val TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

  fun downloadsDir(context: Context): File =
    File(context.cacheDir, "downloads").apply { mkdirs() }

  fun sanitizeFileName(raw: String, fallback: String = "attachment"): String {
    val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
    return cleaned.ifEmpty { fallback }
  }

  fun sanitizeFolderSegment(raw: String, maxLen: Int = 48): String {
    val collapsed =
      raw.trim()
        .replace(Regex("\\s+"), " ")
        .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
        .trim('.', ' ')
    if (collapsed.isEmpty() || collapsed == "." || collapsed == "..") return ""
    return collapsed.take(maxLen).trim('.', ' ')
  }

  fun buildRelativeDownloadDir(subFolderSegments: List<String> = emptyList()): String =
    (listOf(PUBLIC_SUBFOLDER) + subFolderSegments.map { sanitizeFolderSegment(it) }.filter { it.isNotBlank() })
      .joinToString("/")

  fun extractFileNameFromContentDisposition(header: String?): String? {
    if (header.isNullOrBlank()) return null
    val rfc5987 = RFC5987_FILENAME_REGEX.find(header)
    if (rfc5987 != null) {
      val charsetName = rfc5987.groupValues[1].trim().ifBlank { "UTF-8" }
      val encodedValue = rfc5987.groupValues[2].trim().trim('"')
      val decoded =
        runCatching {
          val charset = runCatching { java.nio.charset.Charset.forName(charsetName) }.getOrDefault(StandardCharsets.UTF_8)
          URLDecoder.decode(encodedValue.replace("+", "%2B"), charset.name())
        }.getOrNull()
      val candidate = cleanRawFileName(decoded)
      if (candidate != null) return candidate
    }

    val quoted = QUOTED_FILENAME_REGEX.find(header)?.groupValues?.getOrNull(1)
    if (!quoted.isNullOrBlank()) {
      val decoded = decodePercentIfPresent(quoted)
      val candidate = cleanRawFileName(decoded)
      if (candidate != null) return candidate
    }

    val token = TOKEN_FILENAME_REGEX.find(header)?.groupValues?.getOrNull(1)
    if (!token.isNullOrBlank()) {
      val decoded = decodePercentIfPresent(token.trim())
      val candidate = cleanRawFileName(decoded)
      if (candidate != null) return candidate
    }

    return null
  }

  fun isGenericFileName(name: String): Boolean {
    val clean = name.trim().substringAfterLast('/').substringAfterLast('\\')
    if (clean.isBlank()) return true
    val dotIdx = clean.lastIndexOf('.')
    val stem = (if (dotIdx > 0) clean.substring(0, dotIdx) else clean).trim().lowercase()
    if (stem.isBlank()) return true
    return GENERIC_DOWNLOAD_PATTERN.matches(stem) || stem in GENERIC_STEMS
  }

  fun extractFileNameFromUrl(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val rawQuery = uri.rawQuery
    if (!rawQuery.isNullOrBlank()) {
      val queryMap = linkedMapOf<String, String>()
      for (pair in rawQuery.split('&')) {
        if (pair.isBlank()) continue
        val eqIdx = pair.indexOf('=')
        val key =
          if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
        val value =
          if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
        val decodedKey =
          runCatching { URLDecoder.decode(key, StandardCharsets.UTF_8.name()) }.getOrDefault(key)
        val decodedVal =
          runCatching { URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(value)
        queryMap[decodedKey.lowercase()] = decodedVal
      }

      queryMap["response-content-disposition"]?.let { rcd ->
        extractFileNameFromContentDisposition(rcd)?.let { name ->
          if (!isGenericFileName(name)) return name
        }
      }

      for (paramKey in listOf("filename", "attname", "name")) {
        val valName = cleanRawFileName(queryMap[paramKey])
        if (valName != null && !isGenericFileName(valName)) return valName
      }
    }

    val rawPath = uri.rawPath.orEmpty().trimEnd('/')
    if (rawPath.isBlank()) return null
    val lastSegRaw = rawPath.substringAfterLast('/')
    val decodedSeg =
      runCatching {
        URLDecoder.decode(lastSegRaw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
      }.getOrDefault(lastSegRaw)
    val cleaned = cleanRawFileName(decodedSeg) ?: return null
    return if (!isGenericFileName(cleaned)) cleaned else null
  }

  fun inferExtensionFromMimeType(mimeType: String?): String? {
    val clean = mimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
    if (clean == "application/octet-stream") return null
    MIME_TO_EXT[clean]?.let { return it }
    return runCatching { MimeTypeMap.getSingleton()?.getExtensionFromMimeType(clean) }
      .getOrNull()
      ?.takeIf { it.isNotBlank() }
  }

  fun resolveDownloadFileName(
    preferredName: String? = null,
    responseContentDisposition: String? = null,
    listenerContentDisposition: String? = null,
    finalUrl: String? = null,
    originalUrl: String? = null,
    mimeType: String? = null,
    locationTag: String? = null,
    fallbackBaseName: String? = null,
  ): String {
    val candidates =
      listOfNotNull(
        cleanRawFileName(preferredName),
        extractFileNameFromContentDisposition(responseContentDisposition),
        extractFileNameFromContentDisposition(listenerContentDisposition),
        extractFileNameFromUrl(finalUrl),
        extractFileNameFromUrl(originalUrl),
      )

    var baseChoice = candidates.firstOrNull { !isGenericFileName(it) }
    if (baseChoice == null) {
      val fallbackClean =
        fallbackBaseName
          ?.let { sanitizeFolderSegment(it, 36) }
          ?.takeIf { it.isNotBlank() && !isGenericFileName(it) }
      baseChoice = fallbackClean ?: "文件_${LocalDateTime.now().format(TIMESTAMP_FORMATTER)}"
    }

    val withExt = ensureFileExtension(baseChoice, mimeType)
    val finalWithPrefix =
      if (!locationTag.isNullOrBlank()) {
        val cleanTag = sanitizeFolderSegment(locationTag, 16)
        if (cleanTag.isNotBlank() && !withExt.startsWith("【")) {
          "【$cleanTag】$withExt"
        } else {
          withExt
        }
      } else {
        withExt
      }

    return sanitizeFileName(finalWithPrefix, "download_file")
  }

  fun resolveCanvasWebDownloadContext(
    downloadUrl: String,
    pageUrl: String?,
    pageTitle: String?,
    coursesById: Map<Long, String>,
  ): CanvasDownloadContext {
    val courseId =
      extractCourseId(downloadUrl) ?: pageUrl?.let(::extractCourseId)
    var courseName = courseId?.let { coursesById[it] }?.let { sanitizeFolderSegment(it) }?.ifBlank { null }
    var fallbackBaseName: String? = null

    if (!pageTitle.isNullOrBlank()) {
      val segments =
        pageTitle.split(':', '：')
          .map { it.trim() }
          .filter { seg -> seg.isNotBlank() && seg.lowercase() !in CANVAS_GENERIC_TITLE_WORDS }
      if (courseName == null && segments.size >= 2) {
        courseName = sanitizeFolderSegment(segments.last()).ifBlank { null }
      }
      if (segments.isNotEmpty()) {
        val firstSeg = sanitizeFolderSegment(segments.first(), 36).ifBlank { null }
        if (firstSeg != null && firstSeg != courseName) {
          fallbackBaseName = firstSeg
        }
      }
    }

    val combinedUrl = "${downloadUrl.lowercase()} ${pageUrl.orEmpty().lowercase()}"
    val locationTag =
      when {
        combinedUrl.contains("/submissions") || combinedUrl.contains("/assignments") -> "作业"
        combinedUrl.contains("/announcements") || combinedUrl.contains("/discussion_topics") -> "公告"
        combinedUrl.contains("/quizzes") -> "测验"
        combinedUrl.contains("/modules") -> "章节"
        combinedUrl.contains("/files") -> "课件"
        else -> "网页"
      }

    val folderSegments =
      if (courseName != null) listOf("Canvas", courseName) else listOf("Canvas")

    return CanvasDownloadContext(
      subFolderSegments = folderSegments,
      locationTag = locationTag,
      fallbackBaseName = fallbackBaseName,
    )
  }

  private fun extractCourseId(url: String): Long? =
    CANVAS_COURSE_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

  private fun ensureFileExtension(name: String, mimeType: String?): String {
    val dotIdx = name.lastIndexOf('.')
    val existingExt =
      if (dotIdx > 0 && dotIdx < name.length - 1) name.substring(dotIdx + 1) else ""
    val hasValidExt =
      existingExt.length in 1..10 && existingExt.all { it.isLetterOrDigit() }
    if (hasValidExt) return name
    val inferred = inferExtensionFromMimeType(mimeType) ?: return name
    return "$name.$inferred"
  }

  private fun cleanRawFileName(raw: String?): String? {
    val stripped = raw?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')?.trim().orEmpty()
    return stripped.ifBlank { null }
  }

  private fun decodePercentIfPresent(raw: String): String {
    if (!PERCENT_ENCODED_REGEX.containsMatchIn(raw)) return raw
    return runCatching {
      URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(raw)
  }

  fun isImageFile(fileName: String, explicitMimeType: String? = null): Boolean {
    if (explicitMimeType?.startsWith("image/", ignoreCase = true) == true) return true
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return ext in IMAGE_EXTENSIONS
  }

  fun resolveMimeType(fileName: String, explicitMimeType: String? = null): String {
    val cleanExplicit =
      explicitMimeType?.substringBefore(';')?.trim()?.takeIf {
        it.isNotBlank() && it != "application/octet-stream"
      }
    if (cleanExplicit != null) return cleanExplicit
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
      ?: "application/octet-stream"
  }

  fun saveFileToPublicDownloads(
    context: Context,
    sourceFile: File,
    desiredFileName: String = sourceFile.name,
    explicitMimeType: String? = null,
    subFolderSegments: List<String> = emptyList(),
  ): Result<SavedDownload> =
    runCatching {
      if (!sourceFile.exists() || sourceFile.length() <= 0L) {
        throw IOException("文件不存在或为空")
      }
      val safeName = sanitizeFileName(desiredFileName, "download_file")
      val resolvedMime = resolveMimeType(safeName, explicitMimeType)
      val relativeSubDir = buildRelativeDownloadDir(subFolderSegments)

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveViaMediaStoreDownloads(context, sourceFile, safeName, resolvedMime, relativeSubDir)
      } else {
        saveLegacyPublicDownload(context, sourceFile, safeName, resolvedMime, relativeSubDir)
      }
    }

  fun saveBytesToPublicDownloads(
    context: Context,
    bytes: ByteArray,
    desiredFileName: String,
    explicitMimeType: String? = null,
    subFolderSegments: List<String> = emptyList(),
  ): Result<SavedDownload> =
    runCatching {
      if (bytes.isEmpty()) throw IOException("文件内容为空")
      val safeName = sanitizeFileName(desiredFileName, "download_file")
      val temp = File(downloadsDir(context), "tmp_${System.nanoTime()}_$safeName")
      try {
        temp.writeBytes(bytes)
        saveFileToPublicDownloads(
          context = context,
          sourceFile = temp,
          desiredFileName = safeName,
          explicitMimeType = explicitMimeType,
          subFolderSegments = subFolderSegments,
        ).getOrThrow()
      } finally {
        temp.delete()
      }
    }

  private fun saveViaMediaStoreDownloads(
    context: Context,
    sourceFile: File,
    safeName: String,
    mimeType: String,
    relativeSubDir: String,
  ): SavedDownload {
    val resolver = context.contentResolver
    val values =
      ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(
          MediaStore.MediaColumns.RELATIVE_PATH,
          "${Environment.DIRECTORY_DOWNLOADS}/$relativeSubDir",
        )
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }

    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val itemUri =
      resolver.insert(collection, values)
        ?: throw IOException("无法在系统 Download 目录创建文件")

    try {
      val outStream =
        resolver.openOutputStream(itemUri) ?: throw IOException("无法写入系统 Download 目录")
      outStream.use { output ->
        sourceFile.inputStream().use { input -> input.copyTo(output) }
        output.flush()
      }

      val doneValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
      resolver.update(itemUri, doneValues, null, null)

      val actualName =
        resolver.query(itemUri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
          ?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
          }
          ?.takeIf { it.isNotBlank() }
          ?: safeName

      return SavedDownload(
        uri = itemUri,
        displayPath = "Download/$relativeSubDir/$actualName",
        fileName = actualName,
        mimeType = mimeType,
      )
    } catch (t: Throwable) {
      runCatching { resolver.delete(itemUri, null, null) }
      throw t
    }
  }

  private fun saveLegacyPublicDownload(
    context: Context,
    sourceFile: File,
    safeName: String,
    mimeType: String,
    relativeSubDir: String,
  ): SavedDownload {
    @Suppress("DEPRECATION")
    val publicRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val publicSubDir = File(publicRoot, relativeSubDir)
    val targetDir =
      if ((publicSubDir.exists() || publicSubDir.mkdirs()) && publicSubDir.canWrite()) {
        publicSubDir
      } else {
        File(
          context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: downloadsDir(context),
          relativeSubDir,
        ).apply { mkdirs() }
      }

    val destFile = resolveUniqueFile(targetDir, safeName)
    sourceFile.copyTo(destFile, overwrite = true)

    val uri =
      runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
      }.getOrElse { Uri.fromFile(destFile) }

    val displayPath =
      if (targetDir == publicSubDir) "Download/$relativeSubDir/${destFile.name}"
      else destFile.absolutePath

    return SavedDownload(
      uri = uri,
      displayPath = displayPath,
      fileName = destFile.name,
      mimeType = mimeType,
    )
  }

  private fun resolveUniqueFile(dir: File, fileName: String): File {
    val first = File(dir, fileName)
    if (!first.exists()) return first
    val dotIdx = fileName.lastIndexOf('.')
    val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
    val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
    var idx = 1
    while (idx < 1000) {
      val candidate = File(dir, "$base ($idx)$ext")
      if (!candidate.exists()) return candidate
      idx++
    }
    return File(dir, "${base}_${System.currentTimeMillis()}$ext")
  }

  fun openUri(context: Context, uri: Uri, explicitMimeType: String? = null): Result<Unit> =
    runCatching {
      val resolvedMime =
        explicitMimeType?.substringBefore(';')?.trim()?.takeIf {
          it.isNotBlank() && it != "application/octet-stream"
        } ?: "*/*"

      val intent =
        Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, resolvedMime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(Intent.createChooser(intent, "选择打开方式"))
    }

  fun openFile(context: Context, file: File, explicitMimeType: String? = null): Result<Unit> {
    return runCatching {
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val resolvedMime =
        resolveMimeType(file.name, explicitMimeType).let {
          if (it == "application/octet-stream") "*/*" else it
        }
      openUri(context, uri, resolvedMime).getOrThrow()
    }
  }
}
