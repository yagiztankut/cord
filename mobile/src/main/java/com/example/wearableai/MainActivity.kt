package com.example.wearableai

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val pickModelLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                handleGlobalImport(uri)
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            if (!isGranted) {
                Toast.makeText(
                    this,
                    "Notification permission not granted. Background service will run but notification may not appear.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setContent {
            ModernAiTheme {
                ModelMarketplaceScreen(
                    onGlobalImport = {
                        pickModelLauncher.launch(arrayOf("*/*"))
                    },
                    onResetHub = {
                        resetAllModels()
                    }
                )
            }
        }
    }

    private fun handleGlobalImport(uri: Uri) {
        val app = application as WearAiApplication
        val installer = ModelInstaller(this)

        app.applicationScope.launch(Dispatchers.IO) {
            runCatching {
                val fileName = installer.getFileName(uri)
                DiagnosticTracker.log("Importing file: $fileName")
                CrashLogger.recordCheckpoint(this@MainActivity, "Importing file: $fileName")

                val importedFile = installer.importModelFile(uri)
                app.modelRepository.setSelectedModelPath(importedFile.absolutePath)
                
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Imported and Activated: ${importedFile.filename}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { error ->
                CrashLogger.logCrash(this@MainActivity, "Import Error", error)
                DiagnosticTracker.log("Import Error: ${error.message}")
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Import failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resetAllModels() {
        val app = application as WearAiApplication
        val installer = ModelInstaller(this)
        app.applicationScope.launch(Dispatchers.IO) {
            runCatching {
                CrashLogger.recordCheckpoint(this@MainActivity, "Resetting all models...")
                LlamaCppManager.unloadModel()
                installer.deleteAllModels()
                app.modelRepository.setSelectedModelPath(null)
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "All Models Cleared", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
fun ModernAiTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = Color(0xFF34A853),
        secondary = Color(0xFF2E7D32),
        tertiary = Color(0xFF81C784),
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceTint = Color.Transparent, // Removes purple elevation tint from all Material3 components
        onSurface = Color.White
    )
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelMarketplaceScreen(onGlobalImport: () -> Unit, onResetHub: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as WearAiApplication
    val installer = remember { ModelInstaller(context) }

    val selectedModelPath by app.modelRepository.selectedModelPath.collectAsState()
    var loadedFiles by remember { mutableStateOf<List<LocalModelFile>>(emptyList()) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0: Neural Hub, 1: Favorites
    var isWatchConnected by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var isServerRunning by remember { mutableStateOf(false) }

    val powerManager = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var isIgnoringBattery by remember { mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName)) }

    // Memory metrics for Model Capacity Indicator
    val activityManager = remember { context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager }
    val memoryInfo = remember { ActivityManager.MemoryInfo() }
    var freeRamMb by remember { mutableLongStateOf(0L) }
    var totalRamMb by remember { mutableLongStateOf(0L) }

    fun updateRamMetrics() {
        runCatching {
            activityManager.getMemoryInfo(memoryInfo)
            freeRamMb = memoryInfo.availMem / 1048576L
            totalRamMb = memoryInfo.totalMem / 1048576L
        }
    }

    fun refreshFileList() {
        loadedFiles = installer.listModelFiles()
        // If no model is active but files exist, auto-select the first one
        if (selectedModelPath.isNullOrBlank() || !File(selectedModelPath ?: "").exists()) {
            loadedFiles.firstOrNull()?.let {
                app.modelRepository.setSelectedModelPath(it.absolutePath)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshFileList()
        updateRamMetrics()
    }

    LaunchedEffect(selectedModelPath) {
        refreshFileList()
    }

    LaunchedEffect(Unit) {
        while (true) {
            runCatching {
                isServerRunning = EmulatorBridge.isServerActive()
                isIgnoringBattery = powerManager.isIgnoringBatteryOptimizations(context.packageName)
                updateRamMetrics()
            }
            delay(3000)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            runCatching {
                val nodeClient = Wearable.getNodeClient(context)
                val messageClient = Wearable.getMessageClient(context)
                val nodes = nodeClient.connectedNodes.awaitValue()
                isWatchConnected = nodes.isNotEmpty()
                
                val currentPath = app.modelRepository.getSelectedModelPath()
                val modelFile = currentPath?.let { File(it) }
                val hasActiveModel = modelFile != null && modelFile.exists()
                val modelName = modelFile?.name ?: "No model"
                
                val statusPayload = if (hasActiveModel) "1||$modelName" else "0||No model"
                val statusBytes = AiProtocol.encode(statusPayload)

                nodes.forEach { node ->
                    launch {
                        runCatching {
                            messageClient.sendMessage(
                                node.id,
                                AiProtocol.StatusPath,
                                statusBytes
                            ).awaitValue()
                        }
                    }
                }
            }
            delay(2000)
        }
    }

    // Calculate max recommended GGUF model size (~75% of free RAM)
    val maxModelMb = (freeRamMb * 0.75).toLong()
    val maxModelStr = if (maxModelMb >= 1024) "%.1f GB".format(maxModelMb / 1024f) else "$maxModelMb MB"
    val freeRamStr = if (freeRamMb >= 1024) "%.1f GB".format(freeRamMb / 1024f) else "$freeRamMb MB"
    val totalRamStr = if (totalRamMb >= 1024) "%.1f GB".format(totalRamMb / 1024f) else "$totalRamMb MB"

    // Pure Flat Black Background (No Gradients, No Purple Tint)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Scaffold(
            containerColor = Color.Black,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "Neural Hub",
                                fontWeight = FontWeight.Black,
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            // Status Pill overlay matching Wear OS status pill style (Flat, No Border/Shadow)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF1C1C1E))
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isWatchConnected) Color(0xFF34A853) else Color.Red)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        if (isWatchConnected) "Watch Linked" else "Watch Offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isServerRunning) Color(0xFF34A853) else Color.Yellow)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        if (isServerRunning) "Port 5602" else "Port Wait",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Black,
                        scrolledContainerColor = Color.Black,
                        titleContentColor = Color.White,
                        actionIconContentColor = Color.White
                    ),
                    actions = {
                        IconButton(
                            onClick = { showDiagnostics = true },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1C1C1E))
                        ) {
                            Icon(Icons.Default.BugReport, contentDescription = "Diagnostics", tint = Color.White.copy(0.8f), modifier = Modifier.size(20.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(
                            onClick = {
                                onResetHub()
                                refreshFileList()
                            },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1C1C1E))
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reset", tint = Color.White.copy(0.4f), modifier = Modifier.size(20.dp))
                        }
                    }
                )
            },
            bottomBar = {
                // Navigation Bar for Tabs (Neural Hub & Favorites)
                NavigationBar(
                    containerColor = Color(0xFF1C1C1E),
                    contentColor = Color.White
                ) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Memory, contentDescription = "Model Hub") },
                        label = { Text("Neural Hub") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color(0xFF141414),
                            selectedTextColor = Color(0xFF34A853),
                            indicatorColor = Color(0xFF34A853),
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        )
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Star, contentDescription = "Favorites") },
                        label = { Text("Favorites") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color(0xFF141414),
                            selectedTextColor = Color(0xFF34A853),
                            indicatorColor = Color(0xFF34A853),
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        )
                    )
                }
            }
        ) { padding ->
            if (showDiagnostics) {
                DiagnosticDialog(onDismiss = { showDiagnostics = false })
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (selectedTab == 0) {
                    // TAB 0: Neural Hub
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp),
                    ) {
                        // Global Action Section (Flat, No Borders) - Import File
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .clickable { onGlobalImport() },
                            color = Color(0xFF1C1C1E)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 10.dp, bottomStart = 20.dp, bottomEnd = 20.dp))
                                        .background(Color(0xFF34A853)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.FileUpload, contentDescription = null, tint = Color(0xFF141414), modifier = Modifier.size(22.dp))
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text("Import Model File (.gguf)", fontWeight = FontWeight.ExtraBold, color = Color.White, fontSize = 15.sp)
                                    Text("Select model file from device storage", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                }
                            }
                        }

                        // Model RAM Capacity Indicator Section
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                                .clip(RoundedCornerShape(22.dp)),
                            color = Color(0xFF1C1C1E)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp))
                                        .background(Color(0xFF34A853)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Memory,
                                        contentDescription = null,
                                        tint = Color(0xFF141414),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(
                                        "Max Model Capacity: ~$maxModelStr",
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        fontSize = 15.sp
                                    )
                                    Text(
                                        "Free RAM: $freeRamStr / Total: $totalRamStr",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.Gray
                                    )
                                }
                            }
                        }

                        // Battery Optimization Section (Flat, No Borders)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .clickable {
                                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                    context.startActivity(intent)
                                },
                            color = Color(0xFF1C1C1E)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp))
                                        .background(if (isIgnoringBattery) Color(0xFF34A853) else Color(0xFFFBBC05)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (isIgnoringBattery) Icons.Default.BatteryFull else Icons.Default.BatteryAlert,
                                        contentDescription = null,
                                        tint = Color(0xFF141414),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text("Battery Optimization", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                                    Text(
                                        if (isIgnoringBattery) "Unrestricted Background Processing" else "Tap to Exclude for Lock Screen Inference",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.Gray
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Imported Models",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        if (loadedFiles.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No imported model files yet.\nSelect a .gguf file from above.",
                                    color = Color.Gray,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                contentPadding = PaddingValues(bottom = 28.dp)
                            ) {
                                items(loadedFiles, key = { it.absolutePath }) { modelFile ->
                                    val isSelected = selectedModelPath == modelFile.absolutePath
                                    LocalModelFileCard(
                                        modelFile = modelFile,
                                        isSelected = isSelected,
                                        onActivate = {
                                            app.modelRepository.setSelectedModelPath(modelFile.absolutePath)
                                            refreshFileList()
                                        },
                                        onDelete = {
                                            installer.deleteModelFile(modelFile.filename)
                                            if (isSelected) {
                                                app.modelRepository.setSelectedModelPath(null)
                                            }
                                            refreshFileList()
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // TAB 1: Favorites
                    FavoritesScreen()
                }
            }
        }
    }
}

@Composable
private fun LocalModelFileCard(
    modelFile: LocalModelFile,
    isSelected: Boolean,
    onActivate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp)),
        color = Color(0xFF1C1C1E)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelFile.filename,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Size: ${modelFile.formattedSize}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray,
                        fontWeight = FontWeight.Bold
                    )
                }
                
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF34A853)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = "Active",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Activate Button
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onActivate() },
                    color = if (isSelected) Color(0xFF34A853) else Color.White.copy(alpha = 0.08f),
                    contentColor = if (isSelected) Color(0xFF141414) else Color.White
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            if (isSelected) Icons.Default.CheckCircle else Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isSelected) "Active Model" else "Activate",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Delete Button
                Surface(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onDelete() },
                    color = Color.Red.copy(alpha = 0.15f),
                    contentColor = Color.Red
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesScreen() {
    val context = LocalContext.current
    var savedList by remember { mutableStateOf<List<SavedMessage>>(emptyList()) }
    var selectedMessage by remember { mutableStateOf<SavedMessage?>(null) }
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    fun refreshList() {
        savedList = AppDatabase.getInstance(context).getAllSavedMessages()
    }

    LaunchedEffect(Unit) {
        refreshList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Text(
            text = "Favorites",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Text(
            text = "${savedList.size} Saved Conversations",
            style = MaterialTheme.typography.labelSmall,
            color = Color.Gray
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (selectedMessage != null) {
            // Selected Saved Message Detail View
            val msg = selectedMessage!!
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(24.dp)),
                color = Color(0xFF1C1C1E)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Model: ${msg.modelName}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF34A853)
                        )
                        IconButton(onClick = { selectedMessage = null }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                    }
                    Text(
                        text = dateFormat.format(Date(msg.createdAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    Text("User Input:", fontWeight = FontWeight.Bold, color = Color.White)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        color = Color.Black.copy(alpha = 0.5f)
                    ) {
                        Text(
                            text = msg.userInput,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.LightGray,
                            modifier = Modifier.padding(12.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Model Output:", fontWeight = FontWeight.Bold, color = Color.White)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 6.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        color = Color.Black.copy(alpha = 0.5f)
                    ) {
                        LazyColumn(modifier = Modifier.padding(12.dp)) {
                            item {
                                Text(
                                    text = msg.modelOutput,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = {
                                AppDatabase.getInstance(context).deleteMessageById(msg.id)
                                selectedMessage = null
                                refreshList()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(0.2f))
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, tint = Color.Red)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Delete", color = Color.Red)
                        }
                    }
                }
            }
        } else if (savedList.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No favorites yet",
                    color = Color.Gray,
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                items(savedList, key = { it.id }) { msg ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { selectedMessage = msg },
                        color = Color(0xFF1C1C1E)
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFF34A853))
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = msg.userInput.lines().firstOrNull() ?: msg.userInput,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${dateFormat.format(Date(msg.createdAt))} • ${msg.modelName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.Gray
                                )
                            }
                            IconButton(onClick = {
                                AppDatabase.getInstance(context).deleteMessageById(msg.id)
                                refreshList()
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.Gray)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DiagnosticDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val liveLogs by DiagnosticTracker.logs.collectAsState()
    val connCount by EmulatorBridge.connectionCount.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var showCrashLogFile by remember { mutableStateOf(false) }
    var persistentCrashText by remember { mutableStateOf("") }

    LaunchedEffect(showCrashLogFile) {
        if (showCrashLogFile) {
            persistentCrashText = CrashLogger.readCrashLogs(context)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF1C1C1E)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Neural Diagnostics", fontWeight = FontWeight.Bold, color = Color.White)
                        Text(if (showCrashLogFile) "Persistent Crash File" else "Connections: $connCount", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    }
                    Row {
                        IconButton(onClick = { 
                            showCrashLogFile = !showCrashLogFile
                        }) {
                            Icon(
                                Icons.Default.ReportProblem, 
                                contentDescription = "Crash Log", 
                                tint = if (showCrashLogFile) Color.Yellow else Color.White.copy(0.6f)
                            )
                        }
                        IconButton(onClick = { 
                            scope.launch {
                                DiagnosticTracker.log("Starting Loopback Test...")
                                val result = EmulatorBridge.testLocalServer()
                                if (result.isSuccess) DiagnosticTracker.log("Loopback SUCCESS")
                                else DiagnosticTracker.log("Loopback FAIL: ${result.exceptionOrNull()?.message}")
                            }
                        }) {
                            Icon(Icons.Default.Dns, contentDescription = "Test", tint = Color.Cyan)
                        }
                        IconButton(onClick = { 
                            if (showCrashLogFile) {
                                CrashLogger.clearCrashLogs(context)
                                persistentCrashText = "Crash logs cleared."
                            } else {
                                DiagnosticTracker.clear() 
                            }
                        }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear", tint = Color.Gray)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.Gray)
                        }
                    }
                }
                
                HorizontalDivider(color = Color.White.copy(0.1f))
                
                if (showCrashLogFile) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp),
                        state = listState
                    ) {
                        item {
                            Text(
                                text = persistentCrashText,
                                style = TextStyle(
                                    color = Color(0xFFFFB4AB),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        state = listState,
                        reverseLayout = false
                    ) {
                        items(liveLogs) { log ->
                            Text(
                                text = log,
                                style = TextStyle(
                                    color = if (log.contains("Error") || log.contains("FAIL")) Color.Red 
                                            else if (log.contains("CHECKPOINT")) Color.Yellow
                                            else if (log.contains("<<<")) Color.Green
                                            else if (log.contains(">>>")) Color.Cyan
                                            else Color.LightGray,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                ),
                                modifier = Modifier.padding(vertical = 4.dp).fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}
