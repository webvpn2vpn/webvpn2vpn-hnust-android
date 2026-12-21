package com.v2ray.ang.vm

import android.app.Application
import android.content.Intent
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.WebVpnException
import com.v2ray.ang.handler.WebVpnManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UrlSchemeViewModel(application: Application) : BaseViewModel(application) {

    sealed interface UrlSchemeViewModelEvent : ViewModelEvent {
        data class ImportFinished(val imported: Boolean, val message: String) : UrlSchemeViewModelEvent
    }

    fun importFromIntent(source: Intent) {
        viewModelScope.launch {
            val text = when (source.action) {
                Intent.ACTION_VIEW -> {
                    val uri = source.data
                    val scheme = uri?.scheme.orEmpty()
                    // Pass any webvpn2vpn link through so old/unsupported hosts get a readable error.
                    if (scheme.equals(WebVpnManager.SCHEME, ignoreCase = true)) uri.toString() else null
                }

                Intent.ACTION_SEND -> if (source.type == "text/plain") {
                    source.getStringExtra(Intent.EXTRA_TEXT)
                } else {
                    null
                }

                else -> null
            }
            if (text.isNullOrBlank()) {
                _viewModelEvent.send(
                    UrlSchemeViewModelEvent.ImportFinished(
                        imported = false,
                        message = getString(R.string.webvpn_invalid_link)
                    )
                )
                return@launch
            }

            var imported = false
            val message: String = try {
                val outcome = withContext(Dispatchers.IO) {
                    WebVpnManager.importPayload(text, "")
                }
                imported = true
                if (outcome.groupName.isNotEmpty()) {
                    getString(
                        R.string.webvpn_import_group_result,
                        outcome.groupName,
                        outcome.added,
                        outcome.updated
                    )
                } else {
                    getString(R.string.webvpn_import_device_result, outcome.added, outcome.updated)
                }
            } catch (e: WebVpnException) {
                getString(
                    R.string.webvpn_import_failed,
                    e.message ?: getString(R.string.webvpn_unknown_error)
                )
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "UrlScheme import failed", e)
                getString(
                    R.string.webvpn_import_failed,
                    getString(R.string.webvpn_unknown_error)
                )
            }
            _viewModelEvent.send(UrlSchemeViewModelEvent.ImportFinished(imported, message))
        }
    }
}
