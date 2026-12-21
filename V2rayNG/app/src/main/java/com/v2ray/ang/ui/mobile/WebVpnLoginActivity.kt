package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.WebVpnException
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Standalone sign-in page: only authenticates and keeps the session ticket in memory. */
@Suppress("DEPRECATION")
class WebVpnLoginActivity : BaseComponentActivity() {

    companion object {
        const val EXTRA_LOGIN_REQUIRED = "com.v2ray.ang.extra.LOGIN_REQUIRED"
    }

    private var loginRequired by mutableStateOf(false)
    private var portal by mutableStateOf(WebVpnManager.DEFAULT_PORTAL_HOST)
    private var username by mutableStateOf("")
    private var password by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf("")
    private var loggedInUser by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loginRequired = intent?.getBooleanExtra(EXTRA_LOGIN_REQUIRED, false) == true
        username = WebVpnManager.loadUsername()
        portal = resolvePortal()
        refreshStatus()
    }

    private fun resolvePortal(): String {
        val selected = MmkvManager.getSelectServer()
        val device = selected?.let { WebVpnManager.findDevice(it) }
        return device?.portalHost?.takeIf { it.isNotBlank() } ?: WebVpnManager.DEFAULT_PORTAL_HOST
    }

    private fun refreshStatus() {
        loggedInUser = if (WebVpnManager.isLoggedIn(portal)) {
            WebVpnManager.currentSession()?.username.orEmpty().ifEmpty { WebVpnManager.loadUsername() }
        } else {
            null
        }
    }

    private fun login() {
        val user = username.trim()
        val pass = password
        if (user.isEmpty() || pass.isEmpty()) {
            error = getString(R.string.webvpn_login_need_credentials)
            return
        }
        error = ""
        busy = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    WebVpnManager.loginForPortal(user, pass, portal)
                }
                password = ""
                username = user
                busy = false
                refreshStatus()
                toast(getString(R.string.webvpn_login_success))
                finish()
            } catch (e: Exception) {
                busy = false
                error = e.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.webvpn_unknown_error)
                if (e !is WebVpnException) {
                    LogUtil.e(AppConfig.TAG, "WebVpnLoginActivity: login failed", e)
                }
            }
        }
    }

    private fun logout() {
        WebVpnManager.clearSession()
        error = ""
        refreshStatus()
        toast(getString(R.string.webvpn_login_logged_out))
    }

    @Composable
    override fun ScreenContent() {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = stringResource(R.string.webvpn_login_title),
                    onBackClick = { finish() }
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.webvpn_login_portal, portal),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (loginRequired && loggedInUser == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Text(
                            text = stringResource(R.string.webvpn_login_required),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.webvpn_login_status_label),
                    style = MaterialTheme.typography.titleMedium
                )
                val user = loggedInUser
                if (user != null) {
                    Text(
                        text = stringResource(R.string.webvpn_login_status_logged_in, user),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedButton(
                        onClick = { logout() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.webvpn_login_logout))
                    }
                } else {
                    Text(
                        text = stringResource(R.string.webvpn_login_status_logged_out),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            error = ""
                        },
                        label = { Text(stringResource(R.string.webvpn_username)) },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = ""
                        },
                        label = { Text(stringResource(R.string.webvpn_password)) },
                        singleLine = true,
                        enabled = !busy,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.webvpn_password_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (error.isNotEmpty()) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Button(
                        onClick = { login() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            stringResource(
                                if (busy) R.string.webvpn_login_logging_in
                                else R.string.webvpn_login_button
                            )
                        )
                    }
                    if (busy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
    }
}
