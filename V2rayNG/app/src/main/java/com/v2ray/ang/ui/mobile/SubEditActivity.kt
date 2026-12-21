package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.vm.SubEditViewModel

class SubEditActivity : BaseComponentActivity() {
    private val viewModel: SubEditViewModel by viewModels()

    private val editSubId by lazy { intent.getStringExtra("subId").orEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val initialName = rememberSaveable(editSubId) {
            viewModel.loadSubscription(editSubId).remarks.orEmpty()
        }
        SubEditScreen(
            editSubId = editSubId,
            initialName = initialName,
            onBackClick = { finish() },
            onSave = { name -> viewModel.saveGroupName(editSubId, name) }
        )
    }
}

@Composable
fun SubEditScreen(
    editSubId: String,
    initialName: String,
    onBackClick: () -> Unit,
    onSave: (String) -> String?
) {
    var remarks by rememberSaveable { mutableStateOf(initialName) }
    var error by rememberSaveable { mutableStateOf("") }
    val scrollState = rememberScrollState()

    fun submit() {
        val err = onSave(remarks)
        if (err == null) {
            error = ""
            onBackClick()
        } else {
            error = err
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(
                    if (editSubId.isEmpty()) R.string.webvpn_group_add_title
                    else R.string.webvpn_group_edit_title
                ),
                onBackClick = onBackClick,
                actions = {
                    IconButton(onClick = { submit() }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_fab_check),
                            contentDescription = stringResource(R.string.acc_save)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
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
            OutlinedTextField(
                value = remarks,
                onValueChange = {
                    remarks = it
                    error = ""
                },
                label = { Text(stringResource(R.string.webvpn_group_name)) },
                singleLine = true,
                isError = error.isNotEmpty(),
                supportingText = if (error.isNotEmpty()) {
                    { Text(error) }
                } else null,
                modifier = Modifier.fillMaxWidth()
            )
            if (error.isNotEmpty()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Button(
                onClick = { submit() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.webvpn_form_save))
            }
            NavigationBarsSpacer()
        }
    }
}
