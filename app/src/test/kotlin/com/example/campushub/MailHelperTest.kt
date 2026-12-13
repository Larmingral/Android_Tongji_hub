package com.example.campushub

import com.example.campushub.data.mail.ImapFolderCodec
import com.example.campushub.data.mail.ImapMailClient
import com.example.campushub.data.mail.MailAccount
import com.example.campushub.data.mail.MailConfigStore
import com.example.campushub.data.mail.MailHeader
import com.example.campushub.data.mail.MailProviderPreset
import com.example.campushub.util.HtmlTextCleaner
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailHelperTest {

  @Test
  fun htmlTextCleaner_stripsScriptsAndFormatsParagraphs() {
    val html =
      """
      <html><head><style>.x{color:red}</style></head>
      <body>
        <div>同济大学教务处通知：</div>
        <p>请于&nbsp;11月25日&lt;周三&gt;前完成选课确认。</p>
        <ul><li>步骤一</li><li>步骤二</li></ul>
      </body></html>
      """.trimIndent()

    val clean = HtmlTextCleaner.toReadableText(html)
    assertTrue(clean.contains("同济大学教务处通知："))
    assertTrue(clean.contains("11月25日<周三>前完成选课确认。"))
    assertTrue(clean.contains("• 步骤一"))
  }

  @Test
  fun formatFileSize_handlesBytesKbMb() {
    assertEquals("未知大小", HtmlTextCleaner.formatFileSize(0))
    assertEquals("1.5 KB", HtmlTextCleaner.formatFileSize(1536))
    assertEquals("2.00 MB", HtmlTextCleaner.formatFileSize(2 * 1024 * 1024))
  }

  @Test
  fun decodeSubject_handlesBlankSubject() {
    assertEquals("（无主题）", ImapMailClient.decodeSubject("  "))
    assertEquals("关于期末考试安排", ImapMailClient.decodeSubject("关于期末考试安排"))
  }

  @Test
  fun imapFolderCodec_decodesModifiedUtf7StripsQqPrefixAndSorts() {
    assertEquals("Q&A", ImapFolderCodec.decodeModifiedUtf7("Q&-A"))
    // "其他文件夹/账单" encoded in RFC 3501 modified UTF-7: &UXZO1mWHTvZZOQ-/&jSZTVQ-
    val decoded = ImapFolderCodec.decodeModifiedUtf7("&UXZO1mWHTvZZOQ-/&jSZTVQ-")
    assertEquals("其他文件夹/账单", decoded)

    val customFolder = ImapFolderCodec.toFolderInfo("&UXZO1mWHTvZZOQ-/&jSZTVQ-")
    assertEquals("账单", customFolder.displayName)
    assertEquals(false, customFolder.isSystemTrashOrSent)

    val inbox = ImapFolderCodec.toFolderInfo("INBOX")
    val sent = ImapFolderCodec.toFolderInfo("Sent Messages")
    val sorted = ImapFolderCodec.sortFolders(listOf(sent, customFolder, inbox))
    assertEquals(listOf("收件箱", "账单", "已发送"), sorted.map { it.displayName })
  }

  @Test
  fun mailProviderPreset_detectsDomainsAndWarnsOnOutlookBasicAuth() {
    assertEquals("imap.tongji.edu.cn", MailProviderPreset.detectByEmail("2300001@tongji.edu.cn").imapHost)
    assertEquals("imap.qq.com", MailProviderPreset.detectByEmail("demo@qq.com").imapHost)
    assertEquals("imap.qq.com", MailProviderPreset.detectByEmail("demo@foxmail.com").imapHost)
    assertEquals("imap.163.com", MailProviderPreset.detectByEmail("demo@163.com").imapHost)
    assertEquals("imap.gmail.com", MailProviderPreset.detectByEmail("demo@gmail.com").imapHost)

    assertNull(MailProviderPreset.detectByEmail("demo@qq.com").unsupportedBasicAuthHint)
    assertNotNull(MailProviderPreset.detectByEmail("user@outlook.com").unsupportedBasicAuthHint)
    assertNotNull(MailProviderPreset.detectByEmail("user@hotmail.com").unsupportedBasicAuthHint)
  }

  @Test
  fun resolveInitialScope_remembersLastValidScopeAndHandlesSingleOrRemovedAccounts() {
    val tongji = MailAccount("acc_tj", "同济", "a@tongji.edu.cn", "p1", "imap.tongji.edu.cn")
    val qq = MailAccount("acc_qq", "QQ", "b@qq.com", "p2", "imap.qq.com")

    assertEquals(MailConfigStore.SCOPE_ALL, MailConfigStore.resolveInitialScope(emptyList(), "acc_qq"))
    assertEquals("acc_tj", MailConfigStore.resolveInitialScope(listOf(tongji), MailConfigStore.SCOPE_ALL))
    assertEquals("acc_qq", MailConfigStore.resolveInitialScope(listOf(tongji, qq), "acc_qq"))
    assertEquals(MailConfigStore.SCOPE_ALL, MailConfigStore.resolveInitialScope(listOf(tongji, qq), MailConfigStore.SCOPE_ALL))
    assertEquals(MailConfigStore.SCOPE_ALL, MailConfigStore.resolveInitialScope(listOf(tongji, qq), "deleted_id"))
  }

  @Test
  fun mailHeader_stableKeySeparatesSameUidAcrossAccountsAndFolders() {
    val h1 = MailHeader(100L, "Subj", "From", "12/13 10:00", LocalDate.of(2026, 12, 13), true, false, accountId = "tj", folderFullName = "INBOX")
    val h2 = MailHeader(100L, "Subj", "From", "12/13 10:00", LocalDate.of(2026, 12, 13), true, false, accountId = "qq", folderFullName = "INBOX")
    val h3 = MailHeader(100L, "Subj", "From", "12/13 10:00", LocalDate.of(2026, 12, 13), true, false, accountId = "qq", folderFullName = "Bills")

    assertNotEquals(h1.stableKey, h2.stableKey)
    assertNotEquals(h2.stableKey, h3.stableKey)
  }
}
