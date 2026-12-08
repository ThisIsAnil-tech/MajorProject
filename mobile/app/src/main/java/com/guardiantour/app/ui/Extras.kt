package com.guardiantour.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Segmented control: one pill per option, the selected one raised in white. */
@Composable
fun GtSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(g.chip).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(11.dp))
                    .background(if (on) g.surface else Color.Transparent)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold, color = if (on) g.primary else g.textSecondary, fontSize = 14.sp)
            }
        }
    }
}

const val BROCHURE_ASSET = "GuardianTour_Brochure.pdf"

private fun saveBrochure(ctx: Context, uri: Uri?) {
    if (uri == null) return
    val ok = runCatching {
        ctx.contentResolver.openOutputStream(uri)!!.use { out -> ctx.assets.open(BROCHURE_ASSET).use { it.copyTo(out) } }
    }.isSuccess
    Toast.makeText(ctx, if (ok) "Brochure saved" else "Could not save the brochure", Toast.LENGTH_SHORT).show()
    if (ok) {
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Small pill that saves the bundled brochure PDF where the user picks (Downloads by default). */
@Composable
fun BrochureButton(modifier: Modifier = Modifier) {
    val g = LocalGt.current
    val ctx = LocalContext.current
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { saveBrochure(ctx, it) }
    Row(
        modifier.clip(CircleShape).background(g.surface).border(1.dp, g.border, CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Download the brochure PDF") { save.launch(BROCHURE_ASSET) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("⬇", fontSize = 13.sp, color = g.primary, fontWeight = FontWeight.Bold)
        Text("Brochure", fontSize = 13.sp, color = g.primary, fontWeight = FontWeight.Bold)
    }
}

private data class CreatorLink(val icon: String, val label: String, val uri: String)

private val CREATOR_LINKS = listOf(
    CreatorLink("✉️", "thisisaniltech@gmail.com", "mailto:thisisaniltech@gmail.com"),
    CreatorLink("🐙", "github.com/ThisIsAnil-Tech", "https://github.com/ThisIsAnil-Tech/"),
    CreatorLink("💼", "linkedin.com/in/anil-a-tech", "https://www.linkedin.com/in/anil-a-tech/"),
)

/** Creator and contact details, shown at the end of the login page. */
@Composable
fun CreatorCard() {
    val g = LocalGt.current
    val ctx = LocalContext.current
    GtCard(title = null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(g.primary), contentAlignment = Alignment.Center) {
                Text("A", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            }
            Column {
                Text("Created by Anil. A", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = g.text)
                Text("Contact the developer", fontSize = 12.sp, color = g.textSecondary)
            }
        }
        CREATOR_LINKS.forEach { l ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(g.bg)
                    .clickable(role = Role.Button) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.uri))) } }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(l.icon, fontSize = 15.sp)
                Text(l.label, fontSize = 13.sp, color = g.primary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("↗", fontSize = 13.sp, color = g.textSecondary)
            }
        }
    }
}
