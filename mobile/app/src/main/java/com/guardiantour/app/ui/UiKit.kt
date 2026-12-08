package com.guardiantour.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import com.guardiantour.app.R
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Prototype "card": white, 28 dp corners, soft shadow, thin border, header row with an optional badge. */
@Composable
fun GtCard(
    title: String?,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val g = LocalGt.current
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier.fillMaxWidth()
            .shadow(2.dp, shape, ambientColor = Color(0x14000000), spotColor = Color(0x14000000))
            .clip(shape).background(g.surface).border(1.dp, g.border, shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null || badge != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title ?: "", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                badge?.invoke()
            }
        }
        content()
    }
}

enum class Tone { NEUTRAL, GOOD, WARN, BAD }

@Composable
fun toneColors(t: Tone): Pair<Color, Color> {
    val g = LocalGt.current
    return when (t) {
        Tone.NEUTRAL -> g.chip to g.primary
        Tone.GOOD -> g.successBg to g.success
        Tone.WARN -> g.warningBg to g.warning
        Tone.BAD -> g.dangerBg to g.danger
    }
}

/** Small rounded label; colour is never the only signal (the text says the state). */
@Composable
fun Badge(text: String, tone: Tone = Tone.NEUTRAL) {
    val (bg, fg) = toneColors(tone)
    Text(
        text, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(30.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
fun Led(tone: Tone, modifier: Modifier = Modifier) {
    val g = LocalGt.current
    val c = when (tone) { Tone.GOOD -> g.success; Tone.WARN -> g.warning; Tone.BAD -> g.danger; Tone.NEUTRAL -> g.textSecondary }
    Box(modifier.size(9.dp).clip(CircleShape).background(c))
}

/** One of the three status tiles under the header. */
@Composable
fun RowScope.StatusTile(icon: String, label: String, value: String, tone: Tone) {
    val g = LocalGt.current
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.weight(1f).fillMaxHeight().shadow(1.dp, shape).clip(shape).background(g.surface).border(1.dp, g.border, shape)
            .padding(horizontal = 6.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
    ) {
        Led(tone, Modifier.align(Alignment.TopEnd).padding(end = 4.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(icon, fontSize = 22.sp)
            Text(label.uppercase(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = g.textSecondary, letterSpacing = 0.4.sp)
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = g.text, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

/** Risk level used by the header pill and the Risk screen. Same bands as the prototype. */
fun riskLevel(risk: Int): Pair<String, Tone> = when {
    risk > 65 -> "HIGH" to Tone.BAD
    risk > 35 -> "MODERATE" to Tone.WARN
    else -> "LOW" to Tone.GOOD
}

@Composable
fun RiskPill(risk: Int, known: Boolean) {
    val (level, tone) = if (known) riskLevel(risk) else "UNKNOWN" to Tone.NEUTRAL
    val (bg, fg) = toneColors(tone)
    val dot = when (tone) { Tone.BAD -> "🔴"; Tone.WARN -> "🟡"; Tone.GOOD -> "🟢"; Tone.NEUTRAL -> "⚪" }
    Text(
        "$dot RISK: $level", color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(40.dp)).background(bg).border(1.dp, fg.copy(alpha = 0.25f), RoundedCornerShape(40.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** "label ........ value" row used in the tier panel and feeds. */
@Composable
fun InfoRow(label: String, value: String, tone: Tone? = null) {
    val g = LocalGt.current
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (tone == null) Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = g.text)
        else Badge(value, tone)
    }
}

/** Title bar for screens opened on top of the tabs (Contacts, Server settings). */
@Composable
fun SubPageHeader(title: String, onBack: (() -> Unit)?) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().background(g.surface).padding(horizontal = 8.dp, vertical = 6.dp).height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = g.primary) }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, color = g.text, modifier = Modifier.semantics { heading() })
    }
    HorizontalDivider(color = g.border)
}

/** Title + explanation on the left, switch on the right; the whole row is one touch target. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = g.text)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null, colors = gtSwitchColors())
    }
}

/** Small explanatory text under a card title. */
@Composable
fun Hint(text: String, color: Color? = null) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color ?: LocalGt.current.textSecondary)
}

/** Text field in the app's style. */
@Composable
fun GtField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    password: Boolean = false,
) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, shape = RoundedCornerShape(14.dp),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier.fillMaxWidth(),
    )
}

/** The app logo on a white rounded tile (the launcher icon's artwork). */
@Composable
fun LogoTile(size: Dp) {
    val g = LocalGt.current
    Box(
        Modifier.size(size).shadow(3.dp, RoundedCornerShape(size / 4)).clip(RoundedCornerShape(size / 4))
            .background(Color.White).border(1.dp, g.border, RoundedCornerShape(size / 4)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null,
            modifier = Modifier.fillMaxSize().scale(1.45f), // the artwork sits in the adaptive-icon safe zone
        )
    }
}

/** Switch colours from the app palette (the Material default unchecked track looks pink here). */
@Composable
fun gtSwitchColors(): SwitchColors {
    val g = LocalGt.current
    return SwitchDefaults.colors(
        checkedThumbColor = g.surface, checkedTrackColor = g.primary, checkedBorderColor = g.primary,
        uncheckedThumbColor = g.textSecondary, uncheckedTrackColor = g.border, uncheckedBorderColor = g.textSecondary,
    )
}
