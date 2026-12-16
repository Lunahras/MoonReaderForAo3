package com.moonreader.app.ui.screens

import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.moonreader.app.AppContainer
import com.moonreader.app.data.model.UserProfile
import com.moonreader.app.ui.Routes
import com.moonreader.app.ui.components.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class LoginViewModel(private val c: AppContainer) : ViewModel() {
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun login(user: String, password: CharArray, onSuccess: (String) -> Unit) = viewModelScope.launch {
        busy.value = true
        error.value = null
        try {
            onSuccess(c.ao3.login(user, password))
        } catch (e: Exception) {
            error.value = e.message ?: "Login failed"
        } finally {
            password.fill('\u0000')
            busy.value = false
        }
    }
}

@Composable
fun LoginScreen(nav: NavController) {
    val c = appContainer()
    val vm: LoginViewModel = viewModel { LoginViewModel(c) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val actions = LocalAppActions.current
    val context = LocalContext.current
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }   // kept only in memory, never persisted
    var show by remember { mutableStateOf(false) }

    // Block screenshots / screen recording while the password field is on screen.
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            pass = ""
        }
    }

    fun submit() {
        if (user.isBlank() || pass.isEmpty() || busy) return
        val chars = pass.toCharArray()
        pass = ""
        vm.login(user, chars) { name ->
            com.moonreader.app.work.Scheduler.checkNow(context, trigger = "logged in")
            actions.showMessage("Logged in as $name")
            nav.popBackStack()
        }
    }

    Scaffold(topBar = { MoonTopBar("Log in to AO3", onBack = { nav.popBackStack() }) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                user, { user = it }, label = { Text("Username or email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                pass, { pass = it }, label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                trailingIcon = {
                    IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility, "Show password") }
                },
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { submit() }, enabled = !busy && user.isNotBlank() && pass.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("Log in")
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.padding(14.dp)) {
                    Icon(Icons.Default.Lock, null)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Your password goes straight to archiveofourown.org over HTTPS and is never saved anywhere. " +
                            "MoonReader only keeps AO3's login cookie, encrypted with a key in your phone's secure Keystore. " +
                            "Screenshots are blocked on this screen.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

class ProfileViewModel(private val c: AppContainer) : ViewModel() {
    val profile = MutableStateFlow<UserProfile?>(null)
    val error = MutableStateFlow<String?>(null)
    init { load() }
    fun load() {
        val u = c.session.username.value ?: return
        error.value = null
        viewModelScope.launch { runCatching { profile.value = c.ao3.profile(u) }.onFailure { error.value = it.message } }
    }
    fun logout(done: () -> Unit) = viewModelScope.launch { c.ao3.logout(); done() }
}

@Composable
fun ProfileScreen(nav: NavController) {
    val c = appContainer()
    val vm: ProfileViewModel = viewModel { ProfileViewModel(c) }
    val user by c.session.username.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val actions = LocalAppActions.current

    Scaffold(topBar = { MoonTopBar(user ?: "Profile") }) { pad ->
        val u = user
        if (u == null) {
            Box(Modifier.padding(pad)) { LoginRequired("profile") { nav.navigate(Routes.LOGIN) } }
        } else {
            Column(Modifier.padding(pad).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { nav.navigate(Routes.author(u)) }) { Text("My works & series") }
                    FilledTonalButton(onClick = { nav.navigate(Routes.BOOKMARKS) }) { Text("Bookmarks") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { nav.navigate(Routes.HISTORY) }) { Text("History") }
                    FilledTonalButton(onClick = { nav.navigate(Routes.UPDATES) }) { Text("Subscriptions") }
                }
                OutlinedButton(onClick = { vm.logout { actions.showMessage("Logged out") } }) {
                    Icon(Icons.AutoMirrored.Filled.Logout, null); Spacer(Modifier.width(6.dp)); Text("Log out")
                }
                HorizontalDivider()
                Box(Modifier.weight(1f)) { ProfileDetails(profile, error, onRetry = { vm.load() }) }
            }
        }
    }
}
