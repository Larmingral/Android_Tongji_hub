package com.example.campushub.ui.canvas

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.campushub.data.auth.SsoRefreshResult
import com.example.campushub.data.auth.TongjiCredentialStore
import com.example.campushub.data.auth.TongjiSsoAutoLoginRunner
import com.example.campushub.data.canvas.CanvasApiClient
import com.example.campushub.data.canvas.CanvasAssignmentDetail
import com.example.campushub.data.canvas.CanvasAuthRequiredException
import com.example.campushub.data.canvas.CanvasConfigStore
import com.example.campushub.data.canvas.CanvasCourse
import com.example.campushub.data.canvas.CanvasCourseDetailData
import com.example.campushub.data.canvas.CanvasDashboardData
import com.example.campushub.data.canvas.CanvasFileItem
import com.example.campushub.data.canvas.CanvasModuleItem
import com.example.campushub.data.canvas.CanvasTaskItem
import com.example.campushub.data.canvas.CanvasViewMode
import com.example.campushub.data.local.CalendarEvent
import com.example.campushub.data.local.CalendarRepository
import com.example.campushub.data.local.EventCategory
import com.example.campushub.data.local.EventSource
import com.example.campushub.ui.common.ImagePreviewPayload
import com.example.campushub.util.FileOpener
import java.io.File
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CanvasSubPage {
  data object Dashboard : CanvasSubPage

  data class CourseDetail(
    val course: CanvasCourse,
    val isLoading: Boolean = true,
    val data: CanvasCourseDetailData? = null,
    val errorMessage: String? = null,
  ) : CanvasSubPage

  data class AssignmentDetail(
    val courseId: Long,
    val assignmentId: Long,
    val courseName: String,
    val fallbackTitle: String,
    val fallbackHtmlUrl: String?,
    val isLoading: Boolean = true,
    val data: CanvasAssignmentDetail? = null,
    val errorMessage: String? = null,
  ) : CanvasSubPage
}

data class CanvasUiState(
  val baseUrl: String,
  val mode: CanvasViewMode,
  val isLoading: Boolean = false,
  val isFileOpening: Boolean = false,
  val dashboard: CanvasDashboardData? = null,
  val completedTasksExpanded: Boolean = false,
  val backStack: List<CanvasSubPage> = listOf(CanvasSubPage.Dashboard),
  val errorMessage: String? = null,
  val statusMessage: String? = null,
  val webUrlToLoad: String,
  val webReloadNonce: Int = 0,
  val hasSavedCredentials: Boolean = false,
  val maskedUsername: String? = null,
  val isAutoLoggingIn: Boolean = false,
  val showCredentialDialog: Boolean = false,
  val previewImage: ImagePreviewPayload? = null,
) {
  val currentSubPage: CanvasSubPage
    get() = backStack.lastOrNull() ?: CanvasSubPage.Dashboard

  val canNavigateBackInNative: Boolean
    get() = mode == CanvasViewMode.NATIVE_API && backStack.size > 1
}

class CanvasViewModel(
  private val configStore: CanvasConfigStore,
  private val apiClient: CanvasApiClient,
  private val calendarRepository: CalendarRepository,
  private val credentialStore: TongjiCredentialStore,
) : ViewModel() {

  private val initialUrl = configStore.baseUrl
  private val initialCredSummary = credentialStore.statusFlow.value
  private var lastSuccessAtMs: Long = 0L

  private val _uiState =
    MutableStateFlow(
      CanvasUiState(
        baseUrl = initialUrl,
        mode = configStore.preferredMode,
        webUrlToLoad = initialUrl,
        hasSavedCredentials = initialCredSummary.hasCredentials,
        maskedUsername = initialCredSummary.maskedUsername,
      )
    )
  val uiState: StateFlow<CanvasUiState> = _uiState.asStateFlow()

  init {
    viewModelScope.launch {
      credentialStore.statusFlow.collect { summary ->
        _uiState.update {
          it.copy(
            hasSavedCredentials = summary.hasCredentials,
            maskedUsername = summary.maskedUsername,
          )
        }
      }
    }
    viewModelScope.launch {
      if (initialCredSummary.hasCredentials ||
        TongjiSsoAutoLoginRunner.hasAnyTongjiCookie(initialUrl) ||
        apiClient.hasValidCookieSession(initialUrl)
      ) {
        connectAndFetch()
      }
    }
  }

  fun onTabSelected() {
    val state = _uiState.value
    if (state.mode != CanvasViewMode.NATIVE_API || state.isLoading) return
    val stale = lastSuccessAtMs > 0L && (System.currentTimeMillis() - lastSuccessAtMs >= AUTO_REFRESH_INTERVAL_MS)
    if (state.dashboard == null || state.errorMessage != null || stale) {
      connectAndFetch()
    }
  }

  fun onForegroundResume() {
    onTabSelected()
  }

  fun openCredentialDialog() {
    _uiState.update { it.copy(showCredentialDialog = true) }
  }

  fun dismissCredentialDialog() {
    _uiState.update { it.copy(showCredentialDialog = false) }
  }

  fun saveSsoCredentials(username: String, password: String) {
    credentialStore.saveCredentials(username, password)
    _uiState.update { it.copy(showCredentialDialog = false) }
    connectAndFetch()
  }

  fun clearSsoCredentials() {
    credentialStore.clearCredentials()
    _uiState.update { it.copy(showCredentialDialog = false) }
  }

  fun buildSsoAutofillJsIfSaved(): String? {
    val creds = credentialStore.loadCredentials() ?: return null
    return TongjiSsoAutoLoginRunner.buildAutofillJs(
      username = creds.username,
      password = creds.password,
      autoSubmit = false,
    )
  }

  fun onWebLoginLanded(url: String) {
    val baseHost = runCatching { URI(_uiState.value.baseUrl).host.orEmpty() }.getOrDefault("")
    val urlHost = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
    val state = _uiState.value
    if (baseHost.isNotEmpty() &&
      urlHost.equals(baseHost, ignoreCase = true) &&
      !url.contains("/login", ignoreCase = true) &&
      !state.isLoading &&
      (state.dashboard == null || state.errorMessage != null)
    ) {
      connectAndFetch()
    }
  }

  fun switchMode(mode: CanvasViewMode) {
    configStore.preferredMode = mode
    _uiState.update { it.copy(mode = mode, statusMessage = null) }
    val state = _uiState.value
    if (mode == CanvasViewMode.NATIVE_API && !state.isLoading && (state.dashboard == null || state.errorMessage != null)) {
      connectAndFetch()
    }
  }

  fun toggleCompletedTasksExpanded() {
    _uiState.update { it.copy(completedTasksExpanded = !it.completedTasksExpanded) }
  }

  fun connectAndFetch() {
    if (_uiState.value.isLoading) return
    val cleanUrl = CanvasConfigStore.normalizeBaseUrl(_uiState.value.baseUrl)
    configStore.baseUrl = cleanUrl

    viewModelScope.launch {
      _uiState.update {
        it.copy(
          baseUrl = cleanUrl,
          isLoading = true,
          errorMessage = null,
          statusMessage = null,
        )
      }
      withCanvasAutoSsoRetry(cleanUrl) {
        apiClient.fetchDashboard(cleanUrl, token = "")
      }
        .onSuccess { data ->
          lastSuccessAtMs = System.currentTimeMillis()
          _uiState.update {
            it.copy(
              isLoading = false,
              dashboard = data,
              errorMessage = null,
              statusMessage = null,
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isLoading = false,
              statusMessage = null,
              errorMessage = err.message ?: "连接 Canvas 失败",
            )
          }
        }
    }
  }

  fun openCourse(course: CanvasCourse) {
    val page = CanvasSubPage.CourseDetail(course = course, isLoading = true)
    _uiState.update { it.copy(backStack = it.backStack + page, statusMessage = null) }

    val state = _uiState.value
    viewModelScope.launch {
      withCanvasAutoSsoRetry(state.baseUrl) {
        apiClient.fetchCourseDetail(state.baseUrl, token = "", course)
      }
        .onSuccess { detail ->
          updateTopCoursePage(course.id) {
            it.copy(isLoading = false, data = detail, errorMessage = null)
          }
        }
        .onFailure { err ->
          updateTopCoursePage(course.id) {
            it.copy(isLoading = false, errorMessage = err.message ?: "加载课程详情失败")
          }
        }
    }
  }

  fun openTask(task: CanvasTaskItem) {
    val cId = task.courseId
    val aId = task.assignmentId
    if (cId != null && aId != null) {
      openAssignment(
        courseId = cId,
        assignmentId = aId,
        courseName = task.courseName,
        fallbackTitle = task.title,
        fallbackHtmlUrl = task.htmlUrl,
      )
    } else if (!task.htmlUrl.isNullOrBlank()) {
      openUrlInWebView(task.htmlUrl)
    }
  }

  fun openAssignment(
    courseId: Long,
    assignmentId: Long,
    courseName: String,
    fallbackTitle: String,
    fallbackHtmlUrl: String?,
  ) {
    val page =
      CanvasSubPage.AssignmentDetail(
        courseId = courseId,
        assignmentId = assignmentId,
        courseName = courseName,
        fallbackTitle = fallbackTitle,
        fallbackHtmlUrl = fallbackHtmlUrl,
        isLoading = true,
      )
    _uiState.update { it.copy(backStack = it.backStack + page, statusMessage = null) }

    val state = _uiState.value
    viewModelScope.launch {
      withCanvasAutoSsoRetry(state.baseUrl) {
        apiClient.fetchAssignmentDetail(state.baseUrl, token = "", courseId, assignmentId, courseName)
      }
        .onSuccess { detail ->
          updateTopAssignmentPage(assignmentId) {
            it.copy(isLoading = false, data = detail, errorMessage = null)
          }
        }
        .onFailure { err ->
          updateTopAssignmentPage(assignmentId) {
            it.copy(isLoading = false, errorMessage = err.message ?: "加载作业详情失败")
          }
        }
    }
  }

  fun navigateBackInNative() {
    _uiState.update {
      if (it.backStack.size > 1) it.copy(backStack = it.backStack.dropLast(1)) else it
    }
  }

  fun syncTasksToCalendar() {
    val tasks = _uiState.value.dashboard?.tasks.orEmpty()
    val syncable =
      tasks.mapNotNull { task ->
        val due = task.dueDate ?: return@mapNotNull null
        CalendarEvent(
          title = task.title,
          dateEpochDay = due.toEpochDay(),
          timeRange = if (task.dueTimeText.isNotBlank()) "截止 ${task.dueTimeText}" else "",
          note = task.courseName,
          category = EventCategory.DDL,
          isCompleted = task.isSubmitted,
          source = EventSource.CANVAS_DDL,
          externalId = task.externalId,
        )
      }

    if (syncable.isEmpty()) {
      _uiState.update { it.copy(statusMessage = "当前待办与作业中没有带截止日期的任务可同步") }
      return
    }

    val pendingCount = syncable.count { !it.isCompleted }
    val doneCount = syncable.count { it.isCompleted }

    viewModelScope.launch {
      val count = calendarRepository.upsertCanvasEvents(syncable)
      _uiState.update {
        it.copy(statusMessage = "已同步 $count 条任务到日历（待完成 $pendingCount · 已完成 $doneCount）")
      }
    }
  }

  fun openCourseFile(
    context: Context,
    course: CanvasCourse,
    fileItem: CanvasFileItem,
    locationTag: String = "课件",
    fallbackBaseName: String? = null,
  ) {
    val downloadUrl = fileItem.downloadUrl
    if (downloadUrl.isNullOrBlank()) {
      _uiState.update { it.copy(statusMessage = "该文件暂无可用下载地址") }
      return
    }
    downloadAndOpen(
      context = context,
      fileName = fileItem.displayName,
      mimeType = fileItem.mimeType,
      downloadUrl = downloadUrl,
      subFolderSegments = listOf("Canvas", course.name),
      locationTag = locationTag,
      fallbackBaseName = fallbackBaseName,
    )
  }

  fun openModuleItem(context: Context, course: CanvasCourse, item: CanvasModuleItem, cachedFiles: List<CanvasFileItem>) {
    if (item.type.equals("File", ignoreCase = true)) {
      val matched = item.contentId?.let { cid -> cachedFiles.firstOrNull { it.id == cid } }
      if (matched != null && !matched.downloadUrl.isNullOrBlank()) {
        openCourseFile(
          context = context,
          course = course,
          fileItem = matched,
          locationTag = "章节",
          fallbackBaseName = item.title,
        )
        return
      }
      val apiUrl = item.apiUrl
      if (!apiUrl.isNullOrBlank()) {
        val state = _uiState.value
        viewModelScope.launch {
          _uiState.update { it.copy(isFileOpening = true, statusMessage = null) }
          withCanvasAutoSsoRetry(state.baseUrl) {
            apiClient.resolveFileByApiUrl(apiUrl, token = "", state.baseUrl)
          }
            .onSuccess { resolved ->
              _uiState.update { it.copy(isFileOpening = false) }
              openCourseFile(
                context = context,
                course = course,
                fileItem = resolved,
                locationTag = "章节",
                fallbackBaseName = item.title,
              )
            }
            .onFailure {
              _uiState.update { it.copy(isFileOpening = false) }
              item.htmlUrl?.let(::openUrlInWebView)
            }
        }
        return
      }
    }

    if (item.type.equals("Assignment", ignoreCase = true) && item.contentId != null) {
      openAssignment(
        courseId = course.id,
        assignmentId = item.contentId,
        courseName = course.name,
        fallbackTitle = item.title,
        fallbackHtmlUrl = item.htmlUrl,
      )
      return
    }

    item.htmlUrl?.let(::openUrlInWebView)
  }

  private fun downloadAndOpen(
    context: Context,
    fileName: String,
    mimeType: String?,
    downloadUrl: String,
    subFolderSegments: List<String>,
    locationTag: String,
    fallbackBaseName: String? = null,
  ) {
    val state = _uiState.value
    val safeTempName = FileOpener.sanitizeFileName(fileName, "canvas_file")
    val tempFile = File(FileOpener.downloadsDir(context), "canvas_${System.nanoTime()}_$safeTempName")

    viewModelScope.launch {
      _uiState.update { it.copy(isFileOpening = true, statusMessage = null) }
      var respContentDisposition: String? = null
      var respFinalUrl: String? = null
      var respContentType: String? = null

      withCanvasAutoSsoRetry(state.baseUrl) {
        apiClient.downloadFile(downloadUrl, token = "", tempFile, state.baseUrl) { cd, finalUrl, ct ->
          respContentDisposition = cd
          respFinalUrl = finalUrl
          respContentType = ct
        }
      }
        .onSuccess { downloaded ->
          val effectiveMime =
            respContentType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
              ?: mimeType
          val finalName =
            FileOpener.resolveDownloadFileName(
              preferredName = fileName,
              responseContentDisposition = respContentDisposition,
              finalUrl = respFinalUrl,
              originalUrl = downloadUrl,
              mimeType = effectiveMime,
              locationTag = locationTag,
              fallbackBaseName = fallbackBaseName,
            )
          val savedResult =
            FileOpener.saveFileToPublicDownloads(
              context = context,
              sourceFile = downloaded,
              desiredFileName = finalName,
              explicitMimeType = effectiveMime,
              subFolderSegments = subFolderSegments,
            )
          downloaded.delete()
          savedResult.fold(
            onSuccess = { saved ->
              if (FileOpener.isImageFile(saved.fileName, saved.mimeType)) {
                _uiState.update {
                  it.copy(
                    isFileOpening = false,
                    statusMessage = "已保存至 ${saved.displayPath}",
                    previewImage =
                      ImagePreviewPayload(
                        title = saved.fileName,
                        contentUri = saved.uri,
                        mimeType = saved.mimeType,
                        alreadySavedPath = saved.displayPath,
                        saveSubFolderSegments = subFolderSegments,
                        saveLocationTag = locationTag,
                      ),
                  )
                }
              } else {
                _uiState.update {
                  it.copy(isFileOpening = false, statusMessage = "已保存至 ${saved.displayPath}")
                }
                FileOpener.openUri(context, saved.uri, saved.mimeType).onFailure { err ->
                  _uiState.update {
                    it.copy(statusMessage = "已保存至 ${saved.displayPath}，但本机无匹配打开应用：${err.message}")
                  }
                }
              }
            },
            onFailure = { err ->
              _uiState.update {
                it.copy(isFileOpening = false, statusMessage = "保存到下载目录失败：${err.message}")
              }
            },
          )
        }
        .onFailure { err ->
          tempFile.delete()
          _uiState.update {
            it.copy(isFileOpening = false, statusMessage = err.message ?: "下载课件失败")
          }
        }
    }
  }

  fun dismissPreviewImage() {
    _uiState.update { it.copy(previewImage = null) }
  }

  fun reportStatusMessage(message: String) {
    _uiState.update { it.copy(statusMessage = message) }
  }

  fun openUrlInWebView(url: String) {
    configStore.preferredMode = CanvasViewMode.WEB_VIEW
    _uiState.update {
      it.copy(
        mode = CanvasViewMode.WEB_VIEW,
        webUrlToLoad = url,
        webReloadNonce = it.webReloadNonce + 1,
      )
    }
  }

  fun clearStatusMessage() {
    _uiState.update { it.copy(statusMessage = null) }
  }

  private fun updateTopCoursePage(
    courseId: Long,
    transform: (CanvasSubPage.CourseDetail) -> CanvasSubPage.CourseDetail,
  ) {
    _uiState.update { state ->
      val top = state.backStack.lastOrNull() as? CanvasSubPage.CourseDetail ?: return@update state
      if (top.course.id != courseId) return@update state
      state.copy(backStack = state.backStack.dropLast(1) + transform(top))
    }
  }

  private fun updateTopAssignmentPage(
    assignmentId: Long,
    transform: (CanvasSubPage.AssignmentDetail) -> CanvasSubPage.AssignmentDetail,
  ) {
    _uiState.update { state ->
      val top = state.backStack.lastOrNull() as? CanvasSubPage.AssignmentDetail ?: return@update state
      if (top.assignmentId != assignmentId) return@update state
      state.copy(backStack = state.backStack.dropLast(1) + transform(top))
    }
  }

  private suspend fun <T> withCanvasAutoSsoRetry(
    baseUrl: String,
    action: suspend () -> Result<T>,
  ): Result<T> {
    val first = action()
    if (first.isSuccess || first.exceptionOrNull() !is CanvasAuthRequiredException) {
      return first
    }
    val creds = credentialStore.loadCredentials()
    if (creds == null && !TongjiSsoAutoLoginRunner.hasAnyTongjiCookie(baseUrl)) {
      return first
    }
    val cleanBase = CanvasConfigStore.normalizeBaseUrl(baseUrl)
    val expectedHost = runCatching { URI(cleanBase).host.orEmpty() }.getOrDefault("").ifBlank { "canvas.tongji.edu.cn" }

    _uiState.update {
      it.copy(
        isAutoLoggingIn = true,
        statusMessage = "正在通过同济统一身份认证自动续期 Canvas 会话...",
      )
    }
    val refreshResult =
      try {
        TongjiSsoAutoLoginRunner.refreshSession(
          context = credentialStore.appContext,
          entryUrl = cleanBase,
          expectedHost = expectedHost,
          credentials = creds,
        ) {
          apiClient.hasValidCookieSession(cleanBase)
        }
      } finally {
        _uiState.update { it.copy(isAutoLoggingIn = false) }
      }

    return when (refreshResult) {
      is SsoRefreshResult.Success -> action()
      is SsoRefreshResult.Failed -> Result.failure(CanvasAuthRequiredException(refreshResult.reason))
    }
  }

  private companion object {
    const val AUTO_REFRESH_INTERVAL_MS = 25 * 60_000L
  }

  class Factory(
    private val configStore: CanvasConfigStore,
    private val apiClient: CanvasApiClient,
    private val calendarRepository: CalendarRepository,
    private val credentialStore: TongjiCredentialStore,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
      CanvasViewModel(configStore, apiClient, calendarRepository, credentialStore) as T
  }
}
