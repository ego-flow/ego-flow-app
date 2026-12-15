package io.egoflow.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One button in the bottom start bar: a provider's start or setup action. */
data class RecordStartAction(
    val label: String,
    val enabled: Boolean,
    val onClick: () -> Unit,
)

/** Bottom start bar. The first action gets the primary style, the rest are outlined. */
@Composable
fun RecordStartActions(
    actions: List<RecordStartAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        message?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        actions.forEachIndexed { index, action ->
            PillButton(
                label = action.label,
                onClick = action.onClick,
                enabled = action.enabled,
                style = if (index == 0) PillButtonStyle.Primary else PillButtonStyle.Outlined,
            )
        }
    }
}
