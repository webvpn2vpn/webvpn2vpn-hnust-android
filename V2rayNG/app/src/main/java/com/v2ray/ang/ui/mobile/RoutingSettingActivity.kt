package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.handler.WebVpnException
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.vm.RoutingSettingsViewModel

class RoutingSettingActivity : BaseComponentActivity() {
    private val viewModel: RoutingSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        RoutingSettingScreen(
            viewModel = viewModel,
            onBackClick = { finish() },
            onSetRouteMode = { mode -> viewModel.setWebVpnRouteMode(mode) },
            onUpdateCidrs = { cidrs -> viewModel.updateSplitCidrs(cidrs) }
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reloadWebVpnRouting()
    }
}

@Composable
fun RoutingSettingScreen(
    viewModel: RoutingSettingsViewModel,
    onBackClick: () -> Unit,
    onSetRouteMode: (String) -> String? = { viewModel.setWebVpnRouteMode(it) },
    onUpdateCidrs: (List<String>) -> String? = { viewModel.updateSplitCidrs(it) }
) {
    val routeMode by viewModel.routeMode.collectAsStateWithLifecycle()
    val cidrs by viewModel.splitCidrs.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val splitMode = routeMode != WebVpnManager.ROUTE_GLOBAL
    val lastCidrError = stringResource(R.string.webvpn_route_last_cidr_error)

    var sectionError by remember { mutableStateOf("") }
    var showDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var dialogInput by remember { mutableStateOf("") }
    var dialogError by remember { mutableStateOf("") }

    fun openDialog(index: Int?) {
        editingIndex = index
        dialogInput = if (index != null) cidrs.getOrElse(index) { "" } else ""
        dialogError = ""
        showDialog = true
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.routing_settings_title),
                onBackClick = onBackClick,
                isLoading = isLoading
            )
        }
    ) { innerPadding ->
        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .verticalScrollbar(scrollState)
        ) {
            PreferenceGroupHeader(title = stringResource(R.string.webvpn_route_access_mode))

            RouteModeRow(
                title = stringResource(R.string.webvpn_route_split),
                description = stringResource(R.string.webvpn_route_split_desc),
                selected = splitMode,
                onClick = {
                    sectionError = ""
                    val err = onSetRouteMode(WebVpnManager.ROUTE_SPLIT)
                    if (err != null) sectionError = err
                }
            )
            RouteModeRow(
                title = stringResource(R.string.webvpn_route_global),
                description = stringResource(R.string.webvpn_route_global_desc),
                selected = !splitMode,
                onClick = {
                    sectionError = ""
                    val err = onSetRouteMode(WebVpnManager.ROUTE_GLOBAL)
                    if (err != null) sectionError = err
                }
            )
            if (sectionError.isNotEmpty()) {
                Text(
                    text = sectionError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            ItemDivider()
            PreferenceGroupHeader(title = stringResource(R.string.webvpn_route_intranet_section))

            if (!splitMode) {
                Text(
                    text = stringResource(R.string.webvpn_route_global_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            } else {
                cidrs.forEachIndexed { index, cidr ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = cidr,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { openDialog(index) },
                            enabled = !isLoading
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_edit_24dp),
                                contentDescription = stringResource(R.string.webvpn_route_edit_cidr)
                            )
                        }
                        IconButton(
                            onClick = {
                                if (cidrs.size <= 1) {
                                    sectionError = lastCidrError
                                } else {
                                    sectionError = ""
                                    val err = onUpdateCidrs(cidrs.filterIndexed { i, _ -> i != index })
                                    if (err != null) sectionError = err
                                }
                            },
                            enabled = !isLoading
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete_24dp),
                                contentDescription = stringResource(R.string.acc_delete)
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.webvpn_route_keep_one),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                OutlinedButton(
                    onClick = { openDialog(null) },
                    enabled = !isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(stringResource(R.string.webvpn_route_add_cidr))
                }
            }
            NavigationBarsSpacer()
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = {
                Text(
                    stringResource(
                        if (editingIndex == null) R.string.webvpn_route_add_cidr
                        else R.string.webvpn_route_edit_cidr
                    )
                )
            },
            text = {
                Column {
                    OutlinedTextField(
                        value = dialogInput,
                        onValueChange = {
                            dialogInput = it
                            dialogError = ""
                        },
                        label = { Text(stringResource(R.string.webvpn_route_cidr_label)) },
                        singleLine = true,
                        isError = dialogError.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (dialogError.isNotEmpty()) {
                        Text(
                            text = dialogError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val inputError = try {
                        WebVpnManager.validateCidr(dialogInput)
                        null
                    } catch (e: WebVpnException) {
                        e.message ?: ""
                    }
                    if (inputError != null) {
                        dialogError = inputError
                        return@TextButton
                    }
                    val candidate = cidrs.toMutableList().also { list ->
                        if (editingIndex == null) list.add(dialogInput.trim())
                        else list[editingIndex!!] = dialogInput.trim()
                    }
                    val err = onUpdateCidrs(candidate)
                    if (err != null) {
                        dialogError = err
                    } else {
                        showDialog = false
                    }
                }) {
                    Text(stringResource(R.string.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
}

@Composable
private fun RouteModeRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
