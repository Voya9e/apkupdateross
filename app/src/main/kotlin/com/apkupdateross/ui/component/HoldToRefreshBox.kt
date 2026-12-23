package com.apkupdateross.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.apkupdateross.R
import com.apkupdateross.ui.theme.ApkTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

sealed interface HoldRefreshPhase {
	data object Idle : HoldRefreshPhase
	data object Pulling : HoldRefreshPhase
	class Holding(val progress: () -> Float) : HoldRefreshPhase
	data object Armed : HoldRefreshPhase
	data object Refreshing : HoldRefreshPhase
}

private const val DEFAULT_HOLD_DURATION_MS = 700L
private const val DRAG_RESISTANCE = 0.45f
private const val MAX_PULL_MULTIPLIER = 1.35f
private val DEFAULT_PULL_THRESHOLD = 116.dp

@Stable
class HoldToRefreshState internal constructor(
	private val thresholdPx: Float,
	private val scope: CoroutineScope
) {
	private val maxPullPx = thresholdPx * MAX_PULL_MULTIPLIER
	internal val pullOffsetPx = Animatable(0f)
	internal val holdProgress = Animatable(0f)
	internal var isArmed by mutableStateOf(false)

	val isPastThreshold by derivedStateOf { pullOffsetPx.value >= thresholdPx }

	// Read the animated fraction only inside the indicator, not in the screen or grid.
	private val holding = HoldRefreshPhase.Holding { holdProgress.value }
	private val gesturePhase by derivedStateOf {
		when {
			isArmed && isPastThreshold -> HoldRefreshPhase.Armed
			isPastThreshold -> holding
			pullOffsetPx.value > 2f -> HoldRefreshPhase.Pulling
			else -> HoldRefreshPhase.Idle
		}
	}

	fun phase(isRefreshing: Boolean): HoldRefreshPhase =
		if (isRefreshing) HoldRefreshPhase.Refreshing else gesturePhase

	internal fun applyDragDelta(deltaY: Float) {
		val next = (pullOffsetPx.value + deltaY * DRAG_RESISTANCE).coerceIn(0f, maxPullPx)
		scope.launch { pullOffsetPx.snapTo(next) }
	}

	internal fun consumeUpwardDrag(deltaY: Float): Float {
		val current = pullOffsetPx.value
		if (current <= 0f || deltaY >= 0f) return 0f
		val next = (current + deltaY).coerceAtLeast(0f)
		val consumed = next - current
		scope.launch { pullOffsetPx.snapTo(next) }
		return consumed
	}

	internal fun resetWithSpring() {
		isArmed = false
		scope.launch {
			holdProgress.snapTo(0f)
			pullOffsetPx.animateTo(
				targetValue = 0f,
				animationSpec = spring(
					dampingRatio = Spring.DampingRatioNoBouncy,
					stiffness = Spring.StiffnessMediumLow
				)
			)
		}
	}
}

@Composable
fun rememberHoldToRefreshState(
	threshold: Dp = DEFAULT_PULL_THRESHOLD
): HoldToRefreshState {
	val density = LocalDensity.current
	val thresholdPx = with(density) { threshold.toPx() }
	val scope = rememberCoroutineScope()
	return remember(thresholdPx, scope) { HoldToRefreshState(thresholdPx, scope) }
}

/**
 * Pull-to-refresh container that requires pulling past [threshold] and holding for
 * [holdDurationMillis] before arming a refresh, preventing accidental refreshes while scrolling.
 */
@Composable
fun HoldToRefreshBox(
	isRefreshing: Boolean,
	onRefresh: () -> Unit,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	threshold: Dp = DEFAULT_PULL_THRESHOLD,
	holdDurationMillis: Long = DEFAULT_HOLD_DURATION_MS,
	state: HoldToRefreshState = rememberHoldToRefreshState(threshold = threshold),
	showFloatingIndicator: Boolean = true,
	content: @Composable BoxScope.() -> Unit
) {
	val haptic = LocalHapticFeedback.current

	LaunchedEffect(state, state.isPastThreshold, enabled, isRefreshing, holdDurationMillis) {
		if (state.isPastThreshold && enabled && !isRefreshing) {
			state.isArmed = false
			state.holdProgress.snapTo(0f)
			state.holdProgress.animateTo(
				targetValue = 1f,
				animationSpec = tween(
					durationMillis = holdDurationMillis.toInt().coerceAtLeast(1),
					easing = LinearEasing
				)
			)
			state.isArmed = true
			haptic.performHapticFeedback(HapticFeedbackType.LongPress)
		} else {
			state.isArmed = false
			state.holdProgress.snapTo(0f)
		}
	}

	LaunchedEffect(state, isRefreshing, enabled) {
		if (!isRefreshing && state.pullOffsetPx.value > 0f) {
			state.resetWithSpring()
		}
	}

	val nestedScrollConnection = remember(state, enabled, isRefreshing, onRefresh) {
		object : NestedScrollConnection {
			override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
				if (!enabled || isRefreshing) return Offset.Zero
				if (source == NestedScrollSource.UserInput && available.y < 0f && state.pullOffsetPx.value > 0f) {
					return Offset(0f, state.consumeUpwardDrag(available.y))
				}
				return Offset.Zero
			}

			override fun onPostScroll(
				consumed: Offset,
				available: Offset,
				source: NestedScrollSource
			): Offset {
				if (!enabled || isRefreshing) return Offset.Zero
				if (source == NestedScrollSource.UserInput && available.y > 0f) {
					state.applyDragDelta(available.y)
					return Offset(0f, available.y)
				}
				return Offset.Zero
			}

			override suspend fun onPreFling(available: Velocity): Velocity {
				if (state.pullOffsetPx.value <= 0f) return Velocity.Zero
				val shouldRefresh = com.apkupdateross.util.shouldRefreshOnRelease(enabled, isRefreshing, state.isArmed, state.isPastThreshold)
				state.resetWithSpring()
				if (shouldRefresh) onRefresh()
				return Velocity(0f, available.y)
			}
		}
	}

	val phase = if (enabled || isRefreshing) state.phase(isRefreshing) else HoldRefreshPhase.Idle

	Box(
		modifier = modifier
			.fillMaxSize()
			.nestedScroll(nestedScrollConnection)
	) {
		content()

		// Remove the overlay immediately when the grid button takes over.
		if (showFloatingIndicator) {
			val displayPhase = rememberLastRefreshPhase(phase)
			AnimatedVisibility(
				visible = phase !is HoldRefreshPhase.Idle,
				enter = fadeIn(tween(120)),
				exit = fadeOut(tween(160)),
				modifier = Modifier
					.align(Alignment.TopCenter)
					.padding(top = 10.dp)
					.offset {
						val visualOffset = if (phase is HoldRefreshPhase.Refreshing) {
							0
						} else {
							(state.pullOffsetPx.value * 0.28f).roundToInt()
						}
						IntOffset(0, visualOffset)
					}
			) {
				HoldToRefreshIndicator(phase = displayPhase)
			}
		}
	}
}

@Composable
internal fun rememberLastRefreshPhase(phase: HoldRefreshPhase): HoldRefreshPhase {
	var previous by remember { mutableStateOf<HoldRefreshPhase>(HoldRefreshPhase.Refreshing) }
	if (phase == HoldRefreshPhase.Idle) return previous
	SideEffect { previous = phase }
	return phase
}

@Composable
private fun HoldToRefreshIndicator(phase: HoldRefreshPhase) {
	val isArmed = phase is HoldRefreshPhase.Armed
	val accentColor = ApkTheme.colors.accent
	val containerColor = if (isArmed) {
		ApkTheme.colors.surfaceHighlight
	} else {
		ApkTheme.colors.surfaceElevated
	}
	val borderColor = if (isArmed) {
		accentColor.copy(alpha = 0.55f)
	} else {
		ApkTheme.colors.divider
	}

	Surface(
		shape = ApkTheme.shapes.lg,
		color = containerColor,
		shadowElevation = 4.dp,
		border = BorderStroke(1.dp, borderColor)
	) {
		HoldToRefreshPhaseContent(
			phase = phase,
			modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
		)
	}
}

@Composable
fun HoldToRefreshPhaseContent(
	phase: HoldRefreshPhase,
	modifier: Modifier = Modifier
) {
	val accentColor = ApkTheme.colors.accent
	Row(
		modifier = modifier,
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(8.dp)
	) {
		when (phase) {
			is HoldRefreshPhase.Refreshing -> {
				CircularProgressIndicator(
					modifier = Modifier.size(16.dp),
					strokeWidth = 2.dp,
					color = accentColor
				)
				Text(
					text = stringResource(R.string.refreshing_updates),
					style = MaterialTheme.typography.labelMedium,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					color = ApkTheme.colors.textPrimary
				)
			}
			is HoldRefreshPhase.Armed -> {
				Icon(
					imageVector = Icons.Default.Check,
					contentDescription = null,
					tint = accentColor,
					modifier = Modifier.size(16.dp)
				)
				Text(
					text = stringResource(R.string.release_to_refresh),
					style = MaterialTheme.typography.labelMedium,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					color = accentColor
				)
			}
			is HoldRefreshPhase.Holding -> {
				CircularProgressIndicator(
					progress = phase.progress,
					modifier = Modifier.size(16.dp),
					strokeWidth = 2.dp,
					color = accentColor,
					trackColor = ApkTheme.colors.divider
				)
				Text(
					text = stringResource(R.string.hold_to_refresh),
					style = MaterialTheme.typography.labelMedium,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					color = ApkTheme.colors.textPrimary
				)
			}
			is HoldRefreshPhase.Pulling -> {
				Icon(
					imageVector = Icons.Default.Refresh,
					contentDescription = null,
					tint = ApkTheme.colors.textSecondary,
					modifier = Modifier.size(16.dp)
				)
				Text(
					text = stringResource(R.string.hold_to_refresh),
					style = MaterialTheme.typography.labelMedium,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					color = ApkTheme.colors.textSecondary
				)
			}
			HoldRefreshPhase.Idle -> Unit
		}
	}
}
