package com.v2ray.ang.vm

import android.app.Application
import android.text.TextUtils
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SubscriptionEditError { Url, Interval }

internal fun SubscriptionItem.invalidSettings(): SubscriptionEditError? = when {
    url.isNotEmpty() && (!Utils.isValidUrl(url) || (!allowInsecureUrl && !Utils.isValidSubUrl(url))) -> SubscriptionEditError.Url
    autoUpdate && updateInterval < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES -> SubscriptionEditError.Interval
    else -> null
}

internal fun SubscriptionItem.withSubscriptionMetadata(current: SubscriptionItem): SubscriptionItem =
    copy(addedTime = current.addedTime, lastUpdated = current.lastUpdated, usageInfo = current.usageInfo)

class SubEditViewModel(application: Application) : BaseViewModel(application) {

    sealed interface SubEditViewModelEvent : ViewModelEvent {
        object SaveSuccess : SubEditViewModelEvent
        object DeleteSuccess : SubEditViewModelEvent
    }

    fun getProfileSuggestions(): List<String> {
        return SettingsManager.getProfileRemarks(
            excludeConfigTypes = setOf(
                EConfigType.CUSTOM,
                EConfigType.CUSTOM_OUTBOUND,
                EConfigType.POLICYGROUP,
                EConfigType.PROXYCHAIN,
            )
        )
    }

    fun loadSubscription(subId: String): SubscriptionItem {
        return MmkvManager.decodeSubscription(subId) ?: SubscriptionItem()
    }

    fun saveSubscription(editSubId: String, subItem: SubscriptionItem) {
        if (TextUtils.isEmpty(subItem.remarks) || subItem.invalidSettings() != null) return

        MmkvManager.encodeSubscription(editSubId, subItem)
        SubscriptionUpdater.syncOne(subId = editSubId)
        SettingsChangeManager.makeSetupGroupTab()
        toastSuccess(R.string.toast_success)
        viewModelScope.launch {
            _viewModelEvent.send(SubEditViewModelEvent.SaveSuccess)
        }
    }

    fun deleteSubscription(editSubId: String) {
        if (editSubId.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                SettingsManager.removeSubscriptionWithDefault(editSubId)
                SettingsChangeManager.makeSetupGroupTab()
                _viewModelEvent.send(SubEditViewModelEvent.DeleteSuccess)
            }
        }
    }

    /**
     * Name-only save for local WebVPN device groups. Returns a readable error message, or null
     * after the group has been stored.
     */
    fun saveGroupName(editSubId: String, rawName: String): String? {
        val name = rawName.trim()
        if (name.isEmpty()) return getString(R.string.webvpn_group_name_required)
        val duplicate = MmkvManager.decodeSubscriptions().any {
            it.guid != editSubId && it.subscription.remarks.trim() == name
        }
        if (duplicate) return getString(R.string.webvpn_group_name_duplicate)
        val existing = if (editSubId.isNotEmpty()) MmkvManager.decodeSubscription(editSubId) else null
        val item = (existing ?: SubscriptionItem()).copy(
            remarks = name,
            url = "",
            autoUpdate = false
        )
        val guid = editSubId.ifEmpty { Utils.getUuid() }
        MmkvManager.encodeSubscription(guid, item)
        SettingsChangeManager.makeSetupGroupTab()
        viewModelScope.launch {
            _viewModelEvent.send(SubEditViewModelEvent.SaveSuccess)
        }
        return null
    }

    internal fun saveSubscriptionWithCurrentMetadata(id: String, item: SubscriptionItem) {
        if (isLoading.value) return
        launchLoading {
            try {
                withContext(Dispatchers.IO) {
                    // A refresh can finish after the editor was opened.
                    val current = loadSubscription(id)
                    saveSubscription(id.ifEmpty { Utils.getUuid() }, item.withSubscriptionMetadata(current))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription save failed (group=$id)", e)
                toastError(R.string.toast_failure)
            }
        }
    }
}
