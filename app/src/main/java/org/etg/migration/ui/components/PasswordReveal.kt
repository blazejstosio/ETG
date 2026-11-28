package org.etg.migration.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.etg.migration.R
import org.etg.migration.ui.theme.EtgIconButton
import org.etg.migration.ui.theme.LocalGrapheneColors
import org.etg.migration.ui.theme.MonoTechnicalStyle

fun maskSecret(secret: String): String = "•".repeat(secret.length.coerceIn(6, 12))

@Composable
fun PasswordReveal(secret: String, modifier: Modifier = Modifier) {
    val g = LocalGrapheneColors.current
    var show by rememberSaveable(secret) { mutableStateOf(false) }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (show) secret else maskSecret(secret),
            style = MonoTechnicalStyle,
            color = if (show) g.textPrimary else g.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.width(8.dp))
        EtgIconButton(
            iconRes = if (show) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
            onClick = { show = !show },
            contentDescription = stringResource(if (show) R.string.pw_hide else R.string.pw_show),
            size = 30.dp
        )
    }
}
