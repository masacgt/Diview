package com.kurogane.dividend.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.R
import com.kurogane.dividend.ui.theme.AppTextSize

/** Read-only guidance; no default holdings, permissions, completion storage or network. */
@Composable
internal fun FirstUseGuideDialog(
    onDismiss: () -> Unit,
    onRegister: (() -> Unit)? = null,
    onImportCsv: (() -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("first_use_guide"),
        title = {
            Text(
                text = stringResource(R.string.first_use_title),
                modifier = Modifier.semantics { heading() },
                fontSize = AppTextSize.section,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .testTag("first_use_guide_content"),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    stringResource(R.string.first_use_intro),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = AppTextSize.body
                )
                GuideStep(R.string.first_use_register_title, R.string.first_use_register_body) {
                    onRegister?.let { action ->
                        OutlinedButton(
                            onClick = { onDismiss(); action() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("first_use_register")
                        ) { Text(stringResource(R.string.first_use_register_action)) }
                    }
                    onImportCsv?.let { action ->
                        OutlinedButton(
                            onClick = { onDismiss(); action() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("first_use_csv")
                        ) { Text(stringResource(R.string.first_use_csv_action)) }
                    }
                }
                GuideStep(R.string.first_use_tax_title, R.string.first_use_tax_body)
                GuideStep(R.string.first_use_notifications_title, R.string.first_use_notifications_body)
                GuideStep(R.string.first_use_backup_title, R.string.first_use_backup_body)
                GuideStep(R.string.first_use_sources_title, R.string.first_use_sources_body)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("first_use_close")) {
                Text(stringResource(R.string.first_use_close))
            }
        }
    )
}

@Composable
private fun GuideStep(title: Int, body: Int, action: @Composable () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(title),
            modifier = Modifier.semantics { heading() },
            fontWeight = FontWeight.Bold,
            fontSize = AppTextSize.body,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(body),
            fontSize = AppTextSize.body,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        action()
    }
}
