package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.data.local.DubPlayMode
import com.nuvio.tv.data.local.DubSyncMode
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@HiltViewModel
internal class TitaniumSettingsViewModel @Inject constructor(
    private val playerSettingsDataStore: PlayerSettingsDataStore,
) : ViewModel() {
    val playerSettings: Flow<PlayerSettings> = playerSettingsDataStore.playerSettings

    fun setDubSyncMode(mode: DubSyncMode) {
        viewModelScope.launch { playerSettingsDataStore.setDubSyncMode(mode) }
    }

    fun setDubPlayMode(mode: DubPlayMode) {
        viewModelScope.launch { playerSettingsDataStore.setDubPlayMode(mode) }
    }
}

@Composable
internal fun TitaniumSettingsContent(
    viewModel: TitaniumSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
) {
    val settings by viewModel.playerSettings.collectAsStateWithLifecycle(initialValue = PlayerSettings())

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_titanium),
            subtitle = stringResource(R.string.titanium_subtitle),
        )

        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            SettingsSectionLabel(
                text = stringResource(R.string.titanium_dubbing_label),
                description = stringResource(R.string.titanium_dubbing_description),
            )
            SettingsActionRow(
                title = stringResource(R.string.titanium_sync_mode),
                subtitle = stringResource(R.string.titanium_sync_mode_sub),
                value = stringResource(
                    if (settings.dubSyncMode == DubSyncMode.AUTO) {
                        R.string.titanium_sync_auto
                    } else {
                        R.string.titanium_sync_manual
                    }
                ),
                modifier = if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                },
                onClick = {
                    viewModel.setDubSyncMode(
                        if (settings.dubSyncMode == DubSyncMode.AUTO) DubSyncMode.MANUAL else DubSyncMode.AUTO
                    )
                },
            )
            SettingsActionRow(
                title = stringResource(R.string.titanium_play_mode),
                subtitle = stringResource(R.string.titanium_play_mode_sub),
                value = stringResource(
                    if (settings.dubPlayMode == DubPlayMode.DOWNLOAD) {
                        R.string.titanium_play_download
                    } else {
                        R.string.titanium_play_stream
                    }
                ),
                onClick = {
                    viewModel.setDubPlayMode(
                        if (settings.dubPlayMode == DubPlayMode.DOWNLOAD) DubPlayMode.STREAM else DubPlayMode.DOWNLOAD
                    )
                },
            )
        }
    }
}
