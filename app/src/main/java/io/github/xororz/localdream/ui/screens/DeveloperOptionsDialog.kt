package io.github.xororz.localdream.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.xororz.localdream.R
import io.github.xororz.localdream.data.DevEnv

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperOptionsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(DevEnv.load(context)) }
    val rejected = remember(text) { DevEnv.rejected(text) }
    var noConvRot by remember { mutableStateOf(DevEnv.noConvRot(context)) }
    val env = DevEnv.parse(text)

    @Composable
    fun EnvSwitch(titleRes: Int, descRes: Int, name: String, value: String) {
        ToggleRow(
            title = stringResource(titleRes),
            description = stringResource(descRes),
            checked = env[name] == value,
            onCheckedChange = { text = DevEnv.with(text, name, if (it) value else null) },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.developer_options)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // HMX on/off, for telling which HMX user breaks the picture on a device.
                EnvSwitch(R.string.dev_hmx_off, R.string.dev_hmx_off_desc, "GGML_HEXAGON_NHMX", "0")
                EnvSwitch(R.string.dev_fa_hvx, R.string.dev_fa_hvx_desc, "GGML_HEXAGON_FA_SELECT", "1")
                EnvSwitch(R.string.dev_mm_no_hmx, R.string.dev_mm_no_hmx_desc, "GGML_HEXAGON_MM_SELECT", "2")
                EnvSwitch(R.string.dev_convrot_cpu, R.string.dev_convrot_cpu_desc, "GGML_HEXAGON_CONVROT_CPU", "1")
                EnvSwitch(R.string.dev_vae_cpu, R.string.dev_vae_cpu_desc, "LOCALDREAM_VAE_CPU", "1")
                // Turn single FastKernels off while the main setting stays on.
                EnvSwitch(R.string.dev_fast_rope_off, R.string.dev_fast_rope_off_desc, "LOCALDREAM_FAST_ROPE", "0")
                EnvSwitch(
                    R.string.dev_fast_modulate_off,
                    R.string.dev_fast_modulate_off_desc,
                    "LOCALDREAM_FAST_MODULATE",
                    "0",
                )
                EnvSwitch(R.string.dev_fast_qknorm_off, R.string.dev_fast_qknorm_off_desc, "LOCALDREAM_FAST_QKNORM", "0")
                EnvSwitch(R.string.dev_fast_gelu_off, R.string.dev_fast_gelu_off_desc, "LOCALDREAM_FAST_GELU", "0")
                EnvSwitch(R.string.dev_fast_attn_off, R.string.dev_fast_attn_off_desc, "LOCALDREAM_FAST_ATTN", "0")
                EnvSwitch(R.string.dev_fast_vae_off, R.string.dev_fast_vae_off_desc, "LOCALDREAM_FAST_VAE", "0")
                EnvSwitch(R.string.dev_fast_load_off, R.string.dev_fast_load_off_desc, "LOCALDREAM_FAST_LOAD", "0")
                EnvSwitch(R.string.dev_fast_stream_off, R.string.dev_fast_stream_off_desc, "LOCALDREAM_FAST_STREAM", "0")
                EnvSwitch(R.string.dev_profile_summary, R.string.dev_profile_summary_desc, "GGML_HEXAGON_PROFILE", "4")
                ToggleRow(
                    title = stringResource(R.string.dev_convrot_off),
                    description = stringResource(R.string.dev_convrot_off_desc),
                    checked = noConvRot,
                    onCheckedChange = { noConvRot = it },
                )
                Text(
                    stringResource(R.string.developer_options_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    placeholder = { Text("GGML_HEXAGON_VERBOSE=1\nGGML_SCHED_DEBUG=2") },
                    isError = rejected.isNotEmpty(),
                )
                if (rejected.isNotEmpty()) {
                    Text(
                        stringResource(R.string.developer_options_ignored, rejected.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                DevEnv.save(context, text)
                DevEnv.setNoConvRot(context, noConvRot)
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
