package com.example.glimpse.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.glimpse.ui.photo.PhotoPickerScreen
import com.example.glimpse.ui.theme.*

/**
 * Preview-mode app shell: bottom tabs plus pushed screens (album detail, sharing,
 * friend search, profile sub-pages). State is in memory; nothing is sent to a server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewApp() {
    val albums = remember { mutableStateListOf<DemoAlbum>().apply { addAll(initialDemoAlbums()) } }
    val requests = remember { mutableStateListOf<DemoRequest>() }
    val friends = remember { mutableStateListOf<String>() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var nextId by remember { mutableIntStateOf(4) }
    var openId by remember { mutableIntStateOf(-1) }
    var pickerTitle by remember { mutableStateOf("") }
    var showAddAlbum by remember { mutableStateOf(false) }

    // Pushed screens form a stack; the bottom bar shows only when the stack is empty.
    val stack = remember { mutableStateListOf<String>() }
    val current = stack.lastOrNull()
    fun push(name: String) { stack.add(name) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    Scaffold(
        containerColor = Ink1,
        bottomBar = {
            if (current == null) {
                PreviewBottomBar(selected = tab, onSelect = { tab = it })
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            val album = albums.firstOrNull { it.id == openId }
            when (current) {
                null -> when (tab) {
                    0 -> HomeTab(
                        albums = albums,
                        onProfile = { tab = 4 },
                        onAlbums = { tab = 1 },
                    )
                    1 -> AlbumsTab(
                        albums = albums,
                        onOpen = { openId = it; push("detail") },
                        onAdd = { showAddAlbum = true },
                    )
                    2 -> NotificationsTab(
                        requests = requests,
                        onInvite = { push("friend_search") },
                        onAccept = { req ->
                            requests.remove(req)
                            if (req.kind == "친구 요청") friends.add(req.from)
                        },
                        onReject = { req -> requests.remove(req) },
                    )
                    3 -> FriendsTab(
                        friends = friends,
                        onInvite = { push("friend_search") },
                        onShare = { push("share") },
                    )
                    else -> ProfileTab(
                        onEdit = { push("edit_profile") },
                        onPassword = { push("change_password") },
                    )
                }
                "detail" -> if (album != null) {
                    AlbumDetailScreen(
                        album = album,
                        onBack = { pop() },
                        onShare = { push("share_album") },
                        onAddPhoto = { pickerTitle = album.title; push("picker") },
                    )
                }
                "share_album" -> ShareScreen(
                    friends = friends,
                    albums = albums,
                    presetAlbumId = openId,
                    onBack = { pop() },
                )
                "share" -> ShareScreen(
                    friends = friends,
                    albums = albums,
                    presetAlbumId = null,
                    onBack = { pop() },
                )
                "picker" -> PhotoPickerScreen(albumTitle = pickerTitle, onBack = { pop() })
                "friend_search" -> FriendSearchScreen(onBack = { pop() })
                "edit_profile" -> EditProfileScreen(onBack = { pop() })
                "change_password" -> ChangePasswordScreen(onBack = { pop() })
            }
        }
    }

    if (showAddAlbum) {
        AddAlbumSheet(
            onDismiss = { showAddAlbum = false },
            onCreate = { name ->
                albums.add(0, DemoAlbum(nextId, name, 1, emptyList()))
                nextId += 1
                showAddAlbum = false
            },
        )
    }
}

@Composable
fun PreviewBottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("홈", "앨범", "알림", "친구", "내 정보")
    Surface(color = Ink2, shadowElevation = 16.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceAround,
        ) {
            labels.forEachIndexed { index, label ->
                val active = index == selected
                Column(
                    Modifier.weight(1f).clickable { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .width(28.dp)
                            .height(4.dp)
                            .shadow(if (active) 8.dp else 0.dp, CircleShape, ambientColor = VioletDeep, spotColor = VioletDeep)
                            .clip(CircleShape)
                            .background(
                                if (active) Brush.horizontalGradient(listOf(VioletLight, VioletDeep))
                                else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
                            )
                    )
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) TextPrimary else TextMuted,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAlbumSheet(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Ink2) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("새 앨범 만들기", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 30) name = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("앨범 이름") },
                supportingText = { Text("${name.length}/30") },
            )
            RaisedButton(
                text = "만들기",
                onClick = { onCreate(name.trim()) },
                modifier = Modifier.fillMaxWidth(),
                enabled = name.trim().isNotEmpty(),
            )
        }
    }
}
