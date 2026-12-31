package com.apkupdateross.ui.screen

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import com.apkupdateross.ui.component.TvAwareIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import com.apkupdateross.ui.component.TvAwareButton as Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import com.apkupdateross.ui.component.TvAwareTextButton as TextButton
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import com.apkupdateross.R
import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.GroupedAppUpdate
import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.Source
import com.apkupdateross.data.ui.SwipeIgnoreDirection
import com.apkupdateross.data.ui.UpdatesUiState
import com.apkupdateross.ui.activity.UptodownDownloadActivity
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.apkupdateross.ui.component.AppScreen
import com.apkupdateross.ui.component.AppStatusBadge
import com.apkupdateross.ui.component.AppTone
import com.apkupdateross.ui.component.AppTopBar
import com.apkupdateross.ui.component.DefaultErrorScreen
import com.apkupdateross.ui.component.DownloadChoiceDialog
import com.apkupdateross.ui.component.EmptyGrid
import com.apkupdateross.ui.component.GridItem
import com.apkupdateross.ui.component.HoldToRefreshBox
import com.apkupdateross.ui.component.InstalledGrid
import com.apkupdateross.ui.component.LoadingGrid
import com.apkupdateross.ui.component.RefreshIcon
import com.apkupdateross.ui.component.ReleaseNotesContent
import com.apkupdateross.ui.component.SourceIcon
import com.apkupdateross.ui.component.SourceStatusChipsRow
import com.apkupdateross.ui.component.SwipeToIgnoreBox
import com.apkupdateross.ui.component.tvFocusOutline
import com.apkupdateross.ui.component.UpdateItem
import androidx.compose.ui.unit.dp
import com.apkupdateross.ui.theme.ApkTheme
import com.apkupdateross.viewmodel.UpdatesSortMode
import com.apkupdateross.viewmodel.UpdatesViewModel
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import com.apkupdateross.ui.component.rememberLastRefreshPhase
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.derivedStateOf
import com.apkupdateross.ui.component.HoldRefreshPhase
import com.apkupdateross.ui.component.HoldToRefreshPhaseContent
import com.apkupdateross.ui.component.rememberHoldToRefreshState
import java.util.Locale

private const val INSTALL_ALL_KEY = "action:install-all"

internal fun isInstallButtonVisible(top: Int, height: Int, start: Int, end: Int): Boolean {
	if (height <= 0 || end <= start) return false
	val visible = minOf(top + height, end) - maxOf(top, start)
	return visible * 4 >= height * 3
}

internal enum class RefreshHost { BUTTON, FLOATING, NONE }

internal fun refreshHost(busy: Boolean, count: Int, buttonVisible: Boolean): RefreshHost = when {
	busy -> RefreshHost.NONE
	count > 0 && buttonVisible -> RefreshHost.BUTTON
	else -> RefreshHost.FLOATING
}

internal fun canUseInstallButton(cancelling: Boolean, count: Int, active: Boolean, settled: Boolean) =
	cancelling || (count > 0 && !active && settled)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatesScreen(viewModel: UpdatesViewModel) {
	val state by viewModel.state.collectAsStateWithLifecycle()
	val isRefreshing = viewModel.isRefreshing.collectAsStateWithLifecycle().value
	val isInstallingAll = viewModel.isInstallingAll.collectAsStateWithLifecycle().value
	val hasActiveInstalls by viewModel.hasActiveInstalls.collectAsStateWithLifecycle()
	val gridState = rememberLazyGridState()
	val selfUpdate = viewModel.selfUpdate.collectAsStateWithLifecycle().value
	val loadingSources by viewModel.loadingSources.collectAsStateWithLifecycle()
	val failedSources by viewModel.failedSources.collectAsStateWithLifecycle()
	val selectedSourceFilter by viewModel.selectedSourceFilter.collectAsStateWithLifecycle()
	val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
	val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
	val context = LocalContext.current
	val uriHandler = LocalUriHandler.current
	val visibleUpdates = (state as? UpdatesUiState.Success)?.updates.orEmpty()
	val installAllCount = viewModel.installAllCount(visibleUpdates)
	val refreshState = rememberHoldToRefreshState()
	val busy = isInstallingAll || hasActiveInstalls
	val buttonVisible by remember(gridState) {
		derivedStateOf {
			val layout = gridState.layoutInfo
			val item = layout.visibleItemsInfo.firstOrNull { it.key == INSTALL_ALL_KEY }
			item != null && isInstallButtonVisible(
				item.offset.y, item.size.height, layout.viewportStartOffset, layout.viewportEndOffset
			)
		}
	}
	val host = refreshHost(busy, installAllCount, buttonVisible)
	val refreshPhase = if (busy) HoldRefreshPhase.Idle else refreshState.phase(isRefreshing)

	LaunchedEffect(Unit) {
		viewModel.onScreenEntered()
	}

	AppScreen {
		UpdatesTopBar(viewModel, refreshEnabled = !busy)
		SelfUpdateDialog(
			update = selfUpdate,
			onUpdate = {
				viewModel.snoozeSelfUpdate(it.versionCode)
				viewModel.install(it, uriHandler)
			},
			onLater = { viewModel.snoozeSelfUpdate(it.versionCode) }
		)
		SourceStatusChipsRow(
			loadingSources = loadingSources,
			failedSources = failedSources,
			onRetrySource = viewModel::retrySource
		)
		if (visibleUpdates.isNotEmpty() || selectedSourceFilter != null) {
			UpdatesFilterSortRow(
				availableSources = availableSources,
				selectedSourceFilter = selectedSourceFilter,
				sortMode = sortMode,
				onSelectSource = viewModel::setSourceFilter,
				onSelectSortMode = viewModel::setSortMode
			)
		}
		HoldToRefreshBox(
			isRefreshing = isRefreshing,
			onRefresh = { viewModel.refresh() },
			enabled = !busy,
			state = refreshState,
			showFloatingIndicator = host == RefreshHost.FLOATING,
			modifier = Modifier.fillMaxSize()
		) {
			state.onLoading {
				LoadingGrid()
			}.onError {
				DefaultErrorScreen()
			}.onSuccess {
				when {
					it.updates.isEmpty() && isRefreshing -> EmptyGrid(
						text = stringResource(R.string.checking_updates),
						tone = AppTone.Accent,
						loading = true
					)
					it.updates.isEmpty() -> EmptyGrid(
						text = stringResource(R.string.updates_empty),
						icon = R.drawable.ic_state_up_to_date,
						tone = AppTone.Success
					)
					else -> Grid(
						viewModel = viewModel,
						updates = it.updates,
						context = context,
						handler = uriHandler,
						gridState = gridState,
						installAllCount = installAllCount,
						isInstallingAll = isInstallingAll,
						refreshPhase = if (host == RefreshHost.BUTTON) refreshPhase else HoldRefreshPhase.Idle,
						refreshActive = isRefreshing || refreshPhase != HoldRefreshPhase.Idle,
						onInstallAll = { viewModel.installAll(visibleUpdates) },
						onCancelInstallAll = { viewModel.cancelInstallAll() }
					)
				}
			}
		}
	}
}

@Composable
private fun SelfUpdateDialog(
	update: AppUpdate?,
	onUpdate: (AppUpdate) -> Unit,
	onLater: (AppUpdate) -> Unit
) {
	if (update == null) return
	val scrollState = rememberScrollState()
	AlertDialog(
		onDismissRequest = { onLater(update) },
		confirmButton = {
			Button(onClick = { onUpdate(update) }) {
				Text(text = stringResource(R.string.self_update_button_update))
			}
		},
		dismissButton = {
			TextButton(onClick = { onLater(update) }) {
				Text(text = stringResource(R.string.self_update_button_later))
			}
		},
		title = {
			Text(
				text = stringResource(R.string.self_update_title),
				style = MaterialTheme.typography.titleLarge,
				color = ApkTheme.colors.textPrimary
			)
		},
		text = {
			Column(modifier = Modifier
				.fillMaxWidth()
				.verticalScroll(scrollState)) {
				Text(
					text = stringResource(R.string.self_update_message, update.version, update.versionCode),
					style = MaterialTheme.typography.bodyLarge,
					color = ApkTheme.colors.textSecondary,
					fontWeight = FontWeight.Medium
				)
				if (update.whatsNew.isNotBlank()) {
					Text(
						text = stringResource(R.string.self_update_whats_new),
						style = MaterialTheme.typography.titleMedium,
						color = ApkTheme.colors.textPrimary,
						modifier = Modifier.padding(top = 16.dp)
					)
					ReleaseNotesContent(
						markdown = update.whatsNew,
						modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
						stripSelfUpdateHeader = true
					)
				}
			}
		}
	)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatesTopBar(viewModel: UpdatesViewModel, refreshEnabled: Boolean = true) {
	var isSearchMode by rememberSaveable { mutableStateOf(false) }
	val query by viewModel.filterQuery.collectAsStateWithLifecycle()
	val focusRequester = remember { FocusRequester() }

	if (isSearchMode) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.statusBarsPadding()
				.heightIn(min = 64.dp)
				.padding(horizontal = 12.dp, vertical = 10.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp)
		) {
			IconButton(onClick = {
				isSearchMode = false
				viewModel.setFilterQuery("")
			}) {
				Icon(
					Icons.AutoMirrored.Filled.ArrowBack,
					contentDescription = stringResource(R.string.back),
					tint = ApkTheme.colors.textSecondary
				)
			}
			OutlinedTextField(
				value = query,
				onValueChange = { viewModel.setFilterQuery(it) },
				modifier = Modifier
					.weight(1f)
					.focusRequester(focusRequester),
				placeholder = { Text(stringResource(R.string.filter_updates)) },
				colors = OutlinedTextFieldDefaults.colors(
					focusedBorderColor = ApkTheme.colors.accent.copy(alpha = 0.55f),
					unfocusedBorderColor = ApkTheme.colors.divider,
					focusedContainerColor = ApkTheme.colors.surfaceElevated,
					unfocusedContainerColor = ApkTheme.colors.surfaceElevated,
					focusedTextColor = ApkTheme.colors.textPrimary,
					unfocusedTextColor = ApkTheme.colors.textPrimary,
					focusedPlaceholderColor = ApkTheme.colors.textTertiary,
					unfocusedPlaceholderColor = ApkTheme.colors.textTertiary,
					cursorColor = ApkTheme.colors.accent
				),
				shape = ApkTheme.shapes.lg,
				maxLines = 1,
				singleLine = true,
				trailingIcon = {
					if (query.isNotEmpty()) {
						IconButton(onClick = { viewModel.setFilterQuery("") }) {
							Icon(
								Icons.Default.Close,
								contentDescription = stringResource(R.string.clear),
								tint = ApkTheme.colors.textSecondary
							)
						}
					}
				}
			)
		}
		LaunchedEffect(Unit) {
			focusRequester.requestFocus()
		}
	} else {
		val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
		AppTopBar(title = stringResource(R.string.tab_updates)) {
			IconButton(onClick = { isSearchMode = true }) {
				Icon(Icons.Default.Search, contentDescription = stringResource(R.string.tab_search))
			}
			if (isRefreshing) {
				IconButton(onClick = { viewModel.cancelRefresh() }) {
					Icon(
						Icons.Default.Close,
						contentDescription = stringResource(R.string.cancel_refresh_updates),
						tint = ApkTheme.colors.accent
					)
				}
			} else {
				IconButton(enabled = refreshEnabled, onClick = { viewModel.refresh() }) {
					RefreshIcon(stringResource(R.string.refresh_updates))
				}
			}
		}
	}
}

@Composable
fun Grid(
	viewModel: UpdatesViewModel,
	updates: List<GroupedAppUpdate>,
	context: Context,
	handler: UriHandler,
	gridState: LazyGridState,
	installAllCount: Int,
	isInstallingAll: Boolean,
	refreshPhase: HoldRefreshPhase,
	refreshActive: Boolean,
	onInstallAll: () -> Unit,
	onCancelInstallAll: () -> Unit
) {
	val compactMode by viewModel.useCompactView.collectAsStateWithLifecycle()
	val expandCardsByDefault by viewModel.expandCardsByDefault.collectAsStateWithLifecycle()
	val showWhatsNewOnCards by viewModel.showWhatsNewOnCards.collectAsStateWithLifecycle()
	val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
	val portraitColumns by viewModel.portraitColumns.collectAsStateWithLifecycle()
	val landscapeColumns by viewModel.landscapeColumns.collectAsStateWithLifecycle()
	val swipeIgnoreEnabled by viewModel.swipeIgnoreEnabled.collectAsStateWithLifecycle()
	val swipeIgnoreDirection by viewModel.swipeIgnoreDirection.collectAsStateWithLifecycle()
	val pinnedAppSources by viewModel.pinnedAppSources.collectAsStateWithLifecycle()
	var pendingDownload by remember { mutableStateOf<AppUpdate?>(null) }
	var choiceDialogState by remember { mutableStateOf<Pair<AppUpdate, Boolean>?>(null) }
	val requestStoragePermission = rememberStoragePermissionAction {
		pendingDownload?.let { downloadUpdate(context, viewModel, it) }
		pendingDownload = null
	}
	val runDownload: (AppUpdate) -> Unit = { update ->
		pendingDownload = update
		requestStoragePermission()
	}
	val installAction: (AppUpdate) -> Unit = { update ->
		if (update.downloadChoices.size > 1) {
			choiceDialogState = update to false
		} else {
			installUpdate(context, viewModel, update, handler)
		}
	}
	val downloadAction: (AppUpdate) -> Unit = { update ->
		if (update.downloadChoices.size > 1) {
			choiceDialogState = update to true
		} else {
			runDownload(update)
		}
	}

	choiceDialogState?.let { (targetUpdate, isSaveMode) ->
		DownloadChoiceDialog(
			update = targetUpdate,
			onDismiss = { choiceDialogState = null },
			onLoadPostNotes = viewModel::loadFourPdaPostNotes,
			onOpenPost = { url -> runCatching { handler.openUri(url) } },
			onSelect = { resolved ->
				choiceDialogState = null
				if (isSaveMode) runDownload(resolved) else installUpdate(context, viewModel, resolved, handler)
			}
		)
	}

	val groupedBySource = remember(updates, sortMode) {
		if (sortMode == UpdatesSortMode.SOURCE) {
			updates.groupBy { it.primary.source.name }
		} else {
			emptyMap()
		}
	}

	InstalledGrid(
		compactMode = compactMode,
		portraitColumns = portraitColumns,
		landscapeColumns = landscapeColumns,
		state = gridState
	) {
		if (installAllCount > 0 || isInstallingAll) {
			item(key = INSTALL_ALL_KEY, span = { GridItemSpan(maxLineSpan) }) {
				// On handoff discard the outgoing capsule instead of fading two indicators at once.
				key(isInstallingAll, refreshActive && refreshPhase == HoldRefreshPhase.Idle) {
					InstallAllButton(
						count = installAllCount,
						isInstalling = isInstallingAll,
						refreshPhase = refreshPhase,
						refreshActive = refreshActive,
						onClick = if (isInstallingAll) onCancelInstallAll else onInstallAll
					)
				}
			}
		}
		if (sortMode == UpdatesSortMode.SOURCE) {
			groupedBySource.forEach { (sourceName, groupItems) ->
				val source = groupItems.first().primary.source
				item(key = "source_header_$sourceName", span = { GridItemSpan(maxLineSpan) }) {
					SourceGroupHeader(source = source, count = groupItems.size)
				}
				items(groupItems, key = { it.packageName }) { grouped ->
					UpdateGridEntry(
						grouped = grouped,
						compactMode = compactMode,
						expandCardsByDefault = expandCardsByDefault,
						showWhatsNewOnCards = showWhatsNewOnCards,
						swipeIgnoreEnabled = swipeIgnoreEnabled,
						swipeIgnoreDirection = swipeIgnoreDirection,
						pinnedSourceName = pinnedAppSources[grouped.packageName],
						viewModel = viewModel,
						handler = handler,
						installAction = installAction,
						downloadAction = downloadAction,
						modifier = Modifier.animateItem()
					)
				}
			}
		} else {
			items(updates, key = { it.packageName }) { grouped ->
				UpdateGridEntry(
					grouped = grouped,
					compactMode = compactMode,
					expandCardsByDefault = expandCardsByDefault,
					showWhatsNewOnCards = showWhatsNewOnCards,
					swipeIgnoreEnabled = swipeIgnoreEnabled,
					swipeIgnoreDirection = swipeIgnoreDirection,
					pinnedSourceName = pinnedAppSources[grouped.packageName],
					viewModel = viewModel,
					handler = handler,
					installAction = installAction,
					downloadAction = downloadAction,
					modifier = Modifier.animateItem()
				)
			}
		}
	}
}

@Composable
private fun UpdateGridEntry(
	grouped: GroupedAppUpdate,
	compactMode: Boolean,
	expandCardsByDefault: Boolean,
	showWhatsNewOnCards: Boolean,
	swipeIgnoreEnabled: Boolean,
	swipeIgnoreDirection: SwipeIgnoreDirection,
	pinnedSourceName: String?,
	viewModel: UpdatesViewModel,
	handler: UriHandler,
	installAction: (AppUpdate) -> Unit,
	downloadAction: (AppUpdate) -> Unit,
	modifier: Modifier = Modifier
) {
	val update = grouped.primary
	SwipeToIgnoreBox(
		confirmLabel = stringResource(R.string.hide_update),
		onIgnore = { viewModel.ignoreVersion(update.id) },
		modifier = modifier,
		enabled = swipeIgnoreEnabled,
		swipeDirection = swipeIgnoreDirection,
		dismissOnIgnore = true,
		shape = ApkTheme.shapes.md
	) {
		if (compactMode) {
			GridItem(
				packageName = update.packageName,
				name = update.name,
				version = update.version,
				uri = null,
				source = update.source,
				onIgnore = { viewModel.ignoreVersion(update.id) },
				onOpenPage = { viewModel.openSourcePage(update, handler) },
				onClick = { installAction(update) },
				updates = grouped.updates,
				onUpdateIgnore = { viewModel.ignoreVersion(it) },
				onUpdateOpenPage = { viewModel.openSourcePage(it, handler) },
				onUpdateClick = { installAction(it) },
				onIgnoreApp = { viewModel.ignoreApp(update.packageName, update.name) },
				onIgnoreAppSource = { viewModel.ignoreAppSource(it) },
				onAllowOnlyAppSource = { viewModel.allowOnlyAppSource(it) }
			)
		} else {
			UpdateItem(
				grouped = grouped,
				compactMode = compactMode,
				onInstall = installAction,
				onIgnoreVersion = { viewModel.ignoreVersion(it) },
				onCancel = { viewModel.cancel(it) },
				onDownload = downloadAction,
				onOpenPage = { viewModel.openSourcePage(it, handler) },
				pinnedSourceName = pinnedSourceName,
				onTogglePinSource = { viewModel.togglePinSource(it) },
				onIgnoreApp = { viewModel.ignoreApp(it.packageName, it.name) },
				onIgnoreAppSource = { viewModel.ignoreAppSource(it) },
				onAllowOnlyAppSource = { viewModel.allowOnlyAppSource(it) },
				defaultExpanded = expandCardsByDefault,
				showWhatsNewCollapsed = showWhatsNewOnCards
			)
		}
	}
}

@Composable
private fun SourceGroupHeader(
	source: Source,
	count: Int
) {
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.padding(top = 6.dp, bottom = 2.dp, start = 2.dp, end = 2.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(8.dp)
	) {
		SourceIcon(source = source, modifier = Modifier.size(18.dp))
		Text(
			text = source.name,
			style = MaterialTheme.typography.titleSmall,
			fontWeight = FontWeight.SemiBold,
			color = ApkTheme.colors.textPrimary
		)
		Surface(
			shape = ApkTheme.shapes.xs,
			color = ApkTheme.colors.surfaceHighlight,
			contentColor = ApkTheme.colors.accent
		) {
			Text(
				text = count.toString(),
				style = MaterialTheme.typography.labelSmall,
				fontWeight = FontWeight.SemiBold,
				modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
			)
		}
		HorizontalDivider(
			modifier = Modifier.weight(1f),
			color = ApkTheme.colors.divider
		)
	}
}

private fun installUpdate(
	context: Context,
	viewModel: UpdatesViewModel,
	update: AppUpdate,
	handler: UriHandler
) {
	if (update.link is Link.BrowserDownload) {
		context.startActivity(UptodownDownloadActivity.intent(context, update, UptodownDownloadActivity.Mode.Install))
	} else {
		viewModel.install(update, handler)
	}
}

private fun downloadUpdate(
	context: Context,
	viewModel: UpdatesViewModel,
	update: AppUpdate
) {
	if (update.link is Link.BrowserDownload) {
		context.startActivity(UptodownDownloadActivity.intent(context, update, UptodownDownloadActivity.Mode.Save))
	} else {
		viewModel.downloadToStorage(update)
	}
}

@Composable
private fun InstallAllButton(
	count: Int,
	isInstalling: Boolean,
	refreshPhase: HoldRefreshPhase,
	refreshActive: Boolean,
	onClick: () -> Unit
) {
	val enabled = count > 0 || isInstalling
	val isRefreshMorph = !isInstalling && refreshPhase !is HoldRefreshPhase.Idle
	val isArmed = refreshPhase is HoldRefreshPhase.Armed
	val displayPhase = rememberLastRefreshPhase(refreshPhase)
	val transition = updateTransition(isRefreshMorph, label = "installAllMorph")
	val canClick = canUseInstallButton(
		isInstalling, count, refreshActive,
		!transition.currentState && !transition.targetState && !transition.isRunning
	)
	val accentColor = if (isInstalling) ApkTheme.colors.error else ApkTheme.colors.accent
	val targetContainerColor = when {
		isInstalling -> ApkTheme.colors.error.copy(alpha = 0.16f)
		isRefreshMorph && isArmed -> ApkTheme.colors.surfaceHighlight
		isRefreshMorph -> ApkTheme.colors.surfaceElevated
		enabled -> ApkTheme.colors.surfaceHighlight
		else -> ApkTheme.colors.surfaceSecondary
	}
	val targetBorderColor = when {
		isInstalling -> accentColor.copy(alpha = 0.42f)
		isRefreshMorph && isArmed -> accentColor.copy(alpha = 0.55f)
		isRefreshMorph -> ApkTheme.colors.divider
		enabled -> accentColor.copy(alpha = 0.42f)
		else -> ApkTheme.colors.divider
	}
	val containerColor by animateColorAsState(
		targetValue = targetContainerColor,
		animationSpec = tween(220),
		label = "installAllContainerColor"
	)
	val borderColor by animateColorAsState(
		targetValue = targetBorderColor,
		animationSpec = tween(220),
		label = "installAllBorderColor"
	)
	val shadowElevation by animateDpAsState(
		targetValue = if (isRefreshMorph) 4.dp else 0.dp,
		animationSpec = tween(220),
		label = "installAllShadowElevation"
	)
	// Reserve space for both labels even at large font scales.
	val typography = MaterialTheme.typography
	val slotHeight = with(LocalDensity.current) {
		maxOf(48.dp, typography.labelLarge.lineHeight.toDp() + 24.dp,
			typography.labelMedium.lineHeight.toDp() + 16.dp)
	}

	Box(
		modifier = Modifier.fillMaxWidth().height(slotHeight),
		contentAlignment = Alignment.Center
	) {
		Surface(
			modifier = Modifier.tvFocusOutline(ApkTheme.shapes.lg, canClick),
			shape = ApkTheme.shapes.lg,
			color = containerColor,
			contentColor = if (enabled) accentColor else ApkTheme.colors.disabled,
			shadowElevation = shadowElevation,
			border = BorderStroke(1.dp, borderColor)
		) {
			transition.AnimatedContent(
				modifier = Modifier.clickable(enabled = canClick, onClick = onClick),
				transitionSpec = {
					val enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.92f, animationSpec = tween(180))
					val exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.92f, animationSpec = tween(140))
					(enter togetherWith exit).using(SizeTransform { _, _ ->
						spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
					})
				},
				contentAlignment = Alignment.Center
			) { showRefresh ->
				if (showRefresh) {
					HoldToRefreshPhaseContent(displayPhase, Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
				} else {
					Row(
						modifier = Modifier.fillMaxWidth().height(slotHeight).padding(horizontal = 16.dp),
						horizontalArrangement = Arrangement.Center,
						verticalAlignment = Alignment.CenterVertically
					) {
						if (isInstalling) {
							CircularProgressIndicator(
								Modifier.size(18.dp),
								color = accentColor,
								strokeWidth = 2.dp
							)
						} else {
							Icon(
								painter = painterResource(R.drawable.ic_install),
								contentDescription = null,
								modifier = Modifier.size(18.dp)
							)
						}
						Spacer(Modifier.width(8.dp))
						Text(
							text = when {
								isInstalling -> stringResource(R.string.settings_custom_repo_cancel)
								count > 0 -> "${stringResource(R.string.update_all)} ($count)"
								else -> stringResource(R.string.update_all)
							},
							maxLines = 1,
							overflow = TextOverflow.Ellipsis,
							style = MaterialTheme.typography.labelLarge
						)
					}
				}
			}
		}
	}
}

@Composable
private fun UpdatesFilterSortRow(
	availableSources: List<Source>,
	selectedSourceFilter: String?,
	sortMode: UpdatesSortMode,
	onSelectSource: (String?) -> Unit,
	onSelectSortMode: (UpdatesSortMode) -> Unit
) {
	var sortMenuExpanded by remember { mutableStateOf(false) }
	val sortLabel = when (sortMode) {
		UpdatesSortMode.NAME -> stringResource(R.string.sort_by_name)
		UpdatesSortMode.SOURCE -> stringResource(R.string.sort_by_source)
	}
	LazyRow(
		modifier = Modifier.fillMaxWidth(),
		contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		item(key = "sort_chip") {
			Box {
				AssistChip(
					onClick = { sortMenuExpanded = true },
					label = { Text(sortLabel, style = MaterialTheme.typography.labelMedium) },
					trailingIcon = {
						Icon(
							Icons.Default.KeyboardArrowDown,
							contentDescription = null,
							modifier = Modifier.size(16.dp)
						)
					},
					colors = AssistChipDefaults.assistChipColors(
						containerColor = ApkTheme.colors.surfaceElevated,
						labelColor = ApkTheme.colors.textPrimary,
						trailingIconContentColor = ApkTheme.colors.textSecondary
					),
					border = AssistChipDefaults.assistChipBorder(
						enabled = true,
						borderColor = ApkTheme.colors.divider
					)
				)
				DropdownMenu(
					expanded = sortMenuExpanded,
					onDismissRequest = { sortMenuExpanded = false }
				) {
					listOf(
						UpdatesSortMode.NAME to R.string.sort_by_name,
						UpdatesSortMode.SOURCE to R.string.sort_by_source
					).forEach { (mode, labelRes) ->
						DropdownMenuItem(
							text = { Text(stringResource(labelRes)) },
							trailingIcon = if (sortMode == mode) {
								{ Icon(Icons.Default.Check, contentDescription = null, tint = ApkTheme.colors.accent) }
							} else null,
							onClick = {
								onSelectSortMode(mode)
								sortMenuExpanded = false
							}
						)
					}
				}
			}
		}
		if (availableSources.size > 1 || selectedSourceFilter != null) {
			item(key = "filter_all") {
				FilterChip(
					selected = selectedSourceFilter == null,
					onClick = { onSelectSource(null) },
					label = { Text(stringResource(R.string.filter_all), style = MaterialTheme.typography.labelMedium) },
					colors = FilterChipDefaults.filterChipColors(
						selectedContainerColor = ApkTheme.colors.accent.copy(alpha = 0.18f),
						selectedLabelColor = ApkTheme.colors.accent
					)
				)
			}
			items(availableSources, key = { "source_${it.name}" }) { source ->
				FilterChip(
					selected = selectedSourceFilter == source.name,
					onClick = { onSelectSource(source.name) },
					label = { Text(source.name, style = MaterialTheme.typography.labelMedium) },
					colors = FilterChipDefaults.filterChipColors(
						selectedContainerColor = ApkTheme.colors.accent.copy(alpha = 0.18f),
						selectedLabelColor = ApkTheme.colors.accent
					)
				)
			}
		}
	}
}
