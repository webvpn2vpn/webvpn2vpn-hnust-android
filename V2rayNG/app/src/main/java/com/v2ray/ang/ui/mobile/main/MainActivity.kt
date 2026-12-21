package com.v2ray.ang.ui.mobile.main

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.helper.QRCodeScanContract
import com.v2ray.ang.ui.UrlSchemeActivity
import com.v2ray.ang.ui.mobile.AboutActivity
import com.v2ray.ang.ui.mobile.BackupActivity
import com.v2ray.ang.ui.mobile.LogcatActivity
import com.v2ray.ang.ui.mobile.PerAppProxyActivity
import com.v2ray.ang.ui.mobile.RoutingSettingActivity
import com.v2ray.ang.ui.mobile.SettingsActivity
import com.v2ray.ang.ui.mobile.SubSettingActivity
import com.v2ray.ang.ui.mobile.WebVpnDeviceActivity
import com.v2ray.ang.ui.mobile.WebVpnLoginActivity
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.main.component.MainDestination
import com.v2ray.ang.ui.mobile.main.component.MainScreen
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult
import com.v2ray.ang.ui.mobile.server.ServerCustomConfigActivity
import com.v2ray.ang.ui.mobile.server.ServerGroupActivity
import com.v2ray.ang.ui.mobile.server.ServerHttpActivity
import com.v2ray.ang.ui.mobile.server.ServerHysteria2Activity
import com.v2ray.ang.ui.mobile.server.ServerMasqueActivity
import com.v2ray.ang.ui.mobile.server.ServerProxyChainActivity
import com.v2ray.ang.ui.mobile.server.ServerShadowsocksActivity
import com.v2ray.ang.ui.mobile.server.ServerSocksActivity
import com.v2ray.ang.ui.mobile.server.ServerTrojanActivity
import com.v2ray.ang.ui.mobile.server.ServerVlessActivity
import com.v2ray.ang.ui.mobile.server.ServerVmessActivity
import com.v2ray.ang.ui.mobile.server.ServerWireguardActivity
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

open class MainActivity : HelperBaseComponentActivity() {

    protected val mainViewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private var preparingConnection = false
    private var pendingImportFeedback: Pair<String, Boolean>? = null

    private val qrScanner = registerForActivityResult(QRCodeScanContract()) { text ->
        if (text != null) mainViewModel.onAction(MainAction.ImportBatchConfig(text))
    }

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startV2Ray()
        }

    private val profileEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val action = data.getStringExtra(ProfileEditorResult.EXTRA_ACTION)
                ?: return@registerForActivityResult
            if (action != ProfileEditorResult.ACTION_SAVED &&
                action != ProfileEditorResult.ACTION_DELETED
            ) return@registerForActivityResult
            val restartService = data.getBooleanExtra(
                ProfileEditorResult.EXTRA_RESTART_SERVICE, false
            )
            val selectedProfileSaved = action == ProfileEditorResult.ACTION_SAVED &&
                    data.getStringExtra(ProfileEditorResult.EXTRA_GUID) == mainViewModel.uiState.value.selectedGuid
            mainViewModel.onAction(MainAction.RefreshGroups)
            if (restartService || selectedProfileSaved) restartServiceWithRefresh()
        }

    protected val settingsActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val restartService = SettingsChangeManager.consumeRestartService()
            val refreshGroups = SettingsChangeManager.consumeSetupGroupTab()
            mainViewModel.refreshUiSettings()
            if (refreshGroups) mainViewModel.onAction(MainAction.RefreshGroups)
            if (restartService) restartServiceWithRefresh()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WebVpnManager.migrateLegacyIfNeeded()
        WebVpnManager.ensureDefaultGroup()
        mainViewModel.onAction(MainAction.Initialize)

        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
        handleRefreshIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRefreshIntent(intent)
    }

    private fun handleRefreshIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT, false)) {
            intent.removeExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT)
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
        if (intent.hasExtra(UrlSchemeActivity.EXTRA_IMPORT_MESSAGE)) {
            val message = intent.getStringExtra(UrlSchemeActivity.EXTRA_IMPORT_MESSAGE).orEmpty()
            val imported = intent.getBooleanExtra(UrlSchemeActivity.EXTRA_IMPORT_SUCCESS, false)
            intent.removeExtra(UrlSchemeActivity.EXTRA_IMPORT_MESSAGE)
            intent.removeExtra(UrlSchemeActivity.EXTRA_IMPORT_SUCCESS)
            if (message.isNotBlank()) {
                pendingImportFeedback = message to imported
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    deliverPendingImportFeedback()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        deliverPendingImportFeedback()
    }

    private fun deliverPendingImportFeedback() {
        val (message, imported) = pendingImportFeedback ?: return
        pendingImportFeedback = null
        // Let the notification bridge attach after a cold start before showing the result.
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (imported) toastSuccess(message) else toastError(message)
        }, 350L)
    }

    @Composable
    override fun ScreenContent() {
        BackHandler { moveTaskToBack(false) }
        MainContent(mainViewModel, ::handleMainAction, ::navigateTo)
    }

    @Composable
    protected open fun MainContent(
        mainViewModel: MainViewModel,
        onAction: (MainAction) -> Unit,
        onNavigate: (MainDestination) -> Unit
    ) {
        MainScreen(mainViewModel, onAction, onNavigate)
    }

    private fun handleMainAction(action: MainAction) {
        when (action) {
            MainAction.ToggleService -> handleFabAction()
            MainAction.TestCurrentServer -> handleLayoutTestClick()
            MainAction.ImportQRcode -> qrScanner.launch(Unit)
            MainAction.ImportConfigLocal -> importConfigLocal()
            MainAction.AddWebVpnDevice -> openWebVpnDeviceEditor()
            is MainAction.ImportManually -> openWebVpnDeviceEditor()
            MainAction.RestartService -> restartServiceWithRefresh { requestServiceStart() }
            MainAction.LocateSelectedServer -> mainViewModel.triggerLocateSelectedServer()
            MainAction.Exit -> {
                LauncherManager.stopService(this)
                finishAndRemoveTask()
            }

            is MainAction.SelectServer -> setSelectServer(action.guid)
            is MainAction.EditServer -> editServer(action.guid, action.profile)
            else -> mainViewModel.onAction(action)
        }
    }

    private fun navigateTo(destination: MainDestination) {
        val intent = when (destination) {
            MainDestination.WebVpnLogin -> Intent(this, WebVpnLoginActivity::class.java)
            MainDestination.Subscriptions -> Intent(this, SubSettingActivity::class.java)
            MainDestination.PerAppProxy -> Intent(this, PerAppProxyActivity::class.java)
            MainDestination.Routing -> Intent(this, RoutingSettingActivity::class.java)
            MainDestination.Settings -> Intent(this, SettingsActivity::class.java)
            MainDestination.Logcat -> Intent(this, LogcatActivity::class.java)
            MainDestination.BackupRestore -> Intent(this, BackupActivity::class.java)
            MainDestination.About -> Intent(this, AboutActivity::class.java)
            else -> return
        }
        settingsActivityLauncher.launch(intent)
    }

    private fun handleFabAction() {
        if (mainViewModel.uiState.value.isRunning) {
            LauncherManager.stopService(this)
            return
        }
        val selectedGuid = mainViewModel.uiState.value.selectedGuid
        val device = selectedGuid?.let { WebVpnManager.findDevice(it) }
        if (device == null) {
            toast(R.string.webvpn_select_device_first)
            return
        }
        if (!WebVpnManager.isLoggedIn(device.portalHost)) {
            settingsActivityLauncher.launch(
                Intent(this, WebVpnLoginActivity::class.java).apply {
                    putExtra(WebVpnLoginActivity.EXTRA_LOGIN_REQUIRED, true)
                }
            )
            return
        }
        if (preparingConnection) return
        preparingConnection = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    WebVpnManager.prepareDeviceRaw(device)
                }
                preparingConnection = false
                requestServiceStart()
            } catch (e: Exception) {
                preparingConnection = false
                LogUtil.e(AppConfig.TAG, "WebVpnManager: prepare connection failed", e)
                val detail = e.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.webvpn_unknown_error)
                toast(getString(R.string.webvpn_connect_failed, detail))
            }
        }
    }

    private fun refreshSelectedWebVpnRaw(onReady: () -> Unit) {
        val selectedGuid = mainViewModel.uiState.value.selectedGuid
        val device = selectedGuid?.let { WebVpnManager.findDevice(it) }
        if (device == null || !WebVpnManager.isLoggedIn(device.portalHost)) {
            onReady()
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    WebVpnManager.prepareDeviceRaw(device)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "WebVpnManager: refresh config before restart failed", e)
            }
            onReady()
        }
    }

    private fun restartServiceWithRefresh(startIfStopped: (() -> Unit)? = null) {
        refreshSelectedWebVpnRaw {
            if (startIfStopped != null) {
                LauncherManager.restartServiceOrStart(this, startIfStopped)
            } else {
                LauncherManager.restartService(this)
            }
        }
    }

    private fun requestServiceStart() {
        if (!SettingsManager.isVpnMode()) {
            startV2Ray()
            return
        }
        val intent = VpnService.prepare(this)
        if (intent == null) startV2Ray() else requestVpnPermission.launch(intent)
    }

    private fun handleLayoutTestClick() {
        if (mainViewModel.uiState.value.isRunning) {
            mainViewModel.testCurrentServerRealPing()
        }
    }

    private fun startV2Ray() {
        if (mainViewModel.uiState.value.selectedGuid.isNullOrEmpty()) {
            toast(R.string.title_file_chooser)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            checkAndRequestPermission(PermissionType.ACCESS_LOCAL_NETWORK) {}
        }
        LauncherManager.startService(this)
    }

    private fun openWebVpnDeviceEditor() {
        val intent = Intent(this, WebVpnDeviceActivity::class.java).apply {
            putExtra("subscriptionId", mainViewModel.uiState.value.selectedGroupId)
        }
        profileEditorLauncher.launch(intent)
    }

    private fun importConfigLocal() {
        launchFileChooser { uri ->
            if (uri == null) return@launchFileChooser
            try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    mainViewModel.onAction(MainAction.ImportBatchConfig(reader.readText()))
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to read content from URI", e)
            }
        }
    }

    private fun editServer(guid: String, profile: ProfileItem) {
        if (WebVpnManager.findDevice(guid) != null) {
            val intent = Intent(this, WebVpnDeviceActivity::class.java).apply {
                putExtra("guid", guid)
            }
            profileEditorLauncher.launch(intent)
            return
        }
        val activityClass = when (profile.configType) {
            EConfigType.CUSTOM, EConfigType.CUSTOM_OUTBOUND -> ServerCustomConfigActivity::class.java
            EConfigType.POLICYGROUP -> ServerGroupActivity::class.java
            EConfigType.PROXYCHAIN -> ServerProxyChainActivity::class.java
            EConfigType.VMESS -> ServerVmessActivity::class.java
            EConfigType.VLESS -> ServerVlessActivity::class.java
            EConfigType.SHADOWSOCKS -> ServerShadowsocksActivity::class.java
            EConfigType.SOCKS -> ServerSocksActivity::class.java
            EConfigType.HTTP -> ServerHttpActivity::class.java
            EConfigType.TROJAN -> ServerTrojanActivity::class.java
            EConfigType.WIREGUARD -> ServerWireguardActivity::class.java
            EConfigType.HYSTERIA2 -> ServerHysteria2Activity::class.java
            EConfigType.MASQUE -> ServerMasqueActivity::class.java
            else -> ServerHttpActivity::class.java
        }
        val intent = Intent(this, activityClass).apply {
            putExtra("guid", guid)
            putExtra("isRunning", mainViewModel.uiState.value.isRunning)
            putExtra("createConfigType", profile.configType.value)
            putExtra("subscriptionId", mainViewModel.uiState.value.selectedGroupId)
        }
        profileEditorLauncher.launch(intent)
    }

    private fun setSelectServer(guid: String) {
        val selected = mainViewModel.uiState.value.selectedGuid
        if (guid != selected) {
            val wasRunning = mainViewModel.uiState.value.isRunning
            mainViewModel.updateSelectedGuid(guid)
            if (wasRunning) {
                refreshSelectedWebVpnRaw { LauncherManager.restartService(this) }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            moveTaskToBack(false)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
