package app.trata.phone.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.trata.core.online.ApiEnums
import app.trata.core.online.ApiResult
import app.trata.core.online.AuthResponse
import app.trata.core.online.LoginRequest
import app.trata.core.online.RegisterRequest
import app.trata.phone.graph
import app.trata.phone.online.describe
import kotlinx.coroutines.launch

/** Online spec §5 screen 1: register / log in (phone number + password). Needed once. */
@Composable
fun LoginScreen() {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var register by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { g.settings.get().serverUrl?.let { server = it } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Trata", color = Palette.text, fontSize = 40.sp, fontWeight = FontWeight.Black)
        Text(if (register) "Create your account" else "Log in", color = Palette.text, fontSize = 22.sp)
        OutlinedTextField(server, { server = it.trim() }, label = { Text("Server URL (https://….trycloudflare.com)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        if (register) OutlinedTextField(name, { name = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it.filter { c -> c.isDigit() || c == '+' } }, label = { Text("Phone number") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Password (8+ characters)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth())
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
            val url = server.trimEnd('/')
            when {
                !url.startsWith("https://") && !url.startsWith("http://") -> { msg = "Server URL must start with https://"; return@Button }
                !Regex("^\\+[1-9][0-9]{7,14}$").matches(phone) -> { msg = "Phone number in international format, e.g. +919876543210"; return@Button }
                password.length < 8 -> { msg = "Password must be at least 8 characters"; return@Button }
                register && name.isBlank() -> { msg = "Enter your name"; return@Button }
            }
            busy = true
            scope.launch {
                g.settings.update { it.copy(serverUrl = url) }
                val device = Build.MODEL ?: "Android"
                val r: ApiResult<AuthResponse> =
                    if (register) g.api.register(RegisterRequest(phone, password, name.trim(), device)) else g.api.login(LoginRequest(phone, password, device))
                if (r is ApiResult.Ok) {
                    val a = r.value
                    g.settings.update { it.copy(token = a.token, userName = a.user.name, userPhone = a.user.phone, responderPhone = a.responderPhone) }
                    // Push a profile recorded before login, so the server has it.
                    g.settings.get().profile?.let { p -> g.api.putProfile(ApiEnums.profile(p)) }
                } else {
                    msg = r.describe()
                }
                busy = false
            }
        }) { Text(if (busy) "…" else if (register) "Create account" else "Log in", fontSize = 18.sp) }
        TextButton(onClick = { register = !register; msg = "" }) { Text(if (register) "I already have an account" else "New here? Create an account") }
        if (msg.isNotEmpty()) Text(msg, color = Palette.amber)
        Text("You log in once. After that an SOS never asks for a login.", color = Palette.dim, fontSize = 13.sp)
    }
}
