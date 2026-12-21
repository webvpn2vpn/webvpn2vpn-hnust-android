package com.v2ray.ang.ui.mobile

import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.enums.Language
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvManager.rememberMmkvBool
import com.v2ray.ang.handler.MmkvManager.rememberMmkvString
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.SettingsListItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar

class SettingsActivity : BaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        SettingsScreen(onBackClick = { finish() })
    }
}

@Composable
fun SettingsScreen(onBackClick: () -> Unit) {
    val scrollState = rememberScrollState()

    var confirmRemove by rememberMmkvBool(AppConfig.PREF_CONFIRM_REMOVE, false)
    var doubleColumnDisplay by rememberMmkvBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)
    var uiModeNight by rememberMmkvString(AppConfig.PREF_UI_MODE_NIGHT, "0")
    var dynamicColor by rememberMmkvBool(AppConfig.PREF_DYNAMIC_COLOR, true)
    var coreLogLevel by rememberMmkvString(AppConfig.PREF_LOGLEVEL, "warning")
    var language by remember {
        mutableStateOf(
            MmkvManager.decodeSettingsString(AppConfig.PREF_LANGUAGE, "auto") ?: "auto"
        )
    }

    val dynamicColorSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    LaunchedEffect(dynamicColorSupported) {
        if (!dynamicColorSupported && dynamicColor) {
            dynamicColor = false
            ThemeManager.setDynamicColorEnabled(false)
        }
    }

    val languageEntries = Language.languageEntries
    val languageValues = Language.languageValues
    val uiModeNightEntries = stringArrayResource(R.array.ui_mode_night).toList()
    val uiModeNightValues = stringArrayResource(R.array.ui_mode_night_value).toList()
    val coreLogLevelEntries = stringArrayResource(R.array.core_loglevel).toList()
    val coreLogLevelValues = stringArrayResource(R.array.core_loglevel).toList()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_settings),
                onBackClick = onBackClick
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScrollbar(scrollState)
                .verticalScroll(scrollState)
        ) {
            PreferenceGroupHeader(title = stringResource(R.string.settings_section_appearance))
            SettingsListItem(
                title = stringResource(R.string.title_language),
                entries = languageEntries,
                values = languageValues,
                selectedValue = language,
                onSelected = {
                    language = it
                    AppLocaleManager.setApplicationLanguage(it)
                }
            )
            SettingsListItem(
                title = stringResource(R.string.title_pref_ui_mode_night),
                entries = uiModeNightEntries,
                values = uiModeNightValues,
                selectedValue = uiModeNight,
                onSelected = {
                    uiModeNight = it
                    ThemeManager.setThemeMode(it)
                }
            )
            SettingsSwitchItem(
                title = stringResource(R.string.title_pref_dynamic_color),
                summary = stringResource(R.string.summary_pref_dynamic_color),
                checked = dynamicColor,
                enabled = dynamicColorSupported,
                onCheckedChange = {
                    dynamicColor = it
                    ThemeManager.setDynamicColorEnabled(it)
                }
            )

            PreferenceGroupHeader(title = stringResource(R.string.settings_section_list))
            SettingsSwitchItem(
                title = stringResource(R.string.title_pref_confirm_remove),
                summary = stringResource(R.string.summary_pref_confirm_remove),
                checked = confirmRemove,
                onCheckedChange = { confirmRemove = it }
            )
            SettingsSwitchItem(
                title = stringResource(R.string.title_pref_double_column_display),
                summary = stringResource(R.string.summary_pref_double_column_display),
                checked = doubleColumnDisplay,
                onCheckedChange = {
                    doubleColumnDisplay = it
                    SettingsChangeManager.makeSetupGroupTab()
                }
            )

            PreferenceGroupHeader(title = stringResource(R.string.settings_section_logs))
            SettingsListItem(
                title = stringResource(R.string.title_core_loglevel),
                entries = coreLogLevelEntries,
                values = coreLogLevelValues,
                selectedValue = coreLogLevel,
                onSelected = { coreLogLevel = it }
            )

            Spacer(modifier = Modifier.height(24.dp))
            NavigationBarsSpacer()
        }
    }
}
