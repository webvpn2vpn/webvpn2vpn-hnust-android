package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.WebVpnException
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsBottomPadding
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.vm.SubscriptionsViewModel

private enum class GroupShareOption { QRCode, Clipboard }

private data class GroupDeleteTarget(val guid: String, val name: String)

class SubSettingActivity : BaseComponentActivity() {
    private val viewModel: SubscriptionsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        SubSettingScreen(
            viewModel = viewModel,
            isLoading = isLoading,
            onBackClick = { finish() },
            onAddClick = { startActivity(Intent(this, SubEditActivity::class.java)) },
            onEditSub = { subId ->
                startActivity(Intent(this, SubEditActivity::class.java).putExtra("subId", subId))
            },
            onRemoveSub = { subId -> viewModel.remove(subId) }
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reload()
    }
}

@Composable
fun SubSettingScreen(
    viewModel: SubscriptionsViewModel,
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onAddClick: () -> Unit,
    onEditSub: (String) -> Unit,
    onRemoveSub: (String) -> Unit
) {
    val subscriptions by viewModel.subsFlow.collectAsStateWithLifecycle()
    val qrCodeBitmap by viewModel.qrCode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val emptyShareMessage = stringResource(R.string.webvpn_group_empty_share)
    val unknownErrorMessage = stringResource(R.string.webvpn_unknown_error)
    var shareLink by remember { mutableStateOf<String?>(null) }
    var removeTarget by remember { mutableStateOf<GroupDeleteTarget?>(null) }

    fun buildShareLink(subCache: SubscriptionCache): String? {
        val devices = WebVpnManager.devicesInGroup(subCache.guid)
        if (devices.isEmpty()) {
            context.toast(emptyShareMessage)
            return null
        }
        return try {
            WebVpnManager.buildGroupLink(subCache.subscription.remarks, devices)
        } catch (e: WebVpnException) {
            context.toastError(e.message ?: unknownErrorMessage)
            null
        } catch (e: Exception) {
            context.toastError(unknownErrorMessage)
            null
        }
    }

    val listState = rememberLazyListState()
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_sub_setting),
                onBackClick = onBackClick,
                isLoading = isLoading,
                actions = {
                    IconButton(onClick = onAddClick) {
                        Icon(
                            painter = painterResource(R.drawable.ic_add_24dp),
                            contentDescription = stringResource(R.string.webvpn_group_add_action)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScrollbar(listState),
            contentPadding = NavigationBarsBottomPadding()
        ) {
            itemsIndexed(
                items = subscriptions,
                key = { _, item -> item.guid }
            ) { _, subCache ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = subCache.subscription.remarks,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(
                                    R.string.webvpn_group_count,
                                    viewModel.deviceCount(subCache.guid)
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Row(
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            IconButton(onClick = { shareLink = buildShareLink(subCache) }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_share_24dp),
                                    contentDescription = stringResource(R.string.webvpn_group_share_action)
                                )
                            }
                            IconButton(onClick = { onEditSub(subCache.guid) }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_edit_24dp),
                                    contentDescription = stringResource(R.string.acc_edit)
                                )
                            }
                            IconButton(onClick = {
                                removeTarget = GroupDeleteTarget(subCache.guid, subCache.subscription.remarks)
                            }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_delete_24dp),
                                    contentDescription = stringResource(R.string.acc_delete)
                                )
                            }
                        }
                    }
                }
                ItemDivider()
            }
        }
    }

    shareLink?.let { link ->
        SelectListDialog(
            options = GroupShareOption.entries,
            optionText = {
                stringResource(
                    if (it == GroupShareOption.QRCode) R.string.share_subscription_qrcode
                    else R.string.webvpn_copy_link
                )
            },
            onSelected = { action ->
                shareLink = null
                when (action) {
                    GroupShareOption.QRCode -> viewModel.shareQRCode(link)
                    GroupShareOption.Clipboard -> viewModel.shareClipboard(link)
                }
            },
            onDismiss = { shareLink = null }
        )
    }

    if (qrCodeBitmap != null) {
        QRCodeDialog(
            bitmap = qrCodeBitmap,
            onDismiss = viewModel::dismissQRCode
        )
    }

    removeTarget?.let { target ->
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_webvpn_group),
            itemName = target.name,
            onConfirm = {
                removeTarget = null
                onRemoveSub(target.guid)
            },
            onDismiss = { removeTarget = null }
        )
    }
}
