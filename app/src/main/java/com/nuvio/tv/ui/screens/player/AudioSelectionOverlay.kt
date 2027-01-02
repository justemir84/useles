@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.util.languageCodeToName
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun AudioSelectionOverlay(
    visible: Boolean,
    tracks: List<TrackInfo>,
    selectedIndex: Int,
    audioDelayMs: Int,
    audioAmplificationDb: Int,
    isAmplificationAvailable: Boolean,
    centerMixLevelDb: Int,
    isCenterMixAvailable: Boolean,
    nightMode: NightMode,
    isNightModeAvailable: Boolean,
    persistAmplification: Boolean,
    onTrackSelected: (Int) -> Unit,
    onAudioDelayChange: (Int) -> Unit,
    onAmplificationChange: (Int) -> Unit,
    onCenterMixLevelChange: (Int) -> Unit,
    onNightModeChange: (NightMode) -> Unit,
    onPersistAmplificationChange: (Boolean) -> Unit,
    onAddExternalAudio: (DubbingAudioRendition) -> Unit,
    onInspectDub: (String) -> Unit,
    dubRenditions: List<DubbingAudioRendition>,
    isDubInspectLoading: Boolean,
    dubSources: List<DubbingSourceHandoff.Source>,
    onInspectDubSource: (Int) -> Unit,
    isExoDubActive: Boolean,
    dubOffsetMs: Int,
    onSetDubOffsetMs: (Int) -> Unit,
    onStopExternalAudio: () -> Unit,
    isDubDownloading: Boolean,
    dubDownloadProgress: Float?,
    isDubAttached: Boolean,
    isDubAutoSyncLoading: Boolean,
    dubAutoSyncMessage: String?,
    onDubAutoSync: () -> Unit,
    dubSyncMode: com.nuvio.tv.data.local.DubSyncMode,
    dubAttachedUrl: String?,
    dubStatusMessage: String?,
    onSetDubSyncMode: (com.nuvio.tv.data.local.DubSyncMode) -> Unit,
    dubPluginNames: List<String>,
    isDubSourceSearchLoading: Boolean,
    onSearchDubSources: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tracksFocusRequester = remember { FocusRequester() }
    val delayMinusFocusRequester = remember { FocusRequester() }
    val delayPlusFocusRequester = remember { FocusRequester() }
    val ampMinusFocusRequester = remember { FocusRequester() }
    val ampPlusFocusRequester = remember { FocusRequester() }
    val centerMinusFocusRequester = remember { FocusRequester() }
    val centerPlusFocusRequester = remember { FocusRequester() }
    val nightModeFocusRequester = remember { FocusRequester() }
    val persistFocusRequester = remember { FocusRequester() }
    val dubFieldFocusRequester = remember { FocusRequester() }
    val dubAddFocusRequester = remember { FocusRequester() }
    var dubUrl by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val currentDelayMs = audioDelayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    val canDecreaseDelay = currentDelayMs > AUDIO_DELAY_MIN_MS
    val canIncreaseDelay = currentDelayMs < AUDIO_DELAY_MAX_MS
    val currentDb = audioAmplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val canDecreaseAmp = isAmplificationAvailable && currentDb > AUDIO_AMPLIFICATION_MIN_DB
    val canIncreaseAmp = isAmplificationAvailable && currentDb < AUDIO_AMPLIFICATION_MAX_DB
    val currentCenterMixDb = centerMixLevelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    val canDecreaseCenterMix = isCenterMixAvailable && currentCenterMixDb > CENTER_MIX_LEVEL_MIN_DB
    val canIncreaseCenterMix = isCenterMixAvailable && currentCenterMixDb < CENTER_MIX_LEVEL_MAX_DB

    var lastFocusedAudioIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingControlFocusTarget by rememberSaveable {
        mutableStateOf<AudioControlFocusTarget?>(null)
    }

    LaunchedEffect(visible, tracks, selectedIndex) {
        if (!visible) return@LaunchedEffect

        if (tracks.isNotEmpty()) {
            val selectedListIndex = tracks.indexOfFirst { it.index == selectedIndex }.takeIf { it >= 0 } ?: 0
            listState.scrollToItem(selectedListIndex)
            delay(120)
            runCatching { tracksFocusRequester.requestFocus() }
        } else {
            delay(120)
            val initialControlsFocusRequester = when {
                canDecreaseDelay -> delayMinusFocusRequester
                canIncreaseDelay -> delayPlusFocusRequester
                canDecreaseAmp -> ampMinusFocusRequester
                canIncreaseAmp -> ampPlusFocusRequester
                canDecreaseCenterMix -> centerMinusFocusRequester
                canIncreaseCenterMix -> centerPlusFocusRequester
                else -> persistFocusRequester
            }
            runCatching { initialControlsFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(visible, pendingControlFocusTarget, audioAmplificationDb, isAmplificationAvailable) {
        if (!visible) return@LaunchedEffect
        val target = pendingControlFocusTarget ?: return@LaunchedEffect
        val targetCanFocus = when (target) {
            AudioControlFocusTarget.DelayMinus -> canDecreaseDelay
            AudioControlFocusTarget.DelayPlus -> canIncreaseDelay
            AudioControlFocusTarget.AmpMinus -> canDecreaseAmp
            AudioControlFocusTarget.AmpPlus -> canIncreaseAmp
            AudioControlFocusTarget.CenterMinus -> canDecreaseCenterMix
            AudioControlFocusTarget.CenterPlus -> canIncreaseCenterMix
            AudioControlFocusTarget.Persist -> true
        }
        if (!targetCanFocus) return@LaunchedEffect
        val controlFocusRequester = when (target) {
            AudioControlFocusTarget.DelayMinus -> delayMinusFocusRequester
            AudioControlFocusTarget.DelayPlus -> delayPlusFocusRequester
            AudioControlFocusTarget.AmpMinus -> ampMinusFocusRequester
            AudioControlFocusTarget.AmpPlus -> ampPlusFocusRequester
            AudioControlFocusTarget.CenterMinus -> centerMinusFocusRequester
            AudioControlFocusTarget.CenterPlus -> centerPlusFocusRequester
            AudioControlFocusTarget.Persist -> persistFocusRequester
        }
        delay(80)
        controlFocusRequester.requestFocusAfterFrames(frames = 2)
        delay(200)
        runCatching { controlFocusRequester.requestFocus() }
        pendingControlFocusTarget = null
    }

    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
        captureKeys = false,
        contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 28.dp, bottom = 64.dp)
    ) {
        Column(
            modifier = Modifier
                .width(724.dp)
                .align(Alignment.BottomStart)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.Bottom
        ) {
            Text(
                text = stringResource(R.string.audio_dialog_title),
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
                modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm)
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                verticalAlignment = Alignment.Top,
                modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm)
            ) {
                Column(modifier = Modifier.width(444.dp)) {
                    AudioTracksContent(
                        tracks = tracks,
                        selectedIndex = selectedIndex,
                        listState = listState,
                        initialFocusRequester = tracksFocusRequester,
                        rightFocusRequester = when {
                            canDecreaseDelay -> delayMinusFocusRequester
                            canIncreaseDelay -> delayPlusFocusRequester
                            canDecreaseAmp -> ampMinusFocusRequester
                            canIncreaseAmp -> ampPlusFocusRequester
                            canDecreaseCenterMix -> centerMinusFocusRequester
                            canIncreaseCenterMix -> centerPlusFocusRequester
                            else -> persistFocusRequester
                        },
                        onTrackFocused = { lastFocusedAudioIndex = it },
                        onTrackSelected = onTrackSelected
                    )
                }
                Column(modifier = Modifier.width(268.dp)) {
                    AudioControlsContent(
                        audioDelayMs = audioDelayMs,
                        audioAmplificationDb = audioAmplificationDb,
                        isAmplificationAvailable = isAmplificationAvailable,
                        centerMixLevelDb = centerMixLevelDb,
                        isCenterMixAvailable = isCenterMixAvailable,
                        nightMode = nightMode,
                        isNightModeAvailable = isNightModeAvailable,
                        persistAmplification = persistAmplification,
                        delayMinusFocusRequester = delayMinusFocusRequester,
                        delayPlusFocusRequester = delayPlusFocusRequester,
                        ampMinusFocusRequester = ampMinusFocusRequester,
                        ampPlusFocusRequester = ampPlusFocusRequester,
                        centerMinusFocusRequester = centerMinusFocusRequester,
                        centerPlusFocusRequester = centerPlusFocusRequester,
                        nightModeFocusRequester = nightModeFocusRequester,
                        persistFocusRequester = persistFocusRequester,
                        leftFocusRequester = tracksFocusRequester,
                        onAudioDelayChange = onAudioDelayChange,
                        onAmplificationChange = { nextDb, focusTarget ->
                            pendingControlFocusTarget = focusTarget
                            onAmplificationChange(nextDb)
                        },
                        onCenterMixLevelChange = onCenterMixLevelChange,
                        onNightModeChange = onNightModeChange,
                        onPersistAmplificationChange = onPersistAmplificationChange,
                        dubUrl = dubUrl,
                        onDubUrlChange = { dubUrl = it },
                        onAddExternalAudio = onAddExternalAudio,
                        onInspectDub = onInspectDub,
                        onInspectDubSource = onInspectDubSource,
                        dubRenditions = dubRenditions,
                        dubSources = dubSources,
                        isDubInspectLoading = isDubInspectLoading,
                        isExoDubActive = isExoDubActive,
                        dubOffsetMs = dubOffsetMs,
                        onSetDubOffsetMs = onSetDubOffsetMs,
                        onStopExternalAudio = onStopExternalAudio,
                        isDubDownloading = isDubDownloading,
                        dubDownloadProgress = dubDownloadProgress,
                        isDubAttached = isDubAttached,
                        isDubAutoSyncLoading = isDubAutoSyncLoading,
                        dubAutoSyncMessage = dubAutoSyncMessage,
                        onDubAutoSync = onDubAutoSync,
                        dubSyncMode = dubSyncMode,
                        dubAttachedUrl = dubAttachedUrl,
                        dubStatusMessage = dubStatusMessage,
                        onSetDubSyncMode = onSetDubSyncMode,
                        dubPluginNames = dubPluginNames,
                        isDubSourceSearchLoading = isDubSourceSearchLoading,
                        onSearchDubSources = onSearchDubSources,
                        dubFieldFocusRequester = dubFieldFocusRequester,
                        dubAddFocusRequester = dubAddFocusRequester
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioTracksContent(
    tracks: List<TrackInfo>,
    selectedIndex: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    initialFocusRequester: FocusRequester,
    rightFocusRequester: FocusRequester,
    onTrackFocused: (Int) -> Unit,
    onTrackSelected: (Int) -> Unit
) {
    if (tracks.isEmpty()) {
        Text(
            text = stringResource(R.string.audio_lang_default),
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.md)
        )
        return
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm),
        modifier = Modifier
            .heightIn(max = 620.dp)
            .fillMaxWidth()
            // A held key repeats faster than a slow box moves focus here over playback, which
            // starves frames: the list freezes, then jumps on release.
            .dpadRepeatThrottle()
    ) {
        items(items = tracks, key = { track -> track.index }) { track ->
            AudioTrackCard(
                track = track,
                isSelected = track.index == selectedIndex,
                onFocused = { onTrackFocused(track.index) },
                onClick = { onTrackSelected(track.index) },
                rightFocusRequester = rightFocusRequester,
                focusRequester = if (
                    track.index == selectedIndex || (selectedIndex < 0 && track == tracks.firstOrNull())
                ) {
                    initialFocusRequester
                } else {
                    null
                }
            )
        }
    }
}

@Composable
private fun AudioTrackCard(
    track: TrackInfo,
    isSelected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    rightFocusRequester: FocusRequester,
    focusRequester: FocusRequester?
) {
    val metadata = listOfNotNull(
        track.codec,
        track.channelCount?.let { "$it ch" },
        track.sampleRate?.let { "${it / 1000} kHz" }
    ).joinToString(" | ")

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = Role.RadioButton
                this.selected = isSelected
            }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusProperties { end = rightFocusRequester }
            .onFocusChanged { if (it.isFocused) onFocused() },
        colors = CardDefaults.colors(
            containerColor = if (isSelected) NuvioTheme.colors.Secondary else Color.Transparent,
            focusedContainerColor = if (isSelected) NuvioTheme.colors.Secondary else Color.Transparent
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.Transparent),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        val primaryTextColor = if (isSelected) NuvioTheme.colors.OnSecondary else Color.White
        val secondaryTextColor = if (isSelected) {
            NuvioTheme.colors.OnSecondary.copy(alpha = 0.82f)
        } else {
            Color.White.copy(alpha = 0.72f)
        }
        val metadataTextColor = if (isSelected) {
            NuvioTheme.colors.OnSecondary.copy(alpha = 0.72f)
        } else {
            NuvioTheme.colors.TextTertiary
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
            ) {
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = primaryTextColor
                )
                if (!track.language.isNullOrBlank() && track.language != "und") {
                    Text(
                        text = languageCodeToName(track.language),
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryTextColor
                    )
                }
                if (metadata.isNotBlank()) {
                    Text(
                        text = metadata,
                        style = MaterialTheme.typography.bodySmall,
                        color = metadataTextColor
                    )
                }
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = NuvioTheme.colors.OnSecondary
                )
            }
        }
    }
}

@Composable
private fun AudioControlsContent(
    audioDelayMs: Int,
    audioAmplificationDb: Int,
    isAmplificationAvailable: Boolean,
    centerMixLevelDb: Int,
    isCenterMixAvailable: Boolean,
    nightMode: NightMode,
    isNightModeAvailable: Boolean,
    persistAmplification: Boolean,
    delayMinusFocusRequester: FocusRequester,
    delayPlusFocusRequester: FocusRequester,
    ampMinusFocusRequester: FocusRequester,
    ampPlusFocusRequester: FocusRequester,
    centerMinusFocusRequester: FocusRequester,
    centerPlusFocusRequester: FocusRequester,
    nightModeFocusRequester: FocusRequester,
    persistFocusRequester: FocusRequester,
    leftFocusRequester: FocusRequester,
    onAudioDelayChange: (Int) -> Unit,
    onAmplificationChange: (Int, AudioControlFocusTarget) -> Unit,
    onCenterMixLevelChange: (Int) -> Unit,
    onNightModeChange: (NightMode) -> Unit,
    onPersistAmplificationChange: (Boolean) -> Unit,
    dubUrl: String,
    onDubUrlChange: (String) -> Unit,
    onAddExternalAudio: (DubbingAudioRendition) -> Unit,
    onInspectDub: (String) -> Unit,
    dubRenditions: List<DubbingAudioRendition>,
    isDubInspectLoading: Boolean,
    dubSources: List<DubbingSourceHandoff.Source>,
    onInspectDubSource: (Int) -> Unit,
    isExoDubActive: Boolean,
    dubOffsetMs: Int,
    onSetDubOffsetMs: (Int) -> Unit,
    onStopExternalAudio: () -> Unit,
    isDubDownloading: Boolean,
    dubDownloadProgress: Float?,
    isDubAttached: Boolean,
    isDubAutoSyncLoading: Boolean,
    dubAutoSyncMessage: String?,
    onDubAutoSync: () -> Unit,
    dubSyncMode: com.nuvio.tv.data.local.DubSyncMode,
    dubAttachedUrl: String?,
    dubStatusMessage: String?,
    onSetDubSyncMode: (com.nuvio.tv.data.local.DubSyncMode) -> Unit,
    dubPluginNames: List<String>,
    isDubSourceSearchLoading: Boolean,
    onSearchDubSources: (Boolean) -> Unit,
    dubFieldFocusRequester: FocusRequester,
    dubAddFocusRequester: FocusRequester
) {
    val currentDelayMs = audioDelayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    val canDecreaseDelay = currentDelayMs > AUDIO_DELAY_MIN_MS
    val canIncreaseDelay = currentDelayMs < AUDIO_DELAY_MAX_MS
    val currentDb = audioAmplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val canDecreaseAmp = isAmplificationAvailable && currentDb > AUDIO_AMPLIFICATION_MIN_DB
    val canIncreaseAmp = isAmplificationAvailable && currentDb < AUDIO_AMPLIFICATION_MAX_DB
    val currentCenterMixDb = centerMixLevelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    val canDecreaseCenterMix = isCenterMixAvailable && currentCenterMixDb > CENTER_MIX_LEVEL_MIN_DB
    val canIncreaseCenterMix = isCenterMixAvailable && currentCenterMixDb < CENTER_MIX_LEVEL_MAX_DB

    val belowCenterFocusRequester = if (isNightModeAvailable) {
        nightModeFocusRequester
    } else {
        persistFocusRequester
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val firstDelayFocusRequester = if (canDecreaseDelay) {
        delayMinusFocusRequester
    } else {
        delayPlusFocusRequester
    }
    val firstAmpFocusRequester = when {
        canDecreaseAmp -> ampMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        else -> belowCenterFocusRequester
    }
    val firstCenterFocusRequester = when {
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        else -> belowCenterFocusRequester
    }
    val persistUpFocusRequester = when {
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        canDecreaseAmp -> ampMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseDelay -> delayMinusFocusRequester
        else -> delayPlusFocusRequester
    }
    val delayPlusLeftFocusRequester = if (canDecreaseDelay) {
        delayMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val ampPlusLeftFocusRequester = if (canDecreaseAmp) {
        ampMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val centerPlusLeftFocusRequester = if (canDecreaseCenterMix) {
        centerMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val persistLeftFocusRequester = when {
        canIncreaseCenterMix -> centerPlusFocusRequester
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseAmp -> ampMinusFocusRequester
        else -> leftFocusRequester
    }
    val centerHelperText = if (isCenterMixAvailable) {
        stringResource(R.string.audio_center_mix_help)
    } else {
        stringResource(R.string.audio_center_mix_unavailable)
    }

    val amplificationHelperText = when {
        !isAmplificationAvailable -> stringResource(R.string.audio_mix_unavailable)
        persistAmplification -> stringResource(
            R.string.audio_mix_range_saved,
            AUDIO_AMPLIFICATION_MIN_DB,
            AUDIO_AMPLIFICATION_MAX_DB
        )
        else -> stringResource(
            R.string.audio_mix_range,
            AUDIO_AMPLIFICATION_MIN_DB,
            AUDIO_AMPLIFICATION_MAX_DB
        )
    }

    // Scrolls when the controls are taller than the overlay; focus brings the focused control into view.
    val delayBarFocusRequester = remember { FocusRequester() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AdjustmentSection(
            title = stringResource(R.string.audio_delay_label),
            valueText = formatAudioDelay(currentDelayMs),
            helperText = stringResource(
                R.string.audio_delay_range,
                AUDIO_DELAY_MIN_MS / 1000f,
                AUDIO_DELAY_MAX_MS / 1000f
            ),
            canDecrease = canDecreaseDelay,
            canIncrease = canIncreaseDelay,
            minusFocusRequester = delayMinusFocusRequester,
            plusFocusRequester = delayPlusFocusRequester,
            minusLeftFocusRequester = leftFocusRequester,
            plusLeftFocusRequester = delayPlusLeftFocusRequester,
            upFocusRequester = null,
            downFocusRequester = delayBarFocusRequester,
            sliderContent = {
                DelayBar(
                    valueMs = currentDelayMs,
                    minMs = AUDIO_DELAY_MIN_MS,
                    maxMs = AUDIO_DELAY_MAX_MS,
                    focusRequester = delayBarFocusRequester,
                    upFocusRequester = delayPlusFocusRequester,
                    downFocusRequester = firstAmpFocusRequester,
                    onValueChange = onAudioDelayChange
                )
            },
            onDecrease = {
                val nextDelayMs = currentDelayMs - AUDIO_DELAY_STEP_MS
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs <= AUDIO_DELAY_MIN_MS && canIncreaseDelay) {
                    runCatching { delayPlusFocusRequester.requestFocus() }
                }
            },
            onIncrease = {
                val nextDelayMs = currentDelayMs + AUDIO_DELAY_STEP_MS
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs >= AUDIO_DELAY_MAX_MS && canDecreaseDelay) {
                    runCatching { delayMinusFocusRequester.requestFocus() }
                }
            },
            onDecreaseHold = { stepMs ->
                val nextDelayMs = currentDelayMs - stepMs
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs <= AUDIO_DELAY_MIN_MS && canIncreaseDelay) {
                    runCatching { delayPlusFocusRequester.requestFocus() }
                }
            },
            onIncreaseHold = { stepMs ->
                val nextDelayMs = currentDelayMs + stepMs
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs >= AUDIO_DELAY_MAX_MS && canDecreaseDelay) {
                    runCatching { delayMinusFocusRequester.requestFocus() }
                }
            }
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AdjustmentSection(
                title = stringResource(R.string.audio_mix_label),
                valueText = stringResource(R.string.audio_mix_value_db, currentDb),
                helperText = amplificationHelperText,
                canDecrease = canDecreaseAmp,
                canIncrease = canIncreaseAmp,
                minusFocusRequester = ampMinusFocusRequester,
                plusFocusRequester = ampPlusFocusRequester,
                minusLeftFocusRequester = leftFocusRequester,
                plusLeftFocusRequester = ampPlusLeftFocusRequester,
                upFocusRequester = firstDelayFocusRequester,
                downFocusRequester = firstCenterFocusRequester,
                onDecrease = {
                    val nextDb = currentDb - 1
                    val target = if (nextDb <= AUDIO_AMPLIFICATION_MIN_DB && canIncreaseAmp) {
                        AudioControlFocusTarget.AmpPlus
                    } else {
                        AudioControlFocusTarget.AmpMinus
                    }
                    onAmplificationChange(nextDb, target)
                    if (nextDb <= AUDIO_AMPLIFICATION_MIN_DB && canIncreaseAmp) {
                        runCatching { ampPlusFocusRequester.requestFocus() }
                    }
                },
                onIncrease = {
                    val nextDb = currentDb + 1
                    val target = if (nextDb >= AUDIO_AMPLIFICATION_MAX_DB && canDecreaseAmp) {
                        AudioControlFocusTarget.AmpMinus
                    } else {
                        AudioControlFocusTarget.AmpPlus
                    }
                    onAmplificationChange(nextDb, target)
                    if (nextDb >= AUDIO_AMPLIFICATION_MAX_DB && canDecreaseAmp) {
                        runCatching { ampMinusFocusRequester.requestFocus() }
                    }
                }
            )

            AdjustmentSection(
                title = stringResource(R.string.audio_center_mix_label),
                valueText = stringResource(R.string.audio_center_mix_value_db, currentCenterMixDb),
                helperText = centerHelperText,
                canDecrease = canDecreaseCenterMix,
                canIncrease = canIncreaseCenterMix,
                minusFocusRequester = centerMinusFocusRequester,
                plusFocusRequester = centerPlusFocusRequester,
                minusLeftFocusRequester = leftFocusRequester,
                plusLeftFocusRequester = centerPlusLeftFocusRequester,
                upFocusRequester = firstAmpFocusRequester,
                downFocusRequester = belowCenterFocusRequester,
                onDecrease = {
                    val nextDb = currentCenterMixDb - 1
                    onCenterMixLevelChange(nextDb)
                    if (nextDb <= CENTER_MIX_LEVEL_MIN_DB && canIncreaseCenterMix) {
                        runCatching { centerPlusFocusRequester.requestFocus() }
                    }
                },
                onIncrease = {
                    val nextDb = currentCenterMixDb + 1
                    onCenterMixLevelChange(nextDb)
                    if (nextDb >= CENTER_MIX_LEVEL_MAX_DB && canDecreaseCenterMix) {
                        runCatching { centerMinusFocusRequester.requestFocus() }
                    }
                }
            )

            if (isNightModeAvailable) {
                val nightModeOn = nightMode != NightMode.OFF
                Card(
                    onClick = {
                        val levels = NightMode.entries
                        onNightModeChange(levels[(levels.indexOf(nightMode) + 1) % levels.size])
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nightModeFocusRequester)
                        .focusProperties {
                            start = persistLeftFocusRequester
                            up = persistUpFocusRequester
                            down = persistFocusRequester
                        },
                    colors = CardDefaults.colors(
                        containerColor = if (nightModeOn) NuvioTheme.colors.Secondary else Color.Transparent,
                        focusedContainerColor = if (nightModeOn) NuvioTheme.colors.Secondary else Color.Transparent
                    ),
                    shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                    border = CardDefaults.border(
                        border = Border(
                            border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                        ),
                        focusedBorder = Border(
                            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                        )
                    ),
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
                ) {
                    Text(
                        text = stringResource(R.string.audio_night_mode_value, nightModeLevelLabel(nightMode)),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (nightModeOn) NuvioTheme.colors.OnSecondary else Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            Card(
                onClick = { onPersistAmplificationChange(!persistAmplification) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(persistFocusRequester)
                    .semantics {
                        role = Role.Switch
                        toggleableState = if (persistAmplification) {
                            ToggleableState.On
                        } else {
                            ToggleableState.Off
                        }
                    }
                    .focusProperties {
                        start = persistLeftFocusRequester
                        up = if (isNightModeAvailable) nightModeFocusRequester else persistUpFocusRequester
                        down = dubFieldFocusRequester
                    },
                colors = CardDefaults.colors(
                    containerColor = if (persistAmplification) NuvioTheme.colors.Secondary else Color.Transparent,
                    focusedContainerColor = if (persistAmplification) NuvioTheme.colors.Secondary else Color.Transparent
                ),
                shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                border = CardDefaults.border(
                    border = Border(
                        border = BorderStroke(NuvioTheme.spacing.xxs, Color.Transparent),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    ),
                    focusedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
                ),
                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
            ) {
                Text(
                    text = if (persistAmplification) {
                        stringResource(R.string.audio_mix_persist_on)
                    } else {
                        stringResource(R.string.audio_mix_persist_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (persistAmplification) NuvioTheme.colors.OnSecondary else Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }

            Text(
                text = stringResource(R.string.audio_dub_section),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
            )

            if (isDubDownloading) {
                val progressText = dubDownloadProgress?.let { progress ->
                    stringResource(R.string.audio_dub_downloading_progress, (progress * 100).toInt())
                } ?: stringResource(R.string.audio_dub_downloading)
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.92f)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(percent = 50))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(dubDownloadProgress ?: 0f)
                            .fillMaxHeight()
                            .background(NuvioTheme.colors.Secondary, RoundedCornerShape(percent = 50))
                    )
                }
            }

            if (dubSources.isNotEmpty() || dubPluginNames.isNotEmpty()) {
                val otherLabel = stringResource(R.string.audio_dub_source_other)
                fun groupNameOf(source: DubbingSourceHandoff.Source): String =
                    source.groupName.takeIf { it.isNotBlank() } ?: otherLabel
                // Every installed plugin repository gets a tab, even one that returned no
                // streams yet; tapping such a tab runs a fresh search for this title.
                val allGroupNames = (dubPluginNames + dubSources.map { groupNameOf(it) })
                    .filter { it.isNotBlank() }
                    .distinctBy { it.lowercase() }
                var selectedGroup by rememberSaveable(dubSources, dubPluginNames) {
                    mutableStateOf<String?>(null)
                }
                val visibleSources = dubSources.withIndex().filter { (_, source) ->
                    selectedGroup == null || groupNameOf(source) == selectedGroup
                }

                Text(
                    text = stringResource(R.string.audio_dub_sources_title),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f)
                )
                if (dubStatusMessage != null && !isDubAttached) {
                    Text(
                        text = dubStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                }
                if (isDubAttached) {
                    Text(
                        text = stringResource(R.string.audio_dub_active, formatAudioDelay(dubOffsetMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                    if (dubStatusMessage != null) {
                        Text(
                            text = dubStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.92f)
                        )
                    }
                    if (dubAutoSyncMessage != null) {
                        Text(
                            text = dubAutoSyncMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        DubGroupChip(
                            label = stringResource(
                                if (isDubAutoSyncLoading) {
                                    R.string.audio_dub_autosync_running
                                } else {
                                    R.string.audio_dub_autosync
                                }
                            ),
                            isSelected = false,
                            onClick = { if (!isDubAutoSyncLoading) onDubAutoSync() },
                            focusRequester = null
                        )
                        DubGroupChip(
                            label = stringResource(
                                R.string.audio_dub_sync_mode_label,
                                stringResource(
                                    if (dubSyncMode == com.nuvio.tv.data.local.DubSyncMode.AUTO) {
                                        R.string.titanium_sync_auto
                                    } else {
                                        R.string.titanium_sync_manual
                                    }
                                )
                            ),
                            isSelected = false,
                            onClick = {
                                onSetDubSyncMode(
                                    if (dubSyncMode == com.nuvio.tv.data.local.DubSyncMode.AUTO) {
                                        com.nuvio.tv.data.local.DubSyncMode.MANUAL
                                    } else {
                                        com.nuvio.tv.data.local.DubSyncMode.AUTO
                                    }
                                )
                            },
                            focusRequester = null
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        DubGroupChip(
                            label = "-500 ms",
                            isSelected = false,
                            onClick = { onSetDubOffsetMs(dubOffsetMs - 500) },
                            focusRequester = null
                        )
                        DubGroupChip(
                            label = "-100 ms",
                            isSelected = false,
                            onClick = { onSetDubOffsetMs(dubOffsetMs - 100) },
                            focusRequester = null
                        )
                        DubGroupChip(
                            label = "+100 ms",
                            isSelected = false,
                            onClick = { onSetDubOffsetMs(dubOffsetMs + 100) },
                            focusRequester = null
                        )
                        DubGroupChip(
                            label = "+500 ms",
                            isSelected = false,
                            onClick = { onSetDubOffsetMs(dubOffsetMs + 500) },
                            focusRequester = null
                        )
                        DubGroupChip(
                            label = stringResource(R.string.audio_dub_remove),
                            isSelected = false,
                            onClick = onStopExternalAudio,
                            focusRequester = null
                        )
                    }
                }
                if (allGroupNames.size > 1) {
                    // Same shape as the stream screen's source tabs: one chip per plugin or
                    // addon, plus "All", so a long list is narrowed before it is scrolled.
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        DubGroupChip(
                            label = stringResource(R.string.audio_dub_sources_all),
                            isSelected = selectedGroup == null,
                            onClick = { selectedGroup = null },
                            focusRequester = dubFieldFocusRequester
                        )
                        DubGroupChip(
                            label = stringResource(R.string.audio_dub_reload),
                            isSelected = false,
                            onClick = {
                                if (!isDubSourceSearchLoading) onSearchDubSources(true)
                            },
                            focusRequester = null
                        )
                        allGroupNames.forEach { name ->
                            DubGroupChip(
                                label = name,
                                isSelected = selectedGroup == name,
                                onClick = {
                                    selectedGroup = name
                                    if (dubSources.none { groupNameOf(it) == name } &&
                                        !isDubSourceSearchLoading
                                    ) {
                                        onSearchDubSources(false)
                                    }
                                },
                                focusRequester = null
                            )
                        }
                    }
                }
                visibleSources.forEachIndexed { visibleIndex, (sourceIndex, source) ->
                    DubSourceCard(
                        source = source,
                        onClick = { onInspectDubSource(sourceIndex) },
                        focusRequester = if (allGroupNames.size <= 1 && visibleIndex == 0) {
                            dubFieldFocusRequester
                        } else {
                            null
                        }
                    )
                }
                if (isDubSourceSearchLoading) {
                    Text(
                        text = stringResource(R.string.audio_dub_searching_sources),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                } else if (selectedGroup != null && visibleSources.isEmpty()) {
                    Text(
                        text = stringResource(R.string.audio_dub_no_sources),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
            } else {
            BasicTextField(
                value = dubUrl,
                onValueChange = onDubUrlChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                textStyle = MaterialTheme.typography.bodySmall.copy(color = Color.White),
                cursorBrush = SolidColor(NuvioTheme.colors.Secondary),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(dubFieldFocusRequester)
                    .focusProperties {
                        up = persistFocusRequester
                        down = dubAddFocusRequester
                    }
                    // The remote's Enter would otherwise stay in the text field: move to the
                    // button below instead, so the URL can be submitted without leaving the field.
                    .onPreviewKeyEvent { event ->
                        val isSubmitKey = event.key == Key.Enter || event.key == Key.DirectionCenter
                        if (event.type == KeyEventType.KeyDown && isSubmitKey) {
                            keyboardController?.hide()
                            focusManager.moveFocus(FocusDirection.Down)
                            true
                        } else {
                            false
                        }
                    }
                    .background(
                        Color.White.copy(alpha = 0.08f),
                        RoundedCornerShape(NuvioTheme.radii.md)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                decorationBox = { innerTextField ->
                    if (dubUrl.isBlank()) {
                        Text(
                            text = stringResource(R.string.audio_dub_url_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.4f)
                        )
                    }
                    innerTextField()
                }
            )

            Card(
                onClick = {
                    val url = dubUrl.trim()
                    if (url.isNotEmpty()) onInspectDub(url)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(dubAddFocusRequester)
                    .focusProperties { up = dubFieldFocusRequester },
                colors = CardDefaults.colors(
                    containerColor = Color.Transparent,
                    focusedContainerColor = NuvioTheme.colors.Secondary
                ),
                shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                border = CardDefaults.border(
                    border = Border(
                        border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    ),
                    focusedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
                ),
                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
            ) {
                Text(
                    text = stringResource(R.string.audio_dub_inspect),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
            }

            if (isDubInspectLoading) {
                Text(
                    text = stringResource(R.string.audio_dub_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
                )
            }

            if (dubRenditions.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.audio_dub_tracks_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
                )
                dubRenditions.forEach { rendition ->
                    DubRenditionCard(
                        rendition = rendition,
                        isAttached = rendition.url == dubAttachedUrl,
                        onClick = { onAddExternalAudio(rendition) }
                    )
                }
            }
        }
    }
}

/** One audio track found in the dubbing source; tapping it attaches it to playback. */
@Composable
private fun DubRenditionCard(
    rendition: DubbingAudioRendition,
    isAttached: Boolean = false,
    onClick: () -> Unit
) {
    val languageLabel = rendition.language?.let { languageCodeToName(it) }
    var isFocused by remember { mutableStateOf(false) }
    val darkText = isAttached || isFocused
    val primaryTextColor = if (darkText) NuvioTheme.colors.OnSecondary else Color.White
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = if (isAttached) {
                NuvioTheme.colors.Secondary
            } else {
                NuvioTheme.colors.Secondary.copy(alpha = 0.18f)
            },
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rendition.name ?: languageLabel
                        ?: stringResource(R.string.audio_dub_track_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = primaryTextColor
                )
                val qualityLabel = rendition.qualityLabel
                if (qualityLabel != null) {
                    Text(
                        text = qualityLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (darkText) {
                            NuvioTheme.colors.OnSecondary.copy(alpha = 0.82f)
                        } else {
                            Color.White.copy(alpha = 0.72f)
                        }
                    )
                }
            }
            if (rendition.isDefault) {
                Text(
                    text = stringResource(R.string.audio_dub_default),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (darkText) {
                        NuvioTheme.colors.OnSecondary.copy(alpha = 0.82f)
                    } else {
                        Color.White.copy(alpha = 0.7f)
                    }
                )
            }
        }
    }
}

/** One handed-over stream the dubbing picker can inspect for its audio tracks. */
@Composable
private fun DubSourceCard(
    source: DubbingSourceHandoff.Source,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        colors = CardDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                text = source.label,
                style = MaterialTheme.typography.bodySmall,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else Color.White
            )
            val addonName = source.addonName
            if (!addonName.isNullOrBlank()) {
                Text(
                    text = addonName,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isFocused) {
                        NuvioTheme.colors.OnSecondary.copy(alpha = 0.82f)
                    } else {
                        Color.White.copy(alpha = 0.72f)
                    }
                )
            }
        }
    }
}

/** One source filter chip above the dubbing stream list, like the stream screen's tabs. */
@Composable
private fun DubGroupChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester?
) {
    Card(
        onClick = onClick,
        modifier = Modifier.then(
            if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
        ),
        colors = CardDefaults.colors(
            containerColor = if (isSelected) NuvioTheme.colors.Secondary else Color.Transparent,
            focusedContainerColor = if (isSelected) {
                NuvioTheme.colors.Secondary
            } else {
                NuvioTheme.colors.Secondary.copy(alpha = 0.3f)
            }
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (isSelected) NuvioTheme.colors.OnSecondary else Color.White,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}

/** Left/right on the remote slides the delay; the filled part shows the position in the range. */
@Composable
private fun DelayBar(
    valueMs: Int,
    minMs: Int,
    maxMs: Int,
    focusRequester: FocusRequester,
    upFocusRequester: FocusRequester,
    downFocusRequester: FocusRequester?,
    onValueChange: (Int) -> Unit,
    stepMs: Int = AUDIO_DELAY_STEP_MS
) {
    var isFocused by remember { mutableStateOf(false) }
    val fraction = ((valueMs - minMs).toFloat() / (maxMs - minMs)).coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .focusRequester(focusRequester)
            .focusProperties {
                up = upFocusRequester
                downFocusRequester?.let { down = it }
            }
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> {
                        onValueChange((valueMs - stepMs).coerceIn(minMs, maxMs))
                        true
                    }
                    Key.DirectionRight -> {
                        onValueChange((valueMs + stepMs).coerceIn(minMs, maxMs))
                        true
                    }
                    else -> false
                }
            }
            .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(percent = 50)),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(
                    if (isFocused) {
                        NuvioTheme.colors.Secondary
                    } else {
                        NuvioTheme.colors.Secondary.copy(alpha = 0.55f)
                    },
                    RoundedCornerShape(percent = 50)
                )
        )
    }
}

@Composable
private fun AdjustmentSection(
    title: String,
    valueText: String,
    helperText: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    minusFocusRequester: FocusRequester,
    plusFocusRequester: FocusRequester,
    minusLeftFocusRequester: FocusRequester,
    plusLeftFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester?,
    downFocusRequester: FocusRequester?,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onDecreaseHold: ((Int) -> Unit)? = null,
    onIncreaseHold: ((Int) -> Unit)? = null,
    /** Extra control drawn under the step buttons, e.g. the delay slider. */
    sliderContent: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.92f)
        )

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StepCard(
                icon = Icons.Default.Remove,
                contentDescription = stringResource(R.string.cd_decrease),
                enabled = canDecrease,
                focusRequester = minusFocusRequester,
                leftFocusRequester = minusLeftFocusRequester,
                rightFocusRequester = if (canIncrease) plusFocusRequester else FocusRequester.Default,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                onClick = onDecrease,
                onHoldTick = onDecreaseHold
            )
            StepCard(
                icon = Icons.Default.Add,
                contentDescription = stringResource(R.string.cd_increase),
                enabled = canIncrease,
                focusRequester = plusFocusRequester,
                leftFocusRequester = plusLeftFocusRequester,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                onClick = onIncrease,
                onHoldTick = onIncreaseHold
            )
        }

        sliderContent?.invoke()

        Text(
            text = helperText,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.66f)
        )
    }
}

@Composable
private fun StepCard(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    focusRequester: FocusRequester,
    leftFocusRequester: FocusRequester,
    rightFocusRequester: FocusRequester = FocusRequester.Default,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    onClick: () -> Unit,
    onHoldTick: ((Int) -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }

    if (onHoldTick != null) {
        val isPressed by interactionSource.collectIsPressedAsState()
        val latestOnHoldTick by rememberUpdatedState(onHoldTick)
        LaunchedEffect(isPressed, enabled) {
            if (!isPressed || !enabled) return@LaunchedEffect
            // Let the initial click apply its normal (small) step; only start
            // auto-repeating once the button has been held down continuously.
            // The repeat step itself ramps up the longer the hold continues:
            // AUDIO_DELAY_HOLD_STEP_MS after AUDIO_DELAY_HOLD_THRESHOLD_MS,
            // then AUDIO_DELAY_HOLD_FAST_STEP_MS after AUDIO_DELAY_HOLD_FAST_THRESHOLD_MS.
            delay(AUDIO_DELAY_HOLD_THRESHOLD_MS)
            var heldMs = AUDIO_DELAY_HOLD_THRESHOLD_MS
            while (isActive) {
                val step = if (heldMs >= AUDIO_DELAY_HOLD_FAST_THRESHOLD_MS) {
                    AUDIO_DELAY_HOLD_FAST_STEP_MS
                } else {
                    AUDIO_DELAY_HOLD_STEP_MS
                }
                latestOnHoldTick(step)
                delay(AUDIO_DELAY_HOLD_REPEAT_INTERVAL_MS)
                heldMs += AUDIO_DELAY_HOLD_REPEAT_INTERVAL_MS
            }
        }
    }

    Card(
        onClick = {
            if (enabled) {
                onClick()
            }
        },
        interactionSource = interactionSource,
        modifier = Modifier
            .width(NuvioTheme.spacing.huge)
            .focusRequester(focusRequester)
            .focusProperties {
                canFocus = enabled
                start = leftFocusRequester
                end = rightFocusRequester
                upFocusRequester?.let { up = it }
                downFocusRequester?.let { down = it }
            },
        colors = CardDefaults.colors(
            containerColor = if (enabled) Color.Transparent else Color.White.copy(alpha = 0.06f),
            focusedContainerColor = if (enabled) Color.Transparent else Color.White.copy(alpha = 0.06f)
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, if (enabled) Color.White.copy(alpha = 0.18f) else Color.Transparent),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(
                    width = NuvioTheme.spacing.xxs,
                    alpha = if (enabled) 1f else 0f
                ),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) Color.White else Color.White.copy(alpha = 0.35f)
            )
        }
    }
}

@Composable
private fun nightModeLevelLabel(mode: NightMode): String = when (mode) {
    NightMode.OFF -> stringResource(R.string.audio_night_mode_off)
    NightMode.LIGHT -> stringResource(R.string.audio_night_mode_light)
    NightMode.MEDIUM -> stringResource(R.string.audio_night_mode_medium)
    NightMode.STRONG -> stringResource(R.string.audio_night_mode_strong)
}

private enum class AudioControlFocusTarget {
    DelayMinus,
    DelayPlus,
    AmpMinus,
    AmpPlus,
    CenterMinus,
    CenterPlus,
    Persist
}

internal fun formatAudioDelay(delayMs: Int): String {
    return if (delayMs == 0) {
        String.format(Locale.US, "%.3fs", 0f)
    } else {
        String.format(Locale.US, "%+.3fs", delayMs / 1000f)
    }
}
