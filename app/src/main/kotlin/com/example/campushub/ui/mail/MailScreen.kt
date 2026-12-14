package com.example.campushub.ui.mail

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.campushub.data.mail.ImapFolderCodec
import com.example.campushub.data.mail.MailAccount
import com.example.campushub.data.mail.MailBodyBlock
import com.example.campushub.data.mail.MailConfigStore
import com.example.campushub.data.mail.MailDetail
import com.example.campushub.data.mail.MailHeader
import com.example.campushub.data.mail.MailImageSource
import com.example.campushub.data.mail.MailProviderPreset
import com.example.campushub.ui.auth.AboutAppDialog
import com.example.campushub.ui.common.ImagePreviewDialog
import com.example.campushub.ui.common.ImagePreviewPayload
import com.example.campushub.util.FileOpener
import com.example.campushub.util.HtmlTextCleaner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

private data class AccountBadgePalette(
  val bg: Color,
  val fg: Color,
  val dot: Color,
)

private val ACCOUNT_BADGE_PALETTES =
  listOf(
    AccountBadgePalette(Color(0xFFD6E6FF), Color(0xFF0A3678), Color(0xFF1A73E8)), // 同济蓝
    AccountBadgePalette(Color(0xFFD3F2DC), Color(0xFF0B4E20), Color(0xFF1E8E3E)), // QQ 绿
    AccountBadgePalette(Color(0xFFFFDAD6), Color(0xFF7A140F), Color(0xFFD93025)), // 网易红
    AccountBadgePalette(Color(0xFFFFE4CC), Color(0xFF6B3400), Color(0xFFE37400)), // 琥珀橙
    AccountBadgePalette(Color(0xFFEDE0FF), Color(0xFF420D5E), Color(0xFF7B1FA2)), // 紫罗兰
    AccountBadgePalette(Color(0xFFCFF3F8), Color(0xFF064B57), Color(0xFF00838F)), // 青碧
  )

private fun paletteFor(index: Int): AccountBadgePalette =
  ACCOUNT_BADGE_PALETTES[index.mod(ACCOUNT_BADGE_PALETTES.size)]

@Composable
fun MailScreen(
  viewModel: MailViewModel,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var showAboutAndUpdate by remember { mutableStateOf(false) }

  BackHandler(enabled = uiState.isShowingDetail) {
    viewModel.closeMessageDetail()
  }

  Column(modifier = modifier.fillMaxSize()) {
    if (uiState.isOpeningAttachment) {
      LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
    }

    if (uiState.isShowingDetail) {
      MailDetailView(uiState = uiState, viewModel = viewModel)
    } else {
      MailInboxView(
        uiState = uiState,
        viewModel = viewModel,
        onOpenAboutAndUpdate = { showAboutAndUpdate = true },
      )
    }
  }

  val preview = uiState.previewImage
  if (preview != null) {
    ImagePreviewDialog(payload = preview, onDismiss = viewModel::dismissImagePreview)
  }

  if (uiState.showAccountsDialog) {
    MailAccountsManagerDialog(
      accounts = uiState.accounts,
      onAddAccount = { viewModel.openAddAccountEditor() },
      onEditAccount = viewModel::openEditAccountEditor,
      onOpenFolders = viewModel::openFolderPicker,
      onDeleteAccount = viewModel::deleteAccount,
      onOpenUpdate = {
        viewModel.dismissAccountsDialog()
        showAboutAndUpdate = true
      },
      onDismiss = viewModel::dismissAccountsDialog,
    )
  }

  if (uiState.showAccountEditor) {
    MailAccountEditorDialog(
      editingAccount = uiState.editingAccount,
      initialPresetKey = uiState.accountEditorPresetKey,
      isSaving = uiState.isSavingAccount,
      errorMessage = uiState.accountEditorError,
      onSave = { displayName, email, password, host, port, colorIdx ->
        viewModel.saveAccount(
          editingId = uiState.editingAccount?.id,
          displayNameInput = displayName,
          emailInput = email,
          passwordInput = password,
          hostInput = host,
          portInput = port,
          colorIndex = colorIdx,
        )
      },
      onDismiss = viewModel::dismissAccountEditor,
    )
  }

  val pickerAccount = uiState.folderPickerAccount
  if (pickerAccount != null) {
    MailFolderPickerDialog(
      account = pickerAccount,
      isRefreshing = uiState.isLoadingFolders,
      onRefresh = { viewModel.refreshFoldersForAccount(pickerAccount) },
      onSave = { enabled -> viewModel.saveEnabledFolders(pickerAccount.id, enabled) },
      onDismiss = viewModel::dismissFolderPicker,
    )
  }

  if (showAboutAndUpdate) {
    AboutAppDialog(
      onDismiss = { showAboutAndUpdate = false },
      autoCheckUpdates = true,
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MailInboxView(
  uiState: MailUiState,
  viewModel: MailViewModel,
  onOpenAboutAndUpdate: () -> Unit,
) {
  val context = LocalContext.current
  val activeSingleAccount = uiState.activeSingleAccount
  val isAllScope = uiState.selectedScope == MailConfigStore.SCOPE_ALL

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    item {
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            val titleText =
              when {
                uiState.accounts.isEmpty() -> "校园与个人邮箱"
                isAllScope -> "全部邮箱"
                else -> activeSingleAccount?.displayName ?: "收件箱"
              }
            val subText =
              when {
                uiState.accounts.isEmpty() -> "支持同济、QQ、163、Gmail 等标准 IMAP 邮箱"
                isAllScope -> "${uiState.accounts.size} 个邮箱 · 共 ${uiState.messages.size} 封"
                activeSingleAccount != null -> {
                  val folderFilter = uiState.selectedFolderFilter
                  val folderDesc =
                    if (!folderFilter.isNullOrBlank()) {
                      activeSingleAccount.knownFolders
                        .firstOrNull { it.fullName.equals(folderFilter, ignoreCase = true) }
                        ?.displayName
                        ?: ImapFolderCodec.toFolderInfo(folderFilter).displayName
                    } else if (activeSingleAccount.enabledFolders.size > 1) {
                      "关注 ${activeSingleAccount.enabledFolders.size} 个文件夹"
                    } else {
                      "收件箱"
                    }
                  "${activeSingleAccount.email} · $folderDesc"
                }
                else -> ""
              }
            Text(
              text = titleText,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = subText,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (uiState.accounts.isNotEmpty()) {
            IconButton(
              onClick = viewModel::refreshCurrentView,
              enabled = !uiState.isLoadingList,
              modifier = Modifier.size(36.dp),
            ) {
              Icon(Icons.Default.Refresh, contentDescription = "刷新邮件", modifier = Modifier.size(20.dp))
            }
          }
          IconButton(
            onClick = viewModel::openAccountsDialog,
            modifier = Modifier.size(36.dp),
          ) {
            Icon(Icons.Default.Settings, contentDescription = "管理邮箱账号", modifier = Modifier.size(20.dp))
          }
        }
      }
    }

    // Minimal single-row account filter pills when 2+ accounts exist.
    if (uiState.accounts.size >= 2) {
      item {
        AccountScopeChipRow(
          accounts = uiState.accounts,
          selectedScope = uiState.selectedScope,
          onSelectScope = viewModel::selectScope,
        )
      }
    }

    // On-demand single-row folder pills for Solution A when viewing a single account with >1 folders.
    if (activeSingleAccount != null && activeSingleAccount.knownFolders.size > 1) {
      item {
        AccountFolderChipRow(
          account = activeSingleAccount,
          selectedFolderFilter = uiState.selectedFolderFilter,
          onSelectFolder = viewModel::selectFolderFilter,
        )
      }
    }

    if (uiState.statusMessage != null) {
      item {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.secondaryContainer,
          modifier = Modifier.fillMaxWidth().clickable { viewModel.clearStatusMessage() },
        ) {
          Text(
            text = uiState.statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
          )
        }
      }
    }

    if (uiState.errorMessage != null) {
      item {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.errorContainer,
        ) {
          Text(
            text = uiState.errorMessage,
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(12.dp),
          )
        }
      }
    }

    if (uiState.accounts.isEmpty()) {
      item {
        EmptyAccountsSetupCard(
          onSelectPreset = { preset -> viewModel.openAddAccountEditor(preset.key) },
          onAddCustom = { viewModel.openAddAccountEditor(MailProviderPreset.CUSTOM.key) },
          onOpenAboutAndUpdate = onOpenAboutAndUpdate,
        )
      }
    } else if (uiState.isLoadingList && uiState.messages.isEmpty()) {
      item {
        Box(
          modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
          contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator()
        }
      }
    } else if (uiState.messages.isEmpty() && uiState.errorMessage == null) {
      item {
        Box(
          modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "当前视图暂无邮件",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      val showAccountBadge = isAllScope && uiState.accounts.size >= 2
      val showFolderBadgeWhenSingleAccount =
        !isAllScope &&
          uiState.selectedFolderFilter == null &&
          (activeSingleAccount?.enabledFolders?.size ?: 1) > 1

      items(uiState.messages, key = { it.stableKey }) { header ->
        MailHeaderCard(
          header = header,
          showAccountBadge = showAccountBadge,
          showFolderBadgeOnly = showFolderBadgeWhenSingleAccount,
          onClick = { viewModel.openMessage(context, header) },
        )
      }
    }
  }
}

@Composable
private fun AccountScopeChipRow(
  accounts: List<MailAccount>,
  selectedScope: String,
  onSelectScope: (String) -> Unit,
) {
  LazyRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    contentPadding = PaddingValues(horizontal = 2.dp),
  ) {
    item(key = "scope_all") {
      val selected = selectedScope == MailConfigStore.SCOPE_ALL
      FilterPill(
        label = "全部",
        selected = selected,
        dotColor = null,
        onClick = { onSelectScope(MailConfigStore.SCOPE_ALL) },
      )
    }
    items(accounts, key = { it.id }) { account ->
      val selected = selectedScope == account.id
      val palette = paletteFor(account.colorIndex)
      FilterPill(
        label = account.displayName,
        selected = selected,
        dotColor = palette.dot,
        onClick = { onSelectScope(account.id) },
      )
    }
  }
}

@Composable
private fun AccountFolderChipRow(
  account: MailAccount,
  selectedFolderFilter: String?,
  onSelectFolder: (String?) -> Unit,
) {
  var showMoreMenu by remember { mutableStateOf(false) }
  val enabledSet = account.enabledFolders.map { it.lowercase() }.toSet()
  val enabledInfos =
    account.knownFolders.filter { it.fullName.lowercase() in enabledSet }
  val otherInfos =
    account.knownFolders.filterNot { it.fullName.lowercase() in enabledSet }
  val selectedOtherInfo =
    selectedFolderFilter?.let { sel ->
      otherInfos.firstOrNull { it.fullName.equals(sel, ignoreCase = true) }
    }

  LazyRow(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
    contentPadding = PaddingValues(horizontal = 2.dp),
  ) {
    if (enabledInfos.size > 1) {
      item(key = "folder_summary") {
        FilterPill(
          label = "关注汇总",
          selected = selectedFolderFilter == null,
          dotColor = null,
          compact = true,
          onClick = { onSelectFolder(null) },
        )
      }
    }

    items(enabledInfos, key = { "enabled_${it.fullName}" }) { folder ->
      val isSelected =
        if (enabledInfos.size <= 1 && selectedFolderFilter == null) {
          true
        } else {
          selectedFolderFilter.equals(folder.fullName, ignoreCase = true)
        }
      FilterPill(
        label = folder.displayName,
        selected = isSelected,
        dotColor = null,
        compact = true,
        onClick = {
          if (enabledInfos.size <= 1) onSelectFolder(null) else onSelectFolder(folder.fullName)
        },
      )
    }

    if (selectedOtherInfo != null) {
      item(key = "other_${selectedOtherInfo.fullName}") {
        FilterPill(
          label = selectedOtherInfo.displayName,
          selected = true,
          dotColor = null,
          compact = true,
          onClick = { onSelectFolder(selectedOtherInfo.fullName) },
        )
      }
    }

    if (otherInfos.isNotEmpty()) {
      item(key = "folder_more") {
        Box {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.clickable { showMoreMenu = true },
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "更多文件夹",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
              )
            }
          }
          DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
            otherInfos.forEach { folder ->
              DropdownMenuItem(
                text = {
                  Text(
                    text =
                      if (folder.isSystemTrashOrSent) "${folder.displayName}（系统）"
                      else folder.displayName,
                    fontSize = 13.sp,
                  )
                },
                onClick = {
                  showMoreMenu = false
                  onSelectFolder(folder.fullName)
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun FilterPill(
  label: String,
  selected: Boolean,
  dotColor: Color?,
  compact: Boolean = false,
  onClick: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color =
      if (selected) MaterialTheme.colorScheme.primaryContainer
      else MaterialTheme.colorScheme.surfaceContainerLow,
    border =
      BorderStroke(
        0.8.dp,
        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
      ),
    modifier = Modifier.clickable(onClick = onClick),
  ) {
    Row(
      modifier =
        Modifier.padding(
          horizontal = if (compact) 10.dp else 12.dp,
          vertical = if (compact) 5.dp else 6.dp,
        ),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      if (dotColor != null) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
      }
      Text(
        text = label,
        fontSize = if (compact) 11.5.sp else 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color =
          if (selected) MaterialTheme.colorScheme.onPrimaryContainer
          else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyAccountsSetupCard(
  onSelectPreset: (MailProviderPreset) -> Unit,
  onAddCustom: () -> Unit,
  onOpenAboutAndUpdate: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    shape = RoundedCornerShape(14.dp),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = "添加你的第一个邮箱",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = "支持同济大学邮箱、QQ 邮箱（含收信规则文件夹汇总）、163、Gmail 等标准 IMAP 邮箱，凭证采用本机 Android Keystore 硬件加密保存。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        MailProviderPreset.QUICK_PRESETS.forEach { preset ->
          FilterPill(
            label = preset.label,
            selected = false,
            dotColor = paletteFor(preset.colorIndex).dot,
            onClick = { onSelectPreset(preset) },
          )
        }
      }
      Button(
        onClick = onAddCustom,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text("配置并连接邮箱")
      }
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onOpenAboutAndUpdate) {
          Text("检查更新与关于 TJ Hub", fontSize = 12.sp)
        }
      }
    }
  }
}

@Composable
private fun MailHeaderCard(
  header: MailHeader,
  showAccountBadge: Boolean,
  showFolderBadgeOnly: Boolean,
  onClick: () -> Unit,
) {
  val badgeText =
    when {
      showAccountBadge && !header.folderFullName.equals("INBOX", ignoreCase = true) ->
        "${header.accountName} · ${header.folderDisplayName}"
      showAccountBadge -> header.accountName
      showFolderBadgeOnly && !header.folderFullName.equals("INBOX", ignoreCase = true) ->
        header.folderDisplayName
      else -> null
    }
  val palette = paletteFor(header.accountColorIndex)

  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalAlignment = Alignment.Top,
    ) {
      Box(
        modifier =
          Modifier.padding(top = 6.dp, end = 8.dp)
            .size(8.dp)
            .clip(CircleShape)
            .background(
              if (header.isUnread) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.surface
            )
      )
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (!badgeText.isNullOrBlank()) {
            Text(
              text = badgeText,
              fontSize = 10.sp,
              fontWeight = FontWeight.Medium,
              color = palette.fg,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier =
                Modifier.clip(RoundedCornerShape(4.dp))
                  .background(palette.bg)
                  .padding(horizontal = 5.dp, vertical = 1.dp),
            )
          }
          Text(
            text = header.fromDisplay,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (header.isUnread) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          Text(
            text = header.sentDateText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Text(
          text = header.subject,
          style = MaterialTheme.typography.bodyLarge,
          fontWeight = if (header.isUnread) FontWeight.SemiBold else FontWeight.Normal,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (header.hasAttachments) {
          Text(
            text = "包含附件",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      }
    }
  }
}

@Composable
private fun MailAccountsManagerDialog(
  accounts: List<MailAccount>,
  onAddAccount: () -> Unit,
  onEditAccount: (MailAccount) -> Unit,
  onOpenFolders: (String) -> Unit,
  onDeleteAccount: (String) -> Unit,
  onOpenUpdate: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("邮箱账号管理", style = MaterialTheme.typography.titleMedium) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (accounts.isEmpty()) {
          Text(
            text = "暂未添加邮箱，点击下方按钮添加同济、QQ 或其他 IMAP 邮箱。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          accounts.forEach { account ->
            val palette = paletteFor(account.colorIndex)
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(palette.dot))
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = account.displayName,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                      text = "${account.email} · 汇总 ${account.enabledFolders.size} 个文件夹",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                ) {
                  TextButton(
                    onClick = { onOpenFolders(account.id) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                  ) {
                    Text("文件夹", fontSize = 12.sp)
                  }
                  TextButton(
                    onClick = { onEditAccount(account) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                  ) {
                    Text("编辑", fontSize = 12.sp)
                  }
                  IconButton(
                    onClick = { onDeleteAccount(account.id) },
                    modifier = Modifier.size(32.dp),
                  ) {
                    Icon(
                      Icons.Default.Delete,
                      contentDescription = "删除邮箱",
                      tint = MaterialTheme.colorScheme.error,
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }
            }
          }
        }

        OutlinedButton(
          onClick = onAddAccount,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("添加新邮箱")
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(onClick = onOpenUpdate) {
            Text("检查更新与关于 TJ Hub", fontSize = 12.sp)
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("完成") }
    },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MailAccountEditorDialog(
  editingAccount: MailAccount?,
  initialPresetKey: String?,
  isSaving: Boolean,
  errorMessage: String?,
  onSave: (
    displayName: String,
    email: String,
    password: String,
    host: String,
    port: Int,
    colorIndex: Int,
  ) -> Unit,
  onDismiss: () -> Unit,
) {
  val initialPreset =
    remember(editingAccount, initialPresetKey) {
      when {
        editingAccount != null -> MailProviderPreset.detectByEmail(editingAccount.email)
        initialPresetKey != null ->
          MailProviderPreset.QUICK_PRESETS.firstOrNull { it.key == initialPresetKey }
            ?: MailProviderPreset.TONGJI
        else -> MailProviderPreset.TONGJI
      }
    }

  var displayName by remember(editingAccount, initialPresetKey) {
    mutableStateOf(
      editingAccount?.displayName ?: initialPreset.label.takeIf { initialPreset.key != "custom" }.orEmpty()
    )
  }
  var email by remember(editingAccount, initialPresetKey) {
    mutableStateOf(editingAccount?.email.orEmpty())
  }
  var password by remember(editingAccount, initialPresetKey) {
    mutableStateOf(editingAccount?.appPassword.orEmpty())
  }
  var host by remember(editingAccount, initialPresetKey) {
    mutableStateOf(editingAccount?.imapHost ?: initialPreset.imapHost)
  }
  var portText by remember(editingAccount, initialPresetKey) {
    mutableStateOf((editingAccount?.imapPort ?: initialPreset.imapPort).toString())
  }
  var colorIndex by remember(editingAccount, initialPresetKey) {
    mutableIntStateOf(editingAccount?.colorIndex ?: initialPreset.colorIndex)
  }
  var showPassword by remember { mutableStateOf(false) }

  val detectedPreset = remember(email, initialPreset) {
    if (email.contains('@')) MailProviderPreset.detectByEmail(email) else initialPreset
  }

  AlertDialog(
    onDismissRequest = { if (!isSaving) onDismiss() },
    title = {
      Text(
        text = if (editingAccount == null) "添加邮箱" else "编辑邮箱",
        style = MaterialTheme.typography.titleMedium,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (editingAccount == null) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            MailProviderPreset.QUICK_PRESETS.forEach { preset ->
              val selected = host.equals(preset.imapHost, ignoreCase = true) && preset.imapHost.isNotBlank()
              FilterPill(
                label = preset.label,
                selected = selected,
                dotColor = paletteFor(preset.colorIndex).dot,
                compact = true,
                onClick = {
                  if (preset.imapHost.isNotBlank()) {
                    host = preset.imapHost
                    portText = preset.imapPort.toString()
                  } else {
                    host = ""
                  }
                  if (displayName.isBlank() || MailProviderPreset.QUICK_PRESETS.any { it.label == displayName }) {
                    displayName = preset.label.takeIf { preset.key != "custom" }.orEmpty()
                  }
                  colorIndex = preset.colorIndex
                },
              )
            }
          }
        }

        OutlinedTextField(
          value = email,
          onValueChange = { next ->
            email = next
            val auto = MailProviderPreset.detectByEmail(next)
            if (editingAccount == null && auto.key != "custom") {
              host = auto.imapHost
              portText = auto.imapPort.toString()
              colorIndex = auto.colorIndex
              if (displayName.isBlank() || MailProviderPreset.QUICK_PRESETS.any { it.label == displayName }) {
                displayName = auto.label
              }
            }
          },
          label = { Text("邮箱地址") },
          placeholder = { Text("例如：xxx@tongji.edu.cn / xxx@qq.com") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
          modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
          value = displayName,
          onValueChange = { displayName = it },
          label = { Text("显示名称（胶囊标签）") },
          placeholder = { Text("例如：同济、QQ、工作") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          label = { Text("授权码 / 客户端专用密码") },
          placeholder = { Text("非网页登录密码") },
          singleLine = true,
          visualTransformation =
            if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
          trailingIcon = {
            TextButton(onClick = { showPassword = !showPassword }) {
              Text(if (showPassword) "隐藏" else "显示", fontSize = 12.sp)
            }
          },
          modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = host,
            onValueChange = { host = it },
            label = { Text("IMAP 服务器") },
            singleLine = true,
            modifier = Modifier.weight(2f),
          )
          OutlinedTextField(
            value = portText,
            onValueChange = { portText = it.filter(Char::isDigit) },
            label = { Text("端口") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
          )
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text("标识色", style = MaterialTheme.typography.labelMedium)
          ACCOUNT_BADGE_PALETTES.forEachIndexed { idx, palette ->
            val selected = colorIndex == idx
            Box(
              modifier =
                Modifier.size(22.dp)
                  .clip(CircleShape)
                  .background(palette.dot)
                  .then(
                    if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    else Modifier
                  )
                  .clickable { colorIndex = idx }
            )
          }
        }

        val authWarning = detectedPreset.unsupportedBasicAuthHint
        Text(
          text = authWarning ?: detectedPreset.passwordHint,
          style = MaterialTheme.typography.bodySmall,
          color =
            if (authWarning != null) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!errorMessage.isNullOrBlank()) {
          Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    },
    confirmButton = {
      Button(
        enabled = !isSaving,
        onClick = {
          val port = portText.toIntOrNull() ?: 993
          onSave(displayName, email, password, host, port, colorIndex)
        },
      ) {
        if (isSaving) {
          CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onPrimary,
          )
          Spacer(modifier = Modifier.width(6.dp))
        }
        Text(if (isSaving) "验证中..." else "验证并保存")
      }
    },
    dismissButton = {
      TextButton(enabled = !isSaving, onClick = onDismiss) { Text("取消") }
    },
  )
}

@Composable
private fun MailFolderPickerDialog(
  account: MailAccount,
  isRefreshing: Boolean,
  onRefresh: () -> Unit,
  onSave: (List<String>) -> Unit,
  onDismiss: () -> Unit,
) {
  val folders =
    remember(account.knownFolders) {
      account.knownFolders.ifEmpty { listOf(ImapFolderCodec.toFolderInfo("INBOX")) }
    }
  var selected by remember(account.id, account.enabledFolders) {
    mutableStateOf(account.enabledFolders.ifEmpty { listOf("INBOX") }.toSet())
  }

  val primaryAndCustom = remember(folders) { folders.filter { !it.isSystemTrashOrSent } }
  val systemFolders = remember(folders) { folders.filter { it.isSystemTrashOrSent } }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "${account.displayName} · 关注文件夹",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRefresh, enabled = !isRefreshing, modifier = Modifier.size(32.dp)) {
          if (isRefreshing) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Default.Refresh, contentDescription = "刷新文件夹列表", modifier = Modifier.size(18.dp))
          }
        }
      }
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = "勾选的文件夹会汇总到本账号主列表与「全部」统一收件箱；未勾选的规则文件夹仍可通过顶部「更多文件夹」按需翻看。",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(bottom = 6.dp),
        )

        primaryAndCustom.forEach { folder ->
          val checked = selected.any { it.equals(folder.fullName, ignoreCase = true) }
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                  selected =
                    if (checked) selected.filterNot { it.equals(folder.fullName, ignoreCase = true) }.toSet()
                    else selected + folder.fullName
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Checkbox(
              checked = checked,
              onCheckedChange = { next ->
                selected =
                  if (!next) selected.filterNot { it.equals(folder.fullName, ignoreCase = true) }.toSet()
                  else selected + folder.fullName
              },
            )
            Text(
              text = folder.displayName,
              style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.weight(1f),
            )
          }
        }

        if (systemFolders.isNotEmpty()) {
          HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
          Text(
            text = "系统文件夹",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          systemFolders.forEach { folder ->
            val checked = selected.any { it.equals(folder.fullName, ignoreCase = true) }
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable {
                    selected =
                      if (checked) selected.filterNot { it.equals(folder.fullName, ignoreCase = true) }.toSet()
                      else selected + folder.fullName
                  }
                  .padding(vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Checkbox(
                checked = checked,
                onCheckedChange = { next ->
                  selected =
                    if (!next) selected.filterNot { it.equals(folder.fullName, ignoreCase = true) }.toSet()
                    else selected + folder.fullName
                },
              )
              Text(
                text = folder.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    },
    confirmButton = {
      Button(onClick = { onSave(selected.toList()) }) { Text("保存") }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("取消") }
    },
  )
}

@Composable
private fun MailDetailView(
  uiState: MailUiState,
  viewModel: MailViewModel,
) {
  val context = LocalContext.current
  val detail: MailDetail? = uiState.selectedDetail

  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = viewModel::closeMessageDetail) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回收件箱")
      }
      Text(
        text = detail?.subject ?: "正在读取邮件...",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      if (detail != null) {
        FilledTonalButton(
          onClick = viewModel::addSelectedMailToCalendar,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
          modifier = Modifier.height(32.dp),
        ) {
          Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("加入日历", fontSize = 12.sp)
        }
      }
    }

    if (uiState.statusMessage != null) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uiState.statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = viewModel::clearStatusMessage) { Text("知道了") }
        }
      }
    }

    if (uiState.isLoadingDetail || detail == null) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              SelectionContainer {
                Text(
                  text = detail.subject,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                )
              }
              if (detail.accountName.isNotBlank()) {
                Text(
                  text = "来源：${detail.accountName} · ${detail.folderDisplayName}",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
              Text(
                text = "发件人：${detail.fromDisplay}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              if (detail.toDisplay.isNotBlank()) {
                Text(
                  text = "收件人：${detail.toDisplay}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Text(
                text = "时间：${detail.sentDateText}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        item {
          Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              detail.bodyBlocks.forEach { block ->
                when (block) {
                  is MailBodyBlock.TextBlock -> {
                    SelectionContainer {
                      Text(text = block.text, style = MaterialTheme.typography.bodyMedium)
                    }
                  }

                  is MailBodyBlock.ImageBlock -> {
                    InlineMailImage(
                      source = block.source,
                      altText = block.altText,
                      accountName = detail.accountName,
                      inlineImageFiles = detail.inlineImageFiles,
                      onPreview = viewModel::openImagePreview,
                    )
                  }
                }
              }
            }
          }
        }

        if (detail.attachments.isNotEmpty()) {
          item {
            Text(
              text = "附件 (${detail.attachments.size})",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
          }
          items(detail.attachments, key = { it.partIndex }) { att ->
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier =
                Modifier.fillMaxWidth().clickable {
                  viewModel.openAttachment(context, att)
                },
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = att.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                  )
                  Text(
                    text = HtmlTextCleaner.formatFileSize(att.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Text(
                  text = "下载打开",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }
      }
    }
  }
}

private val remoteImageClient by lazy { OkHttpClient() }

@Composable
private fun InlineMailImage(
  source: MailImageSource,
  altText: String,
  accountName: String,
  inlineImageFiles: Map<String, String>,
  onPreview: (ImagePreviewPayload) -> Unit,
) {
  val context = LocalContext.current
  var loadedBitmap by remember(source, inlineImageFiles) { mutableStateOf<ImageBitmap?>(null) }
  var cachedPath by remember(source, inlineImageFiles) { mutableStateOf<String?>(null) }

  LaunchedEffect(source, inlineImageFiles) {
    withContext(Dispatchers.IO) {
      when (source) {
        is MailImageSource.Cid -> {
          val path = inlineImageFiles[source.contentId]
          if (!path.isNullOrBlank()) {
            cachedPath = path
            loadedBitmap =
              runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
          }
        }
        is MailImageSource.Base64Data -> {
          loadedBitmap =
            runCatching {
              val bytes = Base64.decode(source.base64, Base64.DEFAULT)
              BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
        is MailImageSource.RemoteUrl -> {
          runCatching {
            val dir = File(FileOpener.downloadsDir(context), "mail_inline").apply { mkdirs() }
            val file = File(dir, "remote_${source.url.hashCode()}.img")
            if (!file.exists() || file.length() == 0L) {
              val req = Request.Builder().url(source.url).get().build()
              remoteImageClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                  resp.body?.byteStream()?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                  }
                }
              }
            }
            if (file.exists() && file.length() > 0L) {
              cachedPath = file.absolutePath
              loadedBitmap = BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            }
          }
        }
      }
    }
  }

  val bmp = loadedBitmap
  if (bmp != null) {
    Image(
      bitmap = bmp,
      contentDescription = altText.ifBlank { "邮件内嵌图片" },
      contentScale = ContentScale.FillWidth,
      modifier =
        Modifier.fillMaxWidth()
          .clip(RoundedCornerShape(8.dp))
          .clickable {
            val title = altText.ifBlank { "邮件内嵌图片" }
            val subFolders = listOf("邮件", accountName.ifBlank { "默认邮箱" })
            val path = cachedPath
            when {
              path != null ->
                onPreview(
                  ImagePreviewPayload(
                    title = title,
                    localFilePath = path,
                    imageUrl = (source as? MailImageSource.RemoteUrl)?.url,
                    saveSubFolderSegments = subFolders,
                    saveLocationTag = "邮件",
                  )
                )
              source is MailImageSource.Base64Data ->
                onPreview(
                  ImagePreviewPayload(
                    title = title,
                    base64Data = source.base64,
                    mimeType = source.mimeType,
                    saveSubFolderSegments = subFolders,
                    saveLocationTag = "邮件",
                  )
                )
              source is MailImageSource.RemoteUrl ->
                onPreview(
                  ImagePreviewPayload(
                    title = title,
                    imageUrl = source.url,
                    saveSubFolderSegments = subFolders,
                    saveLocationTag = "邮件",
                  )
                )
            }
          },
    )
  } else if (altText.isNotBlank()) {
    Text(
      text = "[图片: $altText]",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
