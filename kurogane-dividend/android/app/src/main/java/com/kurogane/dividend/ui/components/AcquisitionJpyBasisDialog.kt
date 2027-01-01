package com.kurogane.dividend.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.model.Holding

@Composable
internal fun AcquisitionJpyBasisDialog(
    holding: Holding,
    onSave: (Double?) -> Boolean,
    onDismiss: () -> Unit
) {
    var amount by remember(holding.id) { mutableStateOf(holding.acquisitionJpyBasis?.totalJpy?.let {
        java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
    }.orEmpty()) }
    var failed by remember { mutableStateOf(false) }
    val parsed = amount.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    fun save(value: Double?) {
        if (onSave(value)) onDismiss() else failed = true
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("取得円額（" + holding.code + "）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("現在保有している全" + holding.shares + "株分の取得総額を円で入力してください。証券会社の記録を基に入力します。")
                if (holding.acquisitionJpyBasis != null && holding.recordedAcquisitionJpy == null) {
                    Text("以前の登録額です。現在の保有分とは一致しないため、確認または修正してから保存してください。")
                }
                OutlinedTextField(
                    value = amount, onValueChange = { amount = it; failed = false },
                    label = { Text("円換算取得総額（円）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("acquisition_jpy_total"),
                    isError = amount.isNotBlank() && parsed == null
                )
                Text("登録済みの場合は為替差込みで損益を計算します。株数や取得単価を変更した場合は再確認が必要です。")
                if (holding.acquisitionJpyBasis != null) {
                    TextButton(onClick = { save(null) }, modifier = Modifier.testTag("acquisition_jpy_clear")) {
                        Text("登録額を解除する")
                    }
                }
                if (failed) Text("保有情報が変更されています。閉じて開き直してください。")
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let { save(it) } }, enabled = parsed != null,
                modifier = Modifier.testTag("acquisition_jpy_save")) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    )
}
