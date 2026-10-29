package com.example.wearableai.presentation

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.dialog.Dialog
import androidx.wear.compose.material3.*
import com.example.wearableai.presentation.theme.WearableaiTheme
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WearApp()
        }
    }
}

enum class AssistantState {
    IDLE, INPUT, SENDING, THINKING, RECEIVING
}

data class SessionChatMessage(
    val id: String = UUID.randomUUID().toString().take(8),
    val text: String,
    val isUser: Boolean,
    val isSaved: Boolean = false
)

@Composable
fun WearApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    
    var assistantState by remember { mutableStateOf(AssistantState.IDLE) }
    var responseText by remember { mutableStateOf("") }
    var displayedRequest by remember { mutableStateOf("") }
    var currentRequestId by remember { mutableStateOf("") }
    var activeModelName by remember { mutableStateOf("Qwen 2.5 0.5B Instruct") }
    
    // Session Thread Messages (Resets when app reopens)
    val sessionMessages = remember { mutableStateListOf<SessionChatMessage>() }

    var phoneNodeId by remember { mutableStateOf<String?>(null) }
    var statusLog by remember { mutableStateOf("Ready") }
    var showManualInput by remember { mutableStateOf(false) }
    var manualInputText by remember { mutableStateOf("") }

    var isPhoneConnected by remember { mutableStateOf(false) }
    var hasActiveModelOnPhone by remember { mutableStateOf(false) }

    var showStatusCard by remember { mutableStateOf(false) }
    var showDetailScreen by remember { mutableStateOf(false) }
    var selectedDetailMessage by remember { mutableStateOf<SessionChatMessage?>(null) }
    var ackReceivedForRequestId by remember { mutableStateOf<String?>(null) }
    var isStreamFinished by remember { mutableStateOf(false) }

    var activeWatchdogJob by remember { mutableStateOf<Job?>(null) }

    val focusRequester = remember { FocusRequester() }

    val sendPromptAction: (String) -> Unit = { prompt ->
        if (assistantState == AssistantState.IDLE && prompt.isNotBlank()) {
            displayedRequest = prompt
            responseText = ""
            currentRequestId = UUID.randomUUID().toString().take(8)
            assistantState = AssistantState.THINKING
            statusLog = "Processing..."
            isStreamFinished = false

            Log.d("WearSend", "sendPromptAction: reqId=$currentRequestId prompt='$prompt' node=$phoneNodeId")

            // Add user message to session thread
            sessionMessages.add(SessionChatMessage(text = prompt, isUser = true))

            activeWatchdogJob?.cancel()
            activeWatchdogJob = scope.launch {
                delay(30000)
                if (assistantState == AssistantState.THINKING || assistantState == AssistantState.RECEIVING) {
                    Log.w("WearSend", "Watchdog Timeout for reqId=$currentRequestId")
                    assistantState = AssistantState.IDLE
                    statusLog = "Time Out"
                    Toast.makeText(context, "No response from phone", Toast.LENGTH_SHORT).show()
                }
            }

            scope.launch {
                val sent = sendRequestToPhone(context, prompt, phoneNodeId, { statusLog = it }) { response ->
                    scope.launch(Dispatchers.Main) {
                        activeWatchdogJob?.cancel()
                        statusLog = "Response Received"
                        responseText = response
                        assistantState = AssistantState.IDLE
                        isStreamFinished = true
                        Log.d("WearSend", "Thinking ENDED via onResponse for reqId=$currentRequestId")
                        
                        if (sessionMessages.isNotEmpty() && !sessionMessages.last().isUser) {
                            sessionMessages[sessionMessages.lastIndex] = sessionMessages.last().copy(text = response)
                        } else if (response.isNotBlank()) {
                            sessionMessages.add(SessionChatMessage(id = currentRequestId, text = response, isUser = false))
                        }
                    }
                }
                if (!sent) {
                    activeWatchdogJob?.cancel()
                    statusLog = "Uplink Failed"
                    assistantState = AssistantState.IDLE
                    Log.e("WearSend", "Uplink Failed for reqId=$currentRequestId. Thinking ENDED.")
                }
            }
        }
    }

    val toggleSaveAction: (SessionChatMessage) -> Unit = { targetMsg ->
        if (isStreamFinished && targetMsg.text.isNotBlank()) {
            val msgIndex = sessionMessages.indexOfFirst { it.id == targetMsg.id }
            val currentlySaved = targetMsg.isSaved
            val newSavedState = !currentlySaved

            if (msgIndex != -1) {
                sessionMessages[msgIndex] = sessionMessages[msgIndex].copy(isSaved = newSavedState)
            }
            if (selectedDetailMessage?.id == targetMsg.id) {
                selectedDetailMessage = selectedDetailMessage?.copy(isSaved = newSavedState)
            }

            scope.launch {
                val targetNode = phoneNodeId ?: findBestConnectedNodeId(context)
                if (targetNode == null) {
                    Log.e("SaveMsg", "No target node for save")
                    Toast.makeText(context, "Cannot reach phone", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val reqIdToProcess = targetMsg.id
                ackReceivedForRequestId = null

                if (newSavedState) {
                    val payload = "${targetMsg.id}||$displayedRequest||${targetMsg.text}||$activeModelName"
                    val bytes = AiProtocol.encode(payload)
                    Log.d("SaveMsg", "Sending save_message for reqId=${targetMsg.id}")
                    val sendOk = runCatching {
                        withContext(Dispatchers.IO) {
                            Wearable.getMessageClient(context)
                                .sendMessage(targetNode, AiProtocol.SaveMessagePath, bytes)
                                .awaitValue()
                        }
                        true
                    }.getOrDefault(false)

                    if (!sendOk) {
                        if (msgIndex != -1) sessionMessages[msgIndex] = sessionMessages[msgIndex].copy(isSaved = false)
                        Log.e("SaveMsg", "Failed sending save_message to $targetNode")
                        Toast.makeText(context, "Cannot reach phone", Toast.LENGTH_SHORT).show()
                        return@launch
                    }

                    val ackResult = withTimeoutOrNull(5000) {
                        while (ackReceivedForRequestId != reqIdToProcess) {
                            delay(100)
                        }
                        true
                    }

                    if (ackResult == null) {
                        Log.w("SaveMsg", "Save ACK Timeout for reqId=${targetMsg.id}")
                    }
                } else {
                    val bytes = AiProtocol.encode(targetMsg.id)
                    Log.d("SaveMsg", "Sending unsave_message for reqId=${targetMsg.id}")
                    val sendOk = runCatching {
                        withContext(Dispatchers.IO) {
                            Wearable.getMessageClient(context)
                                .sendMessage(targetNode, AiProtocol.UnsaveMessagePath, bytes)
                                .awaitValue()
                        }
                        true
                    }.getOrDefault(false)

                    if (!sendOk) {
                        if (msgIndex != -1) sessionMessages[msgIndex] = sessionMessages[msgIndex].copy(isSaved = true)
                        Log.e("SaveMsg", "Failed sending unsave_message")
                        Toast.makeText(context, "Cannot reach phone", Toast.LENGTH_SHORT).show()
                        return@launch
                    }

                    val ackResult = withTimeoutOrNull(5000) {
                        while (ackReceivedForRequestId != reqIdToProcess) {
                            delay(100)
                        }
                        true
                    }

                    if (ackResult == null) {
                        Log.w("SaveMsg", "Unsave ACK Timeout for reqId=${targetMsg.id}")
                    }
                }
            }
        }
    }

    LaunchedEffect(showManualInput) {
        if (showManualInput) {
            delay(150)
            focusRequester.requestFocus()
        }
    }

    LaunchedEffect(Unit) {
        val nodeClient = Wearable.getNodeClient(context)
        while (true) {
            runCatching {
                val nodes = nodeClient.connectedNodes.awaitValue()
                isPhoneConnected = nodes.isNotEmpty()
                if (!isPhoneConnected) statusLog = "Phone Disconnected"
            }
            delay(3000)
        }
    }

    DisposableEffect(context) {
        val messageClient = Wearable.getMessageClient(context)
        val listener = com.google.android.gms.wearable.MessageClient.OnMessageReceivedListener { messageEvent ->
            when (messageEvent.path) {
                AiProtocol.StreamPath -> {
                    val chunk = AiProtocol.decode(messageEvent.data)
                    Log.d("WearChunk", "StreamPath chunk received: len=${chunk.length}")
                    if (chunk.isNotEmpty()) {
                        scope.launch(Dispatchers.Main) {
                            statusLog = "Streaming Tokens..."
                            assistantState = AssistantState.RECEIVING
                            responseText += chunk
                            
                            if (sessionMessages.isNotEmpty() && !sessionMessages.last().isUser) {
                                val lastIdx = sessionMessages.lastIndex
                                sessionMessages[lastIdx] = sessionMessages[lastIdx].copy(text = sessionMessages[lastIdx].text + chunk)
                            } else {
                                sessionMessages.add(SessionChatMessage(id = currentRequestId, text = chunk, isUser = false))
                            }
                        }
                    }
                }
                AiProtocol.StreamEndPath -> {
                    val payload = AiProtocol.decode(messageEvent.data)
                    Log.d("WearChunk", "StreamEndPath payload received: len=${payload.length}")
                    val parts = payload.split("||")
                    val finalMessage = parts[0]
                    if (parts.size >= 2 && parts[1].isNotBlank()) {
                        activeModelName = parts[1]
                    }

                    scope.launch(Dispatchers.Main) {
                        activeWatchdogJob?.cancel()
                        statusLog = "Stream Complete"
                        assistantState = AssistantState.IDLE
                        isStreamFinished = true
                        Log.d("WearSend", "Thinking ENDED via StreamEndPath for reqId=$currentRequestId")
                        if (finalMessage.isNotBlank()) {
                            responseText = finalMessage
                            if (sessionMessages.isNotEmpty() && !sessionMessages.last().isUser) {
                                sessionMessages[sessionMessages.lastIndex] = sessionMessages.last().copy(text = finalMessage)
                            } else {
                                sessionMessages.add(SessionChatMessage(id = currentRequestId, text = finalMessage, isUser = false))
                            }
                        }
                    }
                }
                AiProtocol.SaveAckPath -> {
                    val ackData = AiProtocol.decode(messageEvent.data)
                    Log.d("SaveMsg", "SaveAckPath received: $ackData")
                    val parts = ackData.split("||")
                    if (parts.size >= 2) {
                        val ackReqId = parts[0]
                        val status = parts[1]
                        scope.launch(Dispatchers.Main) {
                            ackReceivedForRequestId = ackReqId
                            val targetIndex = sessionMessages.indexOfFirst { it.id == ackReqId }
                            if (status == "saved") {
                                if (targetIndex != -1) sessionMessages[targetIndex] = sessionMessages[targetIndex].copy(isSaved = true)
                                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                            } else if (status == "unsaved") {
                                if (targetIndex != -1) sessionMessages[targetIndex] = sessionMessages[targetIndex].copy(isSaved = false)
                                Toast.makeText(context, "Unsaved", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                AiProtocol.ResponsePath -> {
                    val message = AiProtocol.decode(messageEvent.data)
                    Log.d("WearChunk", "ResponsePath received: len=${message.length}")
                    scope.launch(Dispatchers.Main) {
                        activeWatchdogJob?.cancel()
                        statusLog = "Response Received"
                        responseText = message
                        assistantState = AssistantState.IDLE
                        isStreamFinished = true
                        Log.d("WearSend", "Thinking ENDED via ResponsePath for reqId=$currentRequestId")
                        if (message.isNotBlank()) {
                            if (sessionMessages.isNotEmpty() && !sessionMessages.last().isUser) {
                                sessionMessages[sessionMessages.lastIndex] = sessionMessages.last().copy(text = message)
                            } else {
                                sessionMessages.add(SessionChatMessage(id = currentRequestId, text = message, isUser = false))
                            }
                        }
                    }
                }
                AiProtocol.StatusPath -> {
                    val payload = AiProtocol.decode(messageEvent.data)
                    val parts = payload.split("||")
                    val hasModel = (parts.firstOrNull() == "1" || messageEvent.data.firstOrNull() == 1.toByte())
                    hasActiveModelOnPhone = hasModel
                    if (parts.size >= 2 && parts[1].isNotBlank()) {
                        activeModelName = parts[1]
                    }
                    phoneNodeId = messageEvent.sourceNodeId
                    if (hasModel && assistantState == AssistantState.IDLE) statusLog = "Hub Connected"
                }
            }
        }

        messageClient.addListener(listener)
        onDispose {
            messageClient.removeListener(listener)
        }
    }

    WearableaiTheme {
        Scaffold {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (showDetailScreen && selectedDetailMessage != null) {
                    DetailScreen(
                        msg = selectedDetailMessage!!,
                        isStreamFinished = isStreamFinished,
                        onBack = { showDetailScreen = false },
                        onToggleSave = { toggleSaveAction(selectedDetailMessage!!) }
                    )
                } else {
                    MainScreenContent(
                        isPhoneConnected = isPhoneConnected,
                        hasActiveModelOnPhone = hasActiveModelOnPhone,
                        activeModelName = activeModelName,
                        sessionMessages = sessionMessages,
                        assistantState = assistantState,
                        isStreamFinished = isStreamFinished,
                        showStatusCard = showStatusCard,
                        onToggleStatusCard = { showStatusCard = !showStatusCard },
                        onMicClick = {
                            sendPromptAction("can you give an example?")
                        },
                        onKeyboardClick = {
                            if (assistantState == AssistantState.IDLE) {
                                manualInputText = ""
                                showManualInput = true
                            }
                        },
                        onOpenDetail = { msg ->
                            selectedDetailMessage = msg
                            showDetailScreen = true
                        },
                        onToggleSave = toggleSaveAction
                    )
                }

                // Keyboard Input Dialog
                Dialog(
                    showDialog = showManualInput,
                    onDismissRequest = { showManualInput = false }
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(8.dp)
                    ) {
                        Text("Type Prompt Below", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF1C1C1E))
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            BasicTextField(
                                value = manualInputText,
                                onValueChange = { manualInputText = it },
                                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                                cursorBrush = SolidColor(Color(0xFF34A853)),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (manualInputText.isNotBlank()) {
                                            val text = manualInputText
                                            showManualInput = false
                                            sendPromptAction(text)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                                    .onKeyEvent { keyEvent ->
                                        if (keyEvent.type == KeyEventType.KeyUp &&
                                            (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                                            if (manualInputText.isNotBlank()) {
                                                val text = manualInputText
                                                showManualInput = false
                                                sendPromptAction(text)
                                            }
                                            true
                                        } else {
                                            false
                                        }
                                    }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (manualInputText.isNotBlank()) {
                                    val text = manualInputText
                                    showManualInput = false
                                    sendPromptAction(text)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34A853)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Send", color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MainScreenContent(
    isPhoneConnected: Boolean,
    hasActiveModelOnPhone: Boolean,
    activeModelName: String,
    sessionMessages: List<SessionChatMessage>,
    assistantState: AssistantState,
    isStreamFinished: Boolean,
    showStatusCard: Boolean,
    onToggleStatusCard: () -> Unit,
    onMicClick: () -> Unit,
    onKeyboardClick: () -> Unit,
    onOpenDetail: (SessionChatMessage) -> Unit,
    onToggleSave: (SessionChatMessage) -> Unit
) {
    val threadScrollState = rememberScrollState()

    // Auto-scroll to bottom as new tokens arrive
    LaunchedEffect(sessionMessages.size, sessionMessages.lastOrNull()?.text, assistantState) {
        delay(20)
        threadScrollState.scrollTo(threadScrollState.maxValue)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Status Pill
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF1C1C1E))
                    .clickable { onToggleStatusCard() }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isPhoneConnected) Color(0xFF34A853) else Color.Red)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Status",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            // Conversation Thread with Material Design Chat Bubbles
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .verticalScroll(threadScrollState),
                contentAlignment = Alignment.BottomCenter
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (msg in sessionMessages) {
                        if (msg.isUser) {
                            // User Chat Bubble (Right Aligned, Green)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Box(
                                    modifier = Modifier
                                        .widthIn(max = 145.dp)
                                        .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp))
                                        .background(Color(0xFF34A853))
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = msg.text,
                                        style = TextStyle(color = Color.White, fontSize = 12.sp, lineHeight = 15.sp)
                                    )
                                }
                            }
                        } else {
                            // Assistant Chat Bubble (Left Aligned, Dark Grey)
                            AssistantChatBubble(
                                msg = msg,
                                isStreamFinished = isStreamFinished,
                                onOpenDetail = onOpenDetail,
                                onToggleSave = onToggleSave
                            )
                        }
                    }

                    // Active Thinking State Bubble
                    if (assistantState == AssistantState.THINKING && (sessionMessages.isEmpty() || sessionMessages.last().isUser)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp))
                                .background(Color(0xFF1C1C1E))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "Thinking...",
                                style = TextStyle(color = Color.White, fontSize = 11.sp, lineHeight = 15.sp)
                            )
                        }
                    }
                }
            }

            // Bottom Asymmetric Blob Buttons matching Figma Exactly
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp, start = 12.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Left Mic Button
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 16.dp, bottomStart = 32.dp, bottomEnd = 24.dp))
                        .background(Color(0xFF34A853))
                        .clickable { onMicClick() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Voice Input",
                        tint = Color(0xFF141414),
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Right Keyboard Button
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 32.dp, bottomStart = 24.dp, bottomEnd = 32.dp))
                        .background(Color(0xFF34A853))
                        .clickable { onKeyboardClick() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Keyboard,
                        contentDescription = "Keyboard",
                        tint = Color(0xFF141414),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // Overlay Status Card
        if (showStatusCard) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.85f))
                    .clickable { onToggleStatusCard() },
                contentAlignment = Alignment.TopCenter
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 20.dp)
                        .width(150.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF1C1C1E))
                        .padding(12.dp)
                ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Phone:", style = TextStyle(color = Color.Gray, fontSize = 11.sp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (isPhoneConnected) Color(0xFF34A853) else Color.Red)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    if (isPhoneConnected) "Connected" else "Not connected",
                                    style = TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Model:", style = TextStyle(color = Color.Gray, fontSize = 11.sp))
                            Text(
                                if (hasActiveModelOnPhone) activeModelName else "No model",
                                style = TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AssistantChatBubble(
    msg: SessionChatMessage,
    isStreamFinished: Boolean,
    onOpenDetail: (SessionChatMessage) -> Unit,
    onToggleSave: (SessionChatMessage) -> Unit
) {
    var hasOverflow by remember(msg.text) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp))
            .background(Color(0xFF1C1C1E))
            .clickable { onOpenDetail(msg) }
            .padding(10.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = msg.text,
                    style = TextStyle(color = Color.White, fontSize = 11.sp, lineHeight = 15.sp),
                    maxLines = 4,
                    overflow = TextOverflow.Clip,
                    onTextLayout = { textLayoutResult ->
                        if (textLayoutResult.hasVisualOverflow) {
                            hasOverflow = true
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                if (isStreamFinished) {
                    Icon(
                        imageVector = if (msg.isSaved) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = "Favorite",
                        tint = if (msg.isSaved) Color(0xFF34A853) else Color.White,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { onToggleSave(msg) }
                    )
                }
            }

            // Only show "Read More..." if the text actually overflows the 4-line textbox
            if (hasOverflow) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Read More...",
                    style = TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

@Composable
fun DetailScreen(
    msg: SessionChatMessage,
    isStreamFinished: Boolean,
    onBack: () -> Unit,
    onToggleSave: () -> Unit
) {
    val scrollState = rememberScrollState()

    // Increased top and side padding to ensure icons don't overflow on round Wear OS displays
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(top = 28.dp, bottom = 20.dp, start = 24.dp, end = 24.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (isStreamFinished) {
                    IconButton(
                        onClick = onToggleSave,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = if (msg.isSaved) Icons.Default.Star else Icons.Default.StarOutline,
                            contentDescription = "Favorite",
                            tint = if (msg.isSaved) Color(0xFF34A853) else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
            ) {
                Text(
                    text = msg.text,
                    style = TextStyle(color = Color.White, fontSize = 12.sp, lineHeight = 16.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private suspend fun sendRequestToPhone(
    context: Context, 
    text: String, 
    preferredNodeId: String?, 
    onStatus: (String) -> Unit,
    onResponse: (String) -> Unit
): Boolean {
    val nodeId = preferredNodeId ?: findBestConnectedNodeId(context)
    if (nodeId == null) {
        Log.e("WearSend", "No node found to send request")
        onStatus("No Phone Found")
        
        // Fallback to socket bridge if available
        val socketResult = EmulatorBridge.sendRequest(text) { response ->
            onResponse(response)
        }
        return socketResult.isSuccess
    }

    return try {
        withTimeout(10000) {
            withContext(Dispatchers.IO) {
                Log.d("WearSend", "Dispatching DataLayer request to $nodeId: $text")
                Wearable.getMessageClient(context)
                    .sendMessage(nodeId, AiProtocol.RequestPath, AiProtocol.encode(text))
                    .awaitValue()
                Log.d("WearSend", "Dispatch SUCCESS to $nodeId")
            }
        }
        onStatus("Packet Dispatched")
        true
    } catch (e: Exception) {
        Log.e("WearSend", "Dispatch FAILED or TIMEOUT: ${e.message}", e)
        onStatus("Uplink Failed")
        
        // Fallback to socket bridge
        val socketResult = EmulatorBridge.sendRequest(text) { response ->
            onResponse(response)
        }
        socketResult.isSuccess
    }
}

private suspend fun findBestConnectedNodeId(context: Context): String? =
    withContext(Dispatchers.IO) {
        try {
            val capabilityInfo = Wearable.getCapabilityClient(context)
                .getCapability("wearable_ai_hub", com.google.android.gms.wearable.CapabilityClient.FILTER_REACHABLE)
                .awaitValue()
            
            val bestNode = capabilityInfo.nodes.firstOrNull { it.isNearby } ?: capabilityInfo.nodes.firstOrNull()
            bestNode?.id.also {
                Log.d("WearSend", "Found capability node: $it")
            }
        } catch (e: Exception) {
            Log.e("WearSend", "Capability discovery failed: ${e.message}", e)
            val nodes = Wearable.getNodeClient(context).connectedNodes.awaitValue()
            nodes.firstOrNull()?.id
        }
    }

private suspend fun <T> Task<T>.awaitValue(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        if (continuation.isActive) continuation.resume(result)
    }
    addOnFailureListener { error ->
        if (continuation.isActive) continuation.resumeWithException(error)
    }
}
