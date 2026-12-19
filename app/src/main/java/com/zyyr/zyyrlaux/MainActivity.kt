package com.zyyr.zyyrlaux

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Context

// Stub implementations to satisfy missing references caused by a broken Storage.kt file
private object Storage {
    fun hasAccess(context: Context): Boolean = true
    fun ensure() { /* no-op */ }
    fun scanPackages(): List<String> = emptyList()
}

private object DataObbImporter {
    data class Result(val files: String)
    fun import(g: GameEntry, flag: Boolean, progress: (String) -> Unit): Result {
        progress("0")
        return Result("0")
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF9B83FF), background = Color(0xFF0E1116),
                    surface = Color(0xFF171B22), surfaceVariant = Color(0xFF1F2430),
                )
            ) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App() } }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun App() {
        val repo = remember { GameRepository(this) }
        val importer = remember { GameImporter(this) }
        val games = remember { mutableStateListOf<GameEntry>().also { it.addAll(repo.load()) } }
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf<String?>(null) }
        var hasAccess by remember { mutableStateOf(Storage.hasAccess(this)) }
        var found by remember { mutableStateOf(emptyList<String>()) }

        val lifecycle = this@MainActivity.lifecycle
        DisposableEffect(lifecycle) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_RESUME) {
                    hasAccess = Storage.hasAccess(this@MainActivity)
                    if (hasAccess) { Storage.ensure(); found = Storage.scanPackages() }
                }
            }
            lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
        }

        val legacyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasAccess = Storage.hasAccess(this)
        }
        fun requestAccess() {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else legacyPerm.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }

        fun save() = repo.save(games.toList())

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                busy = "Mengimpor…"
                try {
                    val g = withContext(Dispatchers.IO) { importer.import(uri) { busy = it } }
                    games.removeAll { it.pkg == g.pkg }; games.add(0, g); save()
                    // Otomatis impor data/OBB bila ada di folder ZyyrLauX
                    if (hasAccess && g.pkg in Storage.scanPackages()) {
                        busy = "Mengimpor data/OBB…"
                        val r = withContext(Dispatchers.IO) { DataObbImporter.import(g, false) { busy = it } }
                        toast("${g.label} diimpor. Data/OBB: ${r.files} berkas")
                    } else toast("${g.label} diimpor")
                } catch (e: Exception) {
                    toast("Gagal impor: ${e.message}")
                }
                busy = null
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = { CenterAlignedTopAppBar(title = { Text("ZyyrLauX") }) },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("Impor APK/XAPK") },
                )
            },
        ) { pad ->
            LazyColumn(
                Modifier.padding(pad).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 96.dp, top = 8.dp),
            ) {
                item { DeviceCard(hasAccess, found, ::requestAccess) { found = Storage.scanPackages() } }
                if (busy != null) item {
                    Column {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(busy!!, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (games.isEmpty()) item {
                    Text(
                        "Belum ada game. Tekan “Impor APK/XAPK” untuk menambahkan.",
                        color = Color.Gray, modifier = Modifier.padding(24.dp)
                    )
                }
                items(games, key = { it.pkg }) { g ->
                    GameCard(
                        g,
                        busy = busy != null,
                        onProfile = { id ->
                            val i = games.indexOfFirst { it.pkg == g.pkg }
                            games[i] = g.copy(profileId = id); save()
                        },
                        onImportObb = {
                            if (!hasAccess) requestAccess()
                            else scope.launch {
                                busy = "Mengimpor data/OBB…"
                                val r = withContext(Dispatchers.IO) {
                                    DataObbImporter.import(g, Build.VERSION.SDK_INT <= 32) { busy = it }
                                }
                                busy = null
                                toast(
                                    if (r.files == 0) "Tidak ada berkas baru di ${Storage.root.path}/${g.pkg}"
                                    else "${r.files} berkas (${r.bytes / 1048576} MB). ${r.note}"
                                )
                            }
                        },
                        onInstall = {
                            val e = Engines.forGame(g)
                            if (e == null) toast(noEngineMsg(g))
                            else scope.launch {
                                try { withContext(Dispatchers.IO) { e.install(this@MainActivity, g) } }
                                catch (x: Exception) { toast("Gagal: ${x.message}") }
                            }
                        },
                        onLaunch = {
                            val e = Engines.forGame(g)
                            if (e == null) toast(noEngineMsg(g))
                            else e.launch(this@MainActivity, g, Profiles.resolve(this@MainActivity, g))?.let { toast(it) }
                        },
                        onDelete = {
                            g.dirFile.deleteRecursively(); games.removeAll { it.pkg == g.pkg }; save()
                        },
                    )
                }
            }
        }
    }

    private fun noEngineMsg(g: GameEntry) =
        "${Compat.check(g.abis).title}: game ini butuh engine virtual/emulasi yang belum terpasang di ZyyrLauX."

    @Composable
    private fun DeviceCard(hasAccess: Boolean, found: List<String>, onGrant: () -> Unit, onScan: () -> Unit) {
        val ram = Profiles.deviceRamMb(this)
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Perangkat", style = MaterialTheme.typography.titleMedium)
                Text("CPU ABI: ${Compat.deviceAbis().joinToString()}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "RAM: $ram MB · Core: ${Runtime.getRuntime().availableProcessors()} · Tier: ${Profiles.tiers[Profiles.deviceTier(this@MainActivity)].id}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Folder data/OBB:", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                Text(Storage.root.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (!hasAccess) {
                    Button(onClick = onGrant, modifier = Modifier.padding(top = 8.dp)) { Text("Beri izin akses file") }
                } else {
                    Text(
                        if (found.isEmpty()) "Belum ada folder game di sana." else "Terdeteksi: ${found.joinToString()}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = onScan) { Text("Pindai ulang") }
                }
            }
        }
    }

    @Composable
    private fun GameCard(
        g: GameEntry, busy: Boolean,
        onProfile: (String) -> Unit, onImportObb: () -> Unit, onInstall: () -> Unit,
        onLaunch: () -> Unit, onDelete: () -> Unit,
    ) {
        val verdict = Compat.check(g.abis)
        val resolved = Profiles.resolve(this, g)
        var menu by remember { mutableStateOf(false) }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(g.label, style = MaterialTheme.typography.titleMedium)
                Text("${g.pkg} · v${g.versionName}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Text(
                    "ABI: ${g.abis.ifEmpty { listOf("tanpa native lib") }.joinToString()}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "${verdict.title} — ${verdict.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (verdict.native) Color(0xFF6FD98B) else Color(0xFFFFB454)
                )
                Text(
                    "Data: ${if (g.hasData()) "ada" else "—"} · OBB: ${if (g.hasObb()) "ada" else "—"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Box {
                    OutlinedButton(onClick = { menu = true }) {
                        Text("Profil: " + (if (g.profileId == "auto") "Otomatis → ${resolved.id}" else resolved.name))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        Profiles.all.forEach { p ->
                            DropdownMenuItem(text = { Text(p.name) }, onClick = { menu = false; onProfile(p.id) })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onLaunch, enabled = !busy) { Text("Jalankan") }
                    FilledTonalButton(onClick = onInstall, enabled = !busy) { Text("Pasang") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onImportObb, enabled = !busy) { Text("Impor Data/OBB") }
                    TextButton(onClick = onDelete, enabled = !busy) { Text("Hapus") }
                }
            }
        }
    }
}
