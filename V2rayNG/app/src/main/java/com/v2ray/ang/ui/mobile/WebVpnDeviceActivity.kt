package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.WebVpnException
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult.finishSaved
import com.v2ray.ang.util.LogUtil

/** Add / edit form for one intranet device (backed by metadata + a native CUSTOM profile). */
class WebVpnDeviceActivity : BaseComponentActivity() {

    private val editGuid by lazy { intent.getStringExtra("guid").orEmpty() }
    private val subscriptionId by lazy { intent.getStringExtra("subscriptionId").orEmpty() }

    private var name by mutableStateOf("")
    private var portal by mutableStateOf(WebVpnManager.DEFAULT_PORTAL_HOST)
    private var host by mutableStateOf("")
    private var port by mutableStateOf("")
    private var path by mutableStateOf("")
    private var uuid by mutableStateOf("")
    private var error by mutableStateOf("")
    private var saving by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            name = savedInstanceState.getString("name").orEmpty()
            portal = savedInstanceState.getString("portal").orEmpty()
            host = savedInstanceState.getString("host").orEmpty()
            port = savedInstanceState.getString("port").orEmpty()
            path = savedInstanceState.getString("path").orEmpty()
            uuid = savedInstanceState.getString("uuid").orEmpty()
            error = savedInstanceState.getString("error").orEmpty()
        } else if (editGuid.isNotEmpty()) {
            WebVpnManager.findDevice(editGuid)?.let { device ->
                name = device.name
                portal = device.portalHost
                host = device.targetHost
                port = device.wsPort.toString()
                path = device.wsPath
                uuid = device.uuid
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("name", name)
        outState.putString("portal", portal)
        outState.putString("host", host)
        outState.putString("port", port)
        outState.putString("path", path)
        outState.putString("uuid", uuid)
        outState.putString("error", error)
    }

    private fun save() {
        if (saving) return
        error = ""
        saving = true
        val candidate = WebVpnManager.WebVpnDevice(
            id = if (editGuid.isNotEmpty()) editGuid else "",
            name = name.trim(),
            portalHost = portal.trim(),
            targetHost = host.trim(),
            wsPort = port.trim().toIntOrNull() ?: 0,
            wsPath = path.trim(),
            uuid = uuid.trim()
        )
        try {
            val saved = WebVpnManager.saveDevice(
                candidate,
                if (editGuid.isNotEmpty()) null else subscriptionId
            )
            finishSaved(saved.id, restartService = false)
        } catch (e: WebVpnException) {
            error = e.message ?: getString(R.string.webvpn_unknown_error)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WebVpnDeviceActivity: save device failed", e)
            error = getString(R.string.webvpn_unknown_error)
        } finally {
            saving = false
        }
    }

    @Composable
    override fun ScreenContent() {
        val editing = editGuid.isNotEmpty()
        Scaffold(
            topBar = {
                AppTopBar(
                    title = stringResource(
                        if (editing) R.string.webvpn_device_edit_title
                        else R.string.webvpn_device_add_title
                    ),
                    onBackClick = { finish() },
                    actions = {
                        IconButton(onClick = { save() }, enabled = !saving) {
                            Icon(
                                painter = painterResource(R.drawable.ic_fab_check),
                                contentDescription = stringResource(R.string.webvpn_form_save)
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .verticalScroll(scrollState)
                    .verticalScrollbar(scrollState)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = portal,
                    onValueChange = { portal = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_portal)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_host)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_path)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = uuid,
                    onValueChange = { uuid = it; error = "" },
                    label = { Text(stringResource(R.string.webvpn_form_uuid)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { save() },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.webvpn_form_save))
                }
            }
        }
    }
}
