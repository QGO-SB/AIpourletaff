package fr.suivicolis.ui

import android.Manifest
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.suivicolis.data.Carrier
import fr.suivicolis.data.Parcel
import fr.suivicolis.data.ParcelStatus
import fr.suivicolis.sources.SmsScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SuiviColisApp(vm: MainViewModel) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme) {
        val snackbar = remember { SnackbarHostState() }
        val msg by vm.message.collectAsState()
        LaunchedEffect(msg) {
            msg?.let {
                vm.consumeMessage()
                snackbar.showSnackbar(it)
            }
        }
        BackHandler(enabled = vm.screen != Screen.Home) { vm.screen = Screen.Home }
        when (val s = vm.screen) {
            Screen.Home -> HomeScreen(vm, snackbar)
            is Screen.Detail -> DetailScreen(vm, s.id, snackbar)
            Screen.Prefs -> SettingsScreen(vm, snackbar)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Liste des colis
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(vm: MainViewModel, snackbar: SnackbarHostState) {
    val parcels by vm.parcels.collectAsState()
    val syncing by vm.syncing.collectAsState()
    var showAdd by remember { mutableStateOf(false) }

    val active = parcels.filter { !it.isDelivered }
        .sortedByDescending { it.lastEventTime ?: it.addedAt }
    val delivered = parcels.filter { it.isDelivered }
        .sortedByDescending { it.deliveredAt ?: it.lastEventTime ?: it.addedAt }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mes colis") },
                actions = {
                    if (syncing) {
                        CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                    } else {
                        IconButton(onClick = { vm.refreshAll() }) { Icon(Icons.Filled.Refresh, "Actualiser") }
                    }
                    IconButton(onClick = { vm.screen = Screen.Prefs }) { Icon(Icons.Filled.Settings, "Réglages") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Filled.Add, "Ajouter un colis") }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = syncing,
            onRefresh = { vm.refreshAll() },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (parcels.isEmpty()) {
                EmptyState(vm)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (active.isNotEmpty()) {
                        item { SectionTitle("En cours (${active.size})") }
                        items(active, key = { it.id }) { p -> ParcelCard(p) { vm.openParcel(p.id) } }
                    }
                    if (delivered.isNotEmpty()) {
                        item { SectionTitle("Livrés (${delivered.size})") }
                        items(delivered, key = { it.id }) { p -> ParcelCard(p) { vm.openParcel(p.id) } }
                    }
                    item { LastSyncInfo(vm) }
                }
            }
        }
    }

    if (showAdd) AddParcelDialog(vm) { showAdd = false }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp),
    )
}

@Composable
private fun LastSyncInfo(vm: MainViewModel) {
    val last = vm.settings.lastSync
    val err = vm.settings.lastSyncError
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (last > 0) {
            Text(
                "Dernière vérification : ${relative(last)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (err != null) {
            Text(
                "⚠️ $err",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
private fun EmptyState(vm: MainViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("📦", style = MaterialTheme.typography.displayMedium)
        Spacer(Modifier.height(12.dp))
        Text("Aucun colis pour l'instant", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Connectez votre boîte mail dans les réglages pour retrouver automatiquement vos commandes, " +
                "ajoutez un numéro avec le bouton +, ou partagez un e-mail / SMS vers l'appli.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = { vm.screen = Screen.Prefs }) { Text("Ouvrir les réglages") }
    }
}

@Composable
private fun statusColor(s: ParcelStatus): Color = when (s) {
    ParcelStatus.DELIVERED -> Color(0xFF2E7D32)
    ParcelStatus.OUT_FOR_DELIVERY -> Color(0xFF1565C0)
    ParcelStatus.AVAILABLE_FOR_PICKUP -> Color(0xFF6A1B9A)
    ParcelStatus.FAILED_ATTEMPT, ParcelStatus.EXCEPTION -> Color(0xFFC62828)
    ParcelStatus.IN_TRANSIT, ParcelStatus.INFO_RECEIVED -> Color(0xFFEF6C00)
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun StatusBadge(s: ParcelStatus) {
    val c = statusColor(s)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(c, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(s.label, color = c, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ParcelCard(p: Parcel, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(p.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                listOfNotNull(p.carrier.takeIf { it != Carrier.UNKNOWN }?.displayName, p.number).joinToString(" · ")
                    .ifEmpty { "Lien de suivi du marchand" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            StatusBadge(p.status)
            p.statusText?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val time = p.lastEventTime
            if (time != null) {
                Text(
                    relative(time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            p.error?.let {
                Text("⚠️ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun AddParcelDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    var number by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    val carrier = vm.guessCarrier(number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajouter un colis") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = number,
                    onValueChange = { number = it },
                    label = { Text("Numéro de suivi") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                if (number.length >= 8) {
                    Text(
                        "Transporteur : ${if (carrier == Carrier.UNKNOWN) "détection automatique" else carrier.displayName}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Nom (ex. « Chaussures Zalando »)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.addManual(number, label, carrier)
                onDismiss()
            }, enabled = number.isNotBlank()) { Text("Ajouter") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------------------------------------
// Détail d'un colis
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(vm: MainViewModel, id: String, snackbar: SnackbarHostState) {
    val parcels by vm.parcels.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val p = parcels.firstOrNull { it.id == id }
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Détail du colis") },
                navigationIcon = {
                    IconButton(onClick = { vm.screen = Screen.Home }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                    }
                },
                actions = {
                    if (p != null) {
                        IconButton(onClick = { renaming = true }) { Icon(Icons.Filled.Edit, "Renommer") }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Supprimer") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (p == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Colis introuvable")
            }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Text(p.label, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(6.dp))
                if (p.number != null) {
                    Text(
                        "${p.carrier.displayName} · ${p.number}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clickable { clipboard.setText(AnnotatedString(p.number)) },
                    )
                    Text(
                        "Touchez le numéro pour le copier",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Ajouté depuis : ${p.source} · ${formatDate(p.addedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                StatusBadge(p.status)
                p.statusText?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                p.error?.let {
                    Text("⚠️ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                p.lastChecked?.let {
                    Text(
                        "Vérifié ${relative(it)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    p.webUrl()?.let { url ->
                        Button(onClick = { runCatching { uri.openUri(url) } }) { Text("Site du transporteur") }
                    }
                    if (p.number != null) {
                        OutlinedButton(onClick = { vm.refreshOne(p.id) }, enabled = p.id !in refreshing) {
                            Text(if (p.id in refreshing) "…" else "Actualiser")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (p.events.isNotEmpty()) {
                    Text("Historique", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                }
            }
            items(p.events.size) { i ->
                val e = p.events[i]
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(20.dp)) {
                        Box(
                            Modifier.padding(top = 4.dp).size(10.dp).background(
                                if (i == 0) statusColor(p.status) else MaterialTheme.colorScheme.outlineVariant,
                                CircleShape,
                            )
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            e.description,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text(
                            listOfNotNull(formatDate(e.time), e.location).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (i < p.events.lastIndex) HorizontalDivider(Modifier.padding(start = 28.dp))
            }
        }
    }

    if (renaming && p != null) {
        var text by remember { mutableStateOf(p.label) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Renommer") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    vm.rename(p.id, text)
                    renaming = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Annuler") } },
        )
    }
    if (confirmDelete && p != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Supprimer ce colis ?") },
            text = { Text("Il ne sera plus suivi ni ré-importé depuis vos e-mails ou SMS.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.delete(p.id)
                }) { Text("Supprimer") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuler") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Réglages
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(vm: MainViewModel, snackbar: SnackbarHostState) {
    val s = vm.settings
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    val syncing by vm.syncing.collectAsState()

    var emailEnabled by remember { mutableStateOf(s.emailEnabled) }
    var email by remember { mutableStateOf(s.emailAddress) }
    var password by remember { mutableStateOf("") }
    val hasPassword = remember { s.emailPassword.isNotBlank() }
    var host by remember { mutableStateOf(s.imapHost) }
    var days by remember { mutableStateOf(s.scanDays.toString()) }
    var sms by remember { mutableStateOf(s.smsEnabled && SmsScanner.hasPermission(ctx)) }
    var laPoste by remember { mutableStateOf(s.laPosteKey) }
    var seventeen by remember { mutableStateOf(s.seventeenKey) }
    var interval by remember { mutableIntStateOf(s.intervalMinutes) }

    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        sms = res[Manifest.permission.READ_SMS] == true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Réglages") },
                navigationIcon = {
                    IconButton(onClick = { vm.screen = Screen.Home }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // --- E-mail
            Text("📧 Récupérer les colis depuis mes e-mails", style = MaterialTheme.typography.titleMedium)
            SwitchRow("Analyser ma boîte mail", emailEnabled) { emailEnabled = it }
            OutlinedTextField(
                value = email, onValueChange = { email = it },
                label = { Text("Adresse e-mail") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )
            OutlinedTextField(
                value = password, onValueChange = { password = it },
                label = { Text(if (hasPassword) "Mot de passe d'application (enregistré)" else "Mot de passe d'application") },
                placeholder = { if (hasPassword) Text("Laisser vide pour conserver") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text(
                "Gmail : activez la validation en 2 étapes puis créez un « mot de passe d'application » " +
                    "(16 lettres). Votre mot de passe habituel ne fonctionnera pas.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { runCatching { uri.openUri("https://myaccount.google.com/apppasswords") } }) {
                Text("Créer un mot de passe d'application Google")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host, onValueChange = { host = it },
                    label = { Text("Serveur IMAP") }, singleLine = true, modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = days, onValueChange = { v -> days = v.filter(Char::isDigit).take(3) },
                    label = { Text("Jours") }, singleLine = true, modifier = Modifier.width(90.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedButton(
                onClick = { vm.rescanEmail(email, password, host, days.toIntOrNull() ?: 30) },
                enabled = !syncing && email.isNotBlank() && (password.isNotBlank() || hasPassword),
            ) {
                Text(if (syncing) "Analyse en cours…" else "Tester et analyser les ${days.ifBlank { "30" }} derniers jours")
            }

            HorizontalDivider()

            // --- SMS
            Text("💬 SMS des transporteurs", style = MaterialTheme.typography.titleMedium)
            SwitchRow("Détecter les numéros de suivi dans mes SMS", sms) { on ->
                if (on && !SmsScanner.hasPermission(ctx)) {
                    smsPermission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                } else {
                    sms = on
                }
            }
            if (!SmsScanner.hasPermission(ctx)) {
                Text(
                    "Si Android refuse l'accès aux SMS (appli installée hors Play Store) : Paramètres → Applis → " +
                        "Suivi Colis → ⋮ → « Autoriser les paramètres restreints », puis réessayez.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            // --- API de suivi
            Text("🔑 Suivi automatique (clés API gratuites)", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = seventeen, onValueChange = { seventeen = it.trim() },
                label = { Text("Clé 17TRACK (tous transporteurs)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { runCatching { uri.openUri("https://api.17track.net/fr/admin/settings") } }) {
                Text("Obtenir une clé 17TRACK")
            }
            OutlinedTextField(
                value = laPoste, onValueChange = { laPoste = it.trim() },
                label = { Text("Clé La Poste (Colissimo, Chronopost)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { runCatching { uri.openUri("https://developer.laposte.fr/") } }) {
                Text("Obtenir une clé La Poste (API Suivi)")
            }

            HorizontalDivider()

            // --- Fréquence
            Text("⏱️ Fréquence de vérification", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15 to "15 min", 30 to "30 min", 60 to "1 h", 180 to "3 h", 360 to "6 h").forEach { (m, l) ->
                    FilterChip(selected = interval == m, onClick = { interval = m }, label = { Text(l) })
                }
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    vm.saveSettings(
                        emailEnabled, email, password, host, days.toIntOrNull() ?: 30,
                        sms, laPoste, seventeen, interval,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Enregistrer") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---------------------------------------------------------------------------------------------

private fun relative(time: Long): String =
    DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

private fun formatDate(time: Long): String =
    SimpleDateFormat("EEE d MMM, HH:mm", Locale.FRANCE).format(Date(time))
