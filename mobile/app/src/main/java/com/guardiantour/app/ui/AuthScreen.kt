package com.guardiantour.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.guardiantour.app.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.data.LoginReq
import com.guardiantour.app.data.RegisterReq
import kotlinx.coroutines.launch

@Composable
fun AuthScreen(c: AppContainer, onCustom: () -> Unit) {
    val g = LocalGt.current
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().background(g.bg).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { BrochureButton() }
        Image(
            painterResource(R.drawable.login_hero),
            contentDescription = "Tourists travelling safely around the globe",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(220.dp).clip(CircleShape).background(Color.White).border(1.dp, g.border, CircleShape),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "GuardianTour",
                style = TextStyle(
                    brush = Brush.linearGradient(listOf(Color(0xFF166B8F), Color(0xFF2B9BBE))),
                    fontFamily = Inter, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, letterSpacing = (-0.4).sp,
                ),
            )
            Text("Edge-AI · Offline SOS · Mesh", fontSize = 12.sp, color = g.textSecondary, fontWeight = FontWeight.SemiBold)
        }

        GtCard(title = null) {
            GtSegmented(listOf("Log in", "Create account"), tab) { tab = it; error = null }
            if (tab == 1) GtField(name, { name = it }, "Your name")
            GtField(phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' } }, "Phone (with country code)", keyboard = KeyboardType.Phone)
            GtField(password, { password = it }, if (tab == 1) "Password (min 8 characters)" else "Password", keyboard = KeyboardType.Password, password = true)
            error?.let { Hint(it, color = g.danger) }
            Button(
                enabled = !busy,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val t = if (tab == 0) c.api.login(LoginReq(phone, password)) else c.api.register(RegisterReq(name, phone, password))
                            c.session.signIn(c.api, t)
                        } catch (e: Exception) {
                            error = if (c.api.isNetworkError(e)) "Cannot reach the server (${c.session.serverUrl})." else e.message
                        } finally { busy = false }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = g.surface, strokeWidth = 2.dp)
                else Text(if (tab == 0) "Log in" else "Create account", fontSize = 16.sp)
            }
        }

        TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) }) {
            Text("📞 In danger right now? Call 112", color = g.danger, fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(
            onClick = onCustom,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            modifier = Modifier.height(34.dp),
        ) { Text("⚙️ Custom", fontSize = 13.sp, color = g.primary, fontWeight = FontWeight.SemiBold) }
        Text(
            "Server: ${c.session.serverUrl}",
            fontSize = 11.sp, color = g.textSecondary, textAlign = TextAlign.Center,
        )
        Text(
            "Monitoring runs on this phone. Audio never leaves it.",
            fontSize = 12.sp, color = g.textSecondary, textAlign = TextAlign.Center,
        )
        CreatorCard()
    }
}
