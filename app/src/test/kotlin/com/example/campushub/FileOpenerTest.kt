package com.example.campushub

import com.example.campushub.util.FileOpener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileOpenerTest {

  @Test
  fun isImageFile_recognizesCommonExtensionsAndMimeTypes() {
    assertTrue(FileOpener.isImageFile("notice_banner.PNG"))
    assertTrue(FileOpener.isImageFile("photo.jpg"))
    assertTrue(FileOpener.isImageFile("scan.webp"))
    assertTrue(FileOpener.isImageFile("inline_image", "image/jpeg"))

    assertFalse(FileOpener.isImageFile("schedule.pdf", "application/pdf"))
    assertFalse(FileOpener.isImageFile("homework.docx"))
  }

  @Test
  fun sanitizeFileName_replacesIllegalPathCharacters() {
    assertEquals("a_b_c_d.pdf", FileOpener.sanitizeFileName("a/b:c*d.pdf"))
    assertEquals("fallback", FileOpener.sanitizeFileName("   ", "fallback"))
    assertEquals("Download/TJ Hub", FileOpener.PUBLIC_DISPLAY_DIR)
  }

  @Test
  fun sanitizeFolderSegment_andBuildRelativeDownloadDir() {
    assertEquals("信号与系统_ 实验 1", FileOpener.sanitizeFolderSegment("  信号与系统:  实验\n1.. "))
    assertEquals("", FileOpener.sanitizeFolderSegment(".."))
    assertEquals(
      "TJ Hub/Canvas/微波工程与天线设计",
      FileOpener.buildRelativeDownloadDir(listOf("Canvas", "微波工程与天线设计")),
    )
    assertEquals(
      "TJ Hub/教务通知",
      FileOpener.buildRelativeDownloadDir(listOf("  ", "教务通知")),
    )
  }

  @Test
  fun extractFileNameFromContentDisposition_parsesRfc5987AndQuotedWithPlus() {
    val utf8Header =
      "attachment; filename=\"fallback.pdf\"; filename*=UTF-8''%E7%AC%AC%E4%B8%80%E7%AB%A0%2B%E8%AF%BE%E4%BB%B6.pdf"
    assertEquals("第一章+课件.pdf", FileOpener.extractFileNameFromContentDisposition(utf8Header))

    val quotedHeader = "attachment; filename=\"Homework+1.docx\""
    assertEquals("Homework+1.docx", FileOpener.extractFileNameFromContentDisposition(quotedHeader))

    val encodedQuoted = "inline; filename=\"%E5%AE%9E%E9%AA%8C%E6%8A%A5%E5%91%8A.pptx\""
    assertEquals("实验报告.pptx", FileOpener.extractFileNameFromContentDisposition(encodedQuoted))
  }

  @Test
  fun extractFileNameFromUrl_handlesQueryParamsAndRejectsGenericDownload() {
    val canvasGenericUrl = "https://canvas.tongji.edu.cn/courses/12345/files/67890/download?download_frd=1"
    assertNull(FileOpener.extractFileNameFromUrl(canvasGenericUrl))

    val s3RedirectUrl =
      "https://oss.example.com/blob/abc123?response-content-disposition=" +
        "attachment%3B%20filename%2A%3DUTF-8%27%27%25E8%25AE%25B2%25E4%25B9%2589%25E5%25AE%258C%25E6%2595%25B4%25E7%2589%2588.pdf"
    assertEquals("讲义完整版.pdf", FileOpener.extractFileNameFromUrl(s3RedirectUrl))

    val directFileUrl = "https://1.tongji.edu.cn/files/%E9%80%9A%E7%9F%A5%E9%99%84%E4%BB%B6.docx?token=1"
    assertEquals("通知附件.docx", FileOpener.extractFileNameFromUrl(directFileUrl))
  }

  @Test
  fun resolveDownloadFileName_avoidsGenericNamesAppliesLocationPrefixAndInfersExt() {
    // Rejects listener's download.pdf and picks server RFC 5987 filename + adds location tag
    val fromServer =
      FileOpener.resolveDownloadFileName(
        responseContentDisposition = "attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95%E8%AF%BE%E4%BB%B6.pdf",
        listenerContentDisposition = "attachment; filename=\"download.pdf\"",
        originalUrl = "https://canvas.tongji.edu.cn/courses/101/files/999/download?download_frd=1",
        mimeType = "application/pdf",
        locationTag = "课件",
      )
    assertEquals("【课件】测试课件.pdf", fromServer)

    // Falls back to fallbackBaseName + inferred MIME extension when both CD and URL are generic
    val fromFallback =
      FileOpener.resolveDownloadFileName(
        listenerContentDisposition = "attachment; filename=\"download (1).bin\"",
        originalUrl = "https://canvas.tongji.edu.cn/courses/101/submissions/55/download",
        mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        locationTag = "作业",
        fallbackBaseName = "第一次实验作业",
      )
    assertEquals("【作业】第一次实验作业.docx", fromFallback)

    // Never double-prefixes 【...】
    val alreadyTagged =
      FileOpener.resolveDownloadFileName(
        preferredName = "【通知】选课指南.pdf",
        locationTag = "通知",
      )
    assertEquals("【通知】选课指南.pdf", alreadyTagged)
  }

  @Test
  fun resolveCanvasWebDownloadContext_identifiesCourseAndLocation() {
    val coursesById = mapOf(88421L to "微波工程与天线设计")

    val byCourseId =
      FileOpener.resolveCanvasWebDownloadContext(
        downloadUrl = "https://canvas.tongji.edu.cn/courses/88421/files/555/download?download_frd=1",
        pageUrl = "https://canvas.tongji.edu.cn/courses/88421/assignments/777",
        pageTitle = "实验二报告: 微波工程与天线设计",
        coursesById = coursesById,
      )
    assertEquals(listOf("Canvas", "微波工程与天线设计"), byCourseId.subFolderSegments)
    assertEquals("作业", byCourseId.locationTag)
    assertEquals("实验二报告", byCourseId.fallbackBaseName)

    val byTitleFallback =
      FileOpener.resolveCanvasWebDownloadContext(
        downloadUrl = "https://cdn.example.com/download",
        pageUrl = "https://canvas.tongji.edu.cn/courses/99999/modules",
        pageTitle = "第3周讲义：半导体物理",
        coursesById = coursesById,
      )
    assertEquals(listOf("Canvas", "半导体物理"), byTitleFallback.subFolderSegments)
    assertEquals("章节", byTitleFallback.locationTag)
    assertEquals("第3周讲义", byTitleFallback.fallbackBaseName)
  }
}
