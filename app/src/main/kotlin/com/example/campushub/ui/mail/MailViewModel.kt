package com.example.campushub.ui.mail

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.campushub.data.local.CalendarEvent
import com.example.campushub.data.local.CalendarRepository
import com.example.campushub.data.local.EventCategory
import com.example.campushub.data.local.EventSource
import com.example.campushub.data.mail.ImapMailClient
import com.example.campushub.data.mail.MailAccount
import com.example.campushub.data.mail.MailAttachment
import com.example.campushub.data.mail.MailConfigStore
import com.example.campushub.data.mail.MailDetail
import com.example.campushub.data.mail.MailFolderInfo
import com.example.campushub.data.mail.MailHeader
import com.example.campushub.data.mail.MailProviderPreset
import com.example.campushub.ui.common.ImagePreviewPayload
import com.example.campushub.util.FileOpener
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MailUiState(
  val accounts: List<MailAccount> = emptyList(),
  val selectedScope: String = MailConfigStore.SCOPE_ALL,
  val selectedFolderFilter: String? = null,
  val isLoadingList: Boolean = false,
  val isLoadingDetail: Boolean = false,
  val isOpeningAttachment: Boolean = false,
  val isSavingAccount: Boolean = false,
  val isLoadingFolders: Boolean = false,
  val messages: List<MailHeader> = emptyList(),
  val selectedDetail: MailDetail? = null,
  val errorMessage: String? = null,
  val accountEditorError: String? = null,
  val statusMessage: String? = null,
  val previewImage: ImagePreviewPayload? = null,
  val showAccountsDialog: Boolean = false,
  val showAccountEditor: Boolean = false,
  val editingAccount: MailAccount? = null,
  val accountEditorPresetKey: String? = null,
  val folderPickerAccountId: String? = null,
) {
  val isShowingDetail: Boolean
    get() = selectedDetail != null || isLoadingDetail

  val activeSingleAccount: MailAccount?
    get() = accounts.firstOrNull { it.id == selectedScope }

  val folderPickerAccount: MailAccount?
    get() = accounts.firstOrNull { it.id == folderPickerAccountId }
}

class MailViewModel(
  private val configStore: MailConfigStore,
  private val mailClient: ImapMailClient,
  private val calendarRepository: CalendarRepository,
) : ViewModel() {

  private val initialAccounts = configStore.loadAccounts()
  private val initialScope =
    MailConfigStore.resolveInitialScope(initialAccounts, configStore.loadLastScope())

  private val _uiState =
    MutableStateFlow(
      MailUiState(
        accounts = initialAccounts,
        selectedScope = initialScope,
      )
    )
  val uiState: StateFlow<MailUiState> = _uiState.asStateFlow()

  private var refreshJob: Job? = null

  init {
    if (initialAccounts.isNotEmpty()) {
      configStore.saveLastScope(initialScope)
      refreshCurrentView()
    }
  }

  fun selectScope(scope: String) {
    val state = _uiState.value
    val resolved = MailConfigStore.resolveInitialScope(state.accounts, scope)
    if (state.selectedScope == resolved && state.selectedFolderFilter == null) return
    configStore.saveLastScope(resolved)
    _uiState.update {
      it.copy(
        selectedScope = resolved,
        selectedFolderFilter = null,
        errorMessage = null,
      )
    }
    refreshCurrentView()
  }

  fun selectFolderFilter(folderFullName: String?) {
    if (_uiState.value.selectedScope == MailConfigStore.SCOPE_ALL) return
    _uiState.update {
      it.copy(selectedFolderFilter = folderFullName, errorMessage = null)
    }
    refreshCurrentView()
  }

  fun refreshCurrentView() {
    val state = _uiState.value
    if (state.accounts.isEmpty()) {
      _uiState.update { it.copy(messages = emptyList(), isLoadingList = false) }
      return
    }

    refreshJob?.cancel()
    refreshJob =
      viewModelScope.launch {
        _uiState.update { it.copy(isLoadingList = true, errorMessage = null) }
        val scope = _uiState.value.selectedScope
        val currentAccounts = _uiState.value.accounts

        if (scope == MailConfigStore.SCOPE_ALL) {
          val results =
            coroutineScope {
              currentAccounts
                .map { account ->
                  async {
                    val folders = account.enabledFolders.ifEmpty { listOf("INBOX") }
                    account to
                      mailClient.fetchAccountMessages(
                        account = account,
                        folderFullNames = folders,
                        perFolderLimit = 20,
                        alsoListFolders = account.knownFolders.isEmpty(),
                      )
                  }
                }
                .awaitAll()
            }

          val mergedHeaders = mutableListOf<MailHeader>()
          val failures = mutableListOf<String>()
          val discoveredFoldersByAccount = HashMap<String, List<MailFolderInfo>>()

          for ((account, res) in results) {
            res.fold(
              onSuccess = { fetched ->
                mergedHeaders.addAll(fetched.headers)
                if (!fetched.folders.isNullOrEmpty()) {
                  discoveredFoldersByAccount[account.id] = fetched.folders
                }
              },
              onFailure = { err ->
                failures.add("${account.displayName}（${err.message ?: "连接失败"}）")
              },
            )
          }

          val updatedAccounts = persistDiscoveredFolders(discoveredFoldersByAccount)
          val sorted = mergedHeaders.sortedByDescending { it.sentEpochMillis }
          _uiState.update {
            it.copy(
              accounts = updatedAccounts,
              isLoadingList = false,
              messages = sorted,
              errorMessage =
                if (failures.isNotEmpty() && sorted.isEmpty()) failures.joinToString("\n")
                else if (failures.isNotEmpty()) "部分邮箱同步失败：${failures.joinToString("；")}"
                else null,
            )
          }
        } else {
          val account = currentAccounts.firstOrNull { it.id == scope }
          if (account == null) {
            selectScope(MailConfigStore.SCOPE_ALL)
            return@launch
          }

          val folderFilter = _uiState.value.selectedFolderFilter
          val targetFolders =
            if (!folderFilter.isNullOrBlank()) listOf(folderFilter)
            else account.enabledFolders.ifEmpty { listOf("INBOX") }
          val limit = if (!folderFilter.isNullOrBlank() || targetFolders.size == 1) 30 else 20

          mailClient
            .fetchAccountMessages(
              account = account,
              folderFullNames = targetFolders,
              perFolderLimit = limit,
              alsoListFolders = account.knownFolders.isEmpty(),
            )
            .fold(
              onSuccess = { fetched ->
                val updatedAccounts =
                  if (!fetched.folders.isNullOrEmpty()) {
                    persistDiscoveredFolders(mapOf(account.id to fetched.folders))
                  } else {
                    _uiState.value.accounts
                  }
                _uiState.update {
                  it.copy(
                    accounts = updatedAccounts,
                    isLoadingList = false,
                    messages = fetched.headers,
                    errorMessage = null,
                  )
                }
              },
              onFailure = { err ->
                _uiState.update {
                  it.copy(
                    isLoadingList = false,
                    errorMessage = err.message ?: "连接「${account.displayName}」失败",
                  )
                }
              },
            )
        }
      }
  }

  private fun persistDiscoveredFolders(byId: Map<String, List<MailFolderInfo>>): List<MailAccount> {
    if (byId.isEmpty()) return _uiState.value.accounts
    val current = configStore.loadAccounts()
    val updated =
      current.map { acc ->
        val folders = byId[acc.id]
        if (folders != null) acc.copy(knownFolders = folders) else acc
      }
    configStore.saveAccounts(updated)
    return updated
  }

  fun openAccountsDialog() {
    _uiState.update { it.copy(showAccountsDialog = true) }
  }

  fun dismissAccountsDialog() {
    _uiState.update { it.copy(showAccountsDialog = false) }
  }

  fun openAddAccountEditor(presetKey: String? = null) {
    _uiState.update {
      it.copy(
        showAccountEditor = true,
        editingAccount = null,
        accountEditorPresetKey = presetKey,
        accountEditorError = null,
      )
    }
  }

  fun openEditAccountEditor(account: MailAccount) {
    _uiState.update {
      it.copy(
        showAccountEditor = true,
        editingAccount = account,
        accountEditorPresetKey = null,
        accountEditorError = null,
      )
    }
  }

  fun dismissAccountEditor() {
    _uiState.update {
      it.copy(
        showAccountEditor = false,
        editingAccount = null,
        accountEditorPresetKey = null,
        accountEditorError = null,
        isSavingAccount = false,
      )
    }
  }

  fun saveAccount(
    editingId: String?,
    displayNameInput: String,
    emailInput: String,
    passwordInput: String,
    hostInput: String,
    portInput: Int,
    colorIndex: Int,
  ) {
    val email = emailInput.trim()
    val password = passwordInput.trim()
    if (email.isEmpty() || password.isEmpty()) {
      _uiState.update { it.copy(accountEditorError = "请填写完整邮箱地址与授权码/专用密码") }
      return
    }
    val preset = MailProviderPreset.detectByEmail(email)
    val host = hostInput.trim().ifEmpty { preset.imapHost }
    if (host.isEmpty()) {
      _uiState.update { it.copy(accountEditorError = "请填写 IMAP 服务器地址") }
      return
    }
    if (preset.unsupportedBasicAuthHint != null && host.contains("office365", ignoreCase = true)) {
      _uiState.update { it.copy(accountEditorError = preset.unsupportedBasicAuthHint) }
      return
    }

    val existing = editingId?.let { id -> _uiState.value.accounts.firstOrNull { it.id == id } }
    val displayName =
      displayNameInput.trim().ifEmpty {
        preset.label.takeIf { preset.key != "custom" } ?: email.substringBefore('@')
      }
    val candidate =
      MailAccount(
        id = existing?.id ?: UUID.randomUUID().toString(),
        displayName = displayName,
        email = email,
        appPassword = password,
        imapHost = host,
        imapPort = portInput.coerceIn(1, 65535),
        colorIndex = colorIndex,
        enabledFolders = existing?.enabledFolders?.ifEmpty { listOf("INBOX") } ?: listOf("INBOX"),
        knownFolders = existing?.knownFolders ?: emptyList(),
      )

    viewModelScope.launch {
      _uiState.update { it.copy(isSavingAccount = true, accountEditorError = null) }
      mailClient
        .listFolders(candidate)
        .fold(
          onSuccess = { folders ->
            val validEnabled =
              candidate.enabledFolders.filter { name ->
                folders.any { it.fullName.equals(name, ignoreCase = true) }
              }.ifEmpty {
                listOf(folders.firstOrNull { it.isInbox }?.fullName ?: folders.first().fullName)
              }
            val savedAccount = candidate.copy(knownFolders = folders, enabledFolders = validEnabled)
            val updatedAccounts = configStore.upsertAccount(savedAccount)
            val nextScope =
              if (existing == null) savedAccount.id
              else MailConfigStore.resolveInitialScope(updatedAccounts, _uiState.value.selectedScope)
            configStore.saveLastScope(nextScope)

            val customCount = folders.count { !it.isInbox && !it.isSystemTrashOrSent }
            val hint =
              if (existing == null && customCount > 0) {
                "已添加「$displayName」，检测到 $customCount 个自定义文件夹，可在设置 → 文件夹中勾选汇总"
              } else {
                "已保存「$displayName」"
              }

            _uiState.update {
              it.copy(
                accounts = updatedAccounts,
                selectedScope = nextScope,
                selectedFolderFilter = null,
                isSavingAccount = false,
                showAccountEditor = false,
                showAccountsDialog = false,
                editingAccount = null,
                accountEditorPresetKey = null,
                statusMessage = hint,
              )
            }
            refreshCurrentView()
          },
          onFailure = { err ->
            _uiState.update {
              it.copy(
                isSavingAccount = false,
                accountEditorError = err.message ?: "连接邮箱失败，请检查账号或授权码",
              )
            }
          },
        )
    }
  }

  fun deleteAccount(accountId: String) {
    val updated = configStore.deleteAccount(accountId)
    val nextScope = MailConfigStore.resolveInitialScope(updated, _uiState.value.selectedScope)
    configStore.saveLastScope(nextScope)
    _uiState.update {
      it.copy(
        accounts = updated,
        selectedScope = nextScope,
        selectedFolderFilter = null,
        folderPickerAccountId = if (it.folderPickerAccountId == accountId) null else it.folderPickerAccountId,
      )
    }
    refreshCurrentView()
  }

  fun openFolderPicker(accountId: String) {
    val account = _uiState.value.accounts.firstOrNull { it.id == accountId } ?: return
    _uiState.update { it.copy(folderPickerAccountId = accountId) }
    refreshFoldersForAccount(account)
  }

  fun dismissFolderPicker() {
    _uiState.update { it.copy(folderPickerAccountId = null, isLoadingFolders = false) }
  }

  fun refreshFoldersForAccount(account: MailAccount) {
    viewModelScope.launch {
      _uiState.update { it.copy(isLoadingFolders = true) }
      mailClient
        .listFolders(account)
        .onSuccess { folders ->
          val updatedAccounts = persistDiscoveredFolders(mapOf(account.id to folders))
          _uiState.update { it.copy(accounts = updatedAccounts, isLoadingFolders = false) }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isLoadingFolders = false,
              statusMessage = "刷新文件夹失败：${err.message ?: "网络异常"}",
            )
          }
        }
    }
  }

  fun saveEnabledFolders(accountId: String, enabledFolders: List<String>) {
    val account = _uiState.value.accounts.firstOrNull { it.id == accountId } ?: return
    val sanitized = enabledFolders.distinct().ifEmpty { listOf("INBOX") }
    val updatedAccount = account.copy(enabledFolders = sanitized)
    val updatedAccounts = configStore.upsertAccount(updatedAccount)
    _uiState.update {
      it.copy(
        accounts = updatedAccounts,
        folderPickerAccountId = null,
        selectedFolderFilter = null,
        statusMessage = "已设置「${account.displayName}」汇总 ${sanitized.size} 个文件夹",
      )
    }
    val scope = _uiState.value.selectedScope
    if (scope == MailConfigStore.SCOPE_ALL || scope == accountId) {
      refreshCurrentView()
    }
  }

  fun openMessage(context: Context, header: MailHeader) {
    val account = _uiState.value.accounts.firstOrNull { it.id == header.accountId } ?: return
    val inlineDir = File(FileOpener.downloadsDir(context), "mail_inline")
    viewModelScope.launch {
      _uiState.update { it.copy(isLoadingDetail = true, errorMessage = null, statusMessage = null) }
      mailClient
        .fetchMessageDetail(account, header.folderFullName, header.uid, inlineDir)
        .onSuccess { detail ->
          _uiState.update { state ->
            state.copy(
              isLoadingDetail = false,
              selectedDetail = detail,
              messages =
                state.messages.map { item ->
                  if (item.stableKey == header.stableKey) item.copy(isUnread = false) else item
                },
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isLoadingDetail = false,
              errorMessage = err.message ?: "读取邮件正文失败",
            )
          }
        }
    }
  }

  fun closeMessageDetail() {
    _uiState.update { it.copy(selectedDetail = null, isLoadingDetail = false, statusMessage = null) }
  }

  fun openImagePreview(payload: ImagePreviewPayload) {
    _uiState.update { it.copy(previewImage = payload) }
  }

  fun dismissImagePreview() {
    _uiState.update { it.copy(previewImage = null) }
  }

  fun openAttachment(context: Context, attachment: MailAttachment) {
    val detail = _uiState.value.selectedDetail ?: return
    val account = _uiState.value.accounts.firstOrNull { it.id == detail.accountId } ?: return
    val accountLabel = account.displayName.ifBlank { "默认邮箱" }
    val mailSubFolders = listOf("邮件", accountLabel)
    val resolvedName =
      FileOpener.resolveDownloadFileName(
        preferredName = attachment.fileName,
        mimeType = attachment.mimeType,
        locationTag = "邮件",
        fallbackBaseName = detail.subject,
      )
    val safeName = FileOpener.sanitizeFileName(attachment.fileName, "mail_attachment")
    val tempFile = File(FileOpener.downloadsDir(context), "mail_${detail.uid}_${System.nanoTime()}_$safeName")

    viewModelScope.launch {
      _uiState.update { it.copy(isOpeningAttachment = true, statusMessage = null) }
      mailClient
        .downloadAttachment(account, detail.folderFullName, detail.uid, attachment.partIndex, tempFile)
        .onSuccess { file ->
          val savedResult =
            FileOpener.saveFileToPublicDownloads(
              context = context,
              sourceFile = file,
              desiredFileName = resolvedName,
              explicitMimeType = attachment.mimeType,
              subFolderSegments = mailSubFolders,
            )
          file.delete()
          savedResult.fold(
            onSuccess = { saved ->
              if (FileOpener.isImageFile(saved.fileName, saved.mimeType)) {
                _uiState.update {
                  it.copy(
                    isOpeningAttachment = false,
                    statusMessage = "已保存至 ${saved.displayPath}",
                    previewImage =
                      ImagePreviewPayload(
                        title = saved.fileName,
                        contentUri = saved.uri,
                        mimeType = saved.mimeType,
                        alreadySavedPath = saved.displayPath,
                        saveSubFolderSegments = mailSubFolders,
                        saveLocationTag = "邮件",
                      ),
                  )
                }
              } else {
                _uiState.update {
                  it.copy(isOpeningAttachment = false, statusMessage = "已保存至 ${saved.displayPath}")
                }
                FileOpener.openUri(context, saved.uri, saved.mimeType).onFailure { err ->
                  _uiState.update {
                    it.copy(statusMessage = "已保存至 ${saved.displayPath}，但系统无匹配打开应用：${err.message}")
                  }
                }
              }
            },
            onFailure = { err ->
              _uiState.update {
                it.copy(isOpeningAttachment = false, statusMessage = "保存到下载目录失败：${err.message}")
              }
            },
          )
        }
        .onFailure { err ->
          tempFile.delete()
          _uiState.update {
            it.copy(isOpeningAttachment = false, statusMessage = err.message ?: "下载附件失败")
          }
        }
    }
  }

  fun addSelectedMailToCalendar() {
    val detail = _uiState.value.selectedDetail ?: return
    val snippet = detail.bodyText.lineSequence().take(4).joinToString("\n").take(180)
    viewModelScope.launch {
      val count =
        calendarRepository.upsertCanvasEvents(
          listOf(
            CalendarEvent(
              title = detail.subject,
              dateEpochDay = detail.sentDate.toEpochDay(),
              timeRange = "",
              note = "来自邮件（${detail.accountName}）：${detail.fromDisplay}\n$snippet",
              category = EventCategory.OTHER,
              isCompleted = false,
              source = EventSource.LOCAL,
              externalId = "mail_${detail.accountId}_${detail.folderFullName}_${detail.uid}",
            )
          )
        )
      if (count > 0) {
        _uiState.update { it.copy(statusMessage = "已将此邮件添加到 ${detail.sentDate} 的日历中") }
      }
    }
  }

  fun clearStatusMessage() {
    _uiState.update { it.copy(statusMessage = null) }
  }

  class Factory(
    private val configStore: MailConfigStore,
    private val mailClient: ImapMailClient,
    private val calendarRepository: CalendarRepository,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      MailViewModel(configStore, mailClient, calendarRepository) as T
  }
}
