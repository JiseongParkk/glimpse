package com.example.glimpse.ui.main

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.glimpse.ui.photo.PhotoPickerScreen
import com.example.glimpse.ui.theme.TextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Preview-mode app shell: a glass bottom bar with icon-only tabs, plus pushed screens
 * (album detail, sharing, friend search, profile sub-pages). State is in memory;
 * nothing is sent to a server.
 */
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
    var profilePhoto by remember { mutableStateOf<ImageBitmap?>(null) }
    var showPhotoSheet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The picker lives here so it is still alive after the sheet closes.
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) { loadSquarePhoto(context, uri) }
                if (bitmap != null) profilePhoto = bitmap
            }
        }
    }

    // Pushed screens form a stack; the bottom bar shows only when the stack is empty.
    val stack = remember { mutableStateListOf<String>() }
    val current = stack.lastOrNull()
    fun push(name: String) { stack.add(name) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    GlassRoot {
        val album = albums.firstOrNull { it.id == openId }
        Box(Modifier.fillMaxSize().statusBarsPadding()) {
            Box(Modifier.fillMaxSize().padding(top = 14.dp, bottom = if (current == null) 72.dp else 0.dp)) {
                when (current) {
                    null -> when (tab) {
                        0 -> HomeTab(
                            albums = albums,
                            photo = profilePhoto,
                            onProfile = { tab = 4 },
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
                            photo = profilePhoto,
                            onPhotoClick = { showPhotoSheet = true },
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
                    "edit_profile" -> EditProfileScreen(photo = profilePhoto, onBack = { pop() })
                    "change_password" -> ChangePasswordScreen(onBack = { pop() })
                }
            }
            if (current == null) {
                PreviewBottomBar(
                    selected = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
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
        if (showPhotoSheet) {
            ProfilePhotoSheet(
                onPick = {
                    showPhotoSheet = false
                    photoPicker.launch("image/*")
                },
                onReset = {
                    profilePhoto = null
                    showPhotoSheet = false
                },
                onDismiss = { showPhotoSheet = false },
            )
        }
    }
}

/**
 * Bottom bar (mockup v8): a thick, square liquid glass strip with five line icons and no words.
 * The selected tab gets a thin light outline.
 */
@Composable
fun PreviewBottomBar(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = listOf(
        "홈" to LineIcon.Home,
        "앨범" to LineIcon.Photo,
        "알림" to LineIcon.Bell,
        "친구" to LineIcon.Users,
        "내 정보" to LineIcon.User,
    )
    GlassSurface(
        modifier
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
            .fillMaxWidth()
            .height(50.dp),
        radius = 20.dp,
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            tabs.forEachIndexed { index, (label, icon) ->
                val active = index == selected
                Box(
                    Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .then(
                            if (active) {
                                Modifier.border(0.6.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(13.dp))
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelect(index) }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    LineIconView(
                        icon,
                        color = if (active) Color.White else Color.White.copy(alpha = 0.7f),
                        size = 21.dp,
                    )
                }
            }
        }
    }
}

@Composable
fun AddAlbumSheet(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    GlassSheetOverlay(onDismiss = onDismiss) {
        Text("새 앨범 만들기", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        GlassField(
            value = name,
            onValueChange = { if (it.length <= 30) name = it },
            placeholder = "앨범 이름",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text("${name.length}/30", fontSize = 11.sp, color = TextMuted)
        }
        RaisedButton(
            text = "만들기",
            onClick = { onCreate(name.trim()) },
            modifier = Modifier.fillMaxWidth(),
            enabled = name.trim().isNotEmpty(),
        )
    }
}
