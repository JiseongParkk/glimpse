package com.example.glimpse.ui.main

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.foundation.text.input.rememberTextFieldState
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.Loadable
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.data.GlimpseException
import com.example.glimpse.ui.album.JoinWithLinkButton
import com.example.glimpse.ui.auth.ProfilePasswordReset
import java.util.UUID
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.glimpse.R
import com.example.glimpse.ui.photo.PhotoPickerScreen
import com.example.glimpse.ui.photo.loadPhotoPreview
import com.example.glimpse.ui.theme.Danger
import com.example.glimpse.ui.theme.TextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** On wide screens (landscape, tablets) the content stays a centred column this wide. */
private val MaxContentWidth = 320.dp

/**
 * Preview-mode app shell: a glass bottom bar with icon-only tabs, plus pushed screens
 * (album detail, sharing, friend search, profile sub-pages).
 *
 * Data (albums, friends, profile photo) is kept in [PreviewViewModel]; where the user is
 * (tab, open screens, open sheet) is kept with rememberSaveable. Both survive a rotation.
 */
@Composable
fun PreviewApp(remote: GlimpseViewModel? = null, onOpenAlbum: (String) -> Unit = {},
               onShareAlbum: (String) -> Unit = {}) {
    val state = remote?.glassSession ?: viewModel<PreviewViewModel>().state
    val listing = remote?.albums
    val entries = (listing as? Loadable.Ready)?.value.orEmpty()
    var details by remember(listing) { mutableStateOf(emptyMap<String, DemoAlbum>()) }
    var failed by remember(listing) { mutableStateOf(false) }
    LaunchedEffect(listing, remote) {
        if (remote != null) for (entry in entries) {
            try {
                details = details + (entry.id to remote.glassAlbum(entry))
            } catch (error: GlimpseException) {
                if (error.code == "SESSION_EXPIRED") { remote.signOut(); break }
                failed = true
            }
        }
    }
    val albums = if (remote == null) state.albums.toList() else entries.map {
        details[it.id] ?: DemoAlbum(it.id, it.title, null, emptyList())
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openId by rememberSaveable { mutableStateOf("") }
    var pickerTitle by rememberSaveable { mutableStateOf("") }
    var showAddAlbum by rememberSaveable { mutableStateOf(false) }
    var showPhotoSheet by rememberSaveable { mutableStateOf(false) }
    var draftId by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(remote?.createdDraft, draftId) {
        if (remote != null && draftId.isNotEmpty() && remote.createdDraft == draftId) showAddAlbum = false
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The picker lives here so it is still alive after the sheet closes.
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                // loadPhotoPreview reads a size-limited copy and applies the photo's rotation.
                val bitmap = withContext(Dispatchers.IO) {
                    try {
                        loadPhotoPreview(context.contentResolver, uri).bitmap.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }
                if (bitmap != null) state.profilePhoto = bitmap
            }
        }
    }

    // Pushed screens form a stack; the bottom bar shows only when the stack is empty.
    val stack = rememberSaveable(
        saver = listSaver<SnapshotStateList<String>, String>(
            save = { it.toList() },
            restore = { it.toMutableStateList() },
        ),
    ) { mutableStateListOf<String>() }
    val current = stack.lastOrNull()
    fun push(name: String) { stack.add(name) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    GlassRoot {
        val album = albums.firstOrNull { it.id == openId }
        if (current == "picker") {
            // The photo picker has its own full-screen layout, so it is shown at normal size.
            UnscaledContent {
                PhotoPickerScreen(albumTitle = pickerTitle, onBack = { pop() })
            }
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                    )
            ) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = MaxContentWidth)
                        .fillMaxSize()
                        .padding(top = 14.dp, bottom = if (current == null) 72.dp else 0.dp)
                ) {
                    when (current) {
                        null -> when (tab) {
                            0 -> HomeTab(
                                albums = albums,
                                photo = state.profilePhoto,
                                onProfile = { tab = 4 }, preview = remote == null,
                                overviewReady = remote == null || (listing is Loadable.Ready && details.size == entries.size),
                                overviewError = failed || listing is Loadable.Failed,
                                onRetry = { remote?.refreshAlbums() },
                                onOpenAlbum = onOpenAlbum,
                            )
                            1 -> AlbumsTab(
                                albums = albums,
                                onOpen = { if (remote != null) onOpenAlbum(it) else { openId = it; push("detail") } },
                                onAdd = {
                                    remote?.resetCreateState()
                                    draftId = "album-${UUID.randomUUID()}"
                                    showAddAlbum = true
                                },
                                loading = listing == Loadable.Loading, error = (listing as? Loadable.Failed)?.message,
                                tools = { if (remote != null) {
                                    JoinWithLinkButton(remote)
                                    RaisedButton("새로고침", remote::refreshAlbums, primary = false, compact = true)
                                } },
                            )
                            2 -> NotificationsTab(
                                requests = state.requests,
                                onInvite = { push("friend_search") },
                                onAccept = { state.accept(it) },
                                onReject = { state.reject(it) },
                            )
                            3 -> FriendsTab(
                                friends = state.friends,
                                onInvite = { push("friend_search") },
                                onShare = { push(if (remote == null) "share" else "invite_album") },
                            )
                            else -> ProfileTab(
                                photo = state.profilePhoto,
                                onPhotoClick = { showPhotoSheet = true },
                                onEdit = { push("edit_profile") },
                                onPassword = { remote?.clearAuthErrors(); push("change_password") },
                                account = remote?.signedInEmail, nickname = state.nickname,
                                onLogout = remote?.let { it::signOut },
                            )
                        }
                        "detail" -> if (album != null) {
                            AlbumDetailScreen(
                                album = album,
                                onBack = { pop() },
                                onShare = { push("share_album") },
                                onSettings = { push("album_settings") },
                                onAddPhoto = { pickerTitle = album.title; push("picker") },
                            )
                        }
                        "album_settings" -> if (album != null) {
                            PreviewAlbumSettings(album, onBack = { pop() }, onRename = { state.renameAlbum(album.id, it) })
                        }
                        "share_album" -> ShareScreen(
                            friends = state.friends,
                            albums = albums,
                            presetAlbumId = openId,
                            onBack = { pop() },
                        )
                        "share" -> ShareScreen(
                            friends = state.friends,
                            albums = albums,
                            presetAlbumId = null,
                            onBack = { pop() },
                        )
                        "invite_album" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            ScreenHeader("앨범 초대", onBack = { pop() })
                            val owned = entries.filter { it.role == "OWNER" }
                            if (owned.isEmpty()) Text("직접 만든 앨범에서 초대 링크를 발급할 수 있어요.", color = TextPrimary)
                            owned.forEach { album -> RaisedButton(album.title, { onShareAlbum(album.id) }) }
                            if (remote != null) JoinWithLinkButton(remote)
                        }
                        "friend_search" -> FriendSearchScreen(onBack = { pop() }, onAlbumInvite = remote?.let { { push("invite_album") } })
                        "edit_profile" -> EditProfileScreen(photo = state.profilePhoto, onBack = { pop() }, account = remote?.signedInEmail, initialName = state.nickname, onSave = { state.nickname = it })
                        "change_password" -> if (remote != null) ProfilePasswordReset(remote) { pop() } else ChangePasswordScreen(onBack = { pop() })
                    }
                }
                if (current == null) {
                    PreviewBottomBar(
                        selected = tab,
                        onSelect = { tab = it },
                        modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = MaxContentWidth),
                    )
                }
            }
        }
        if (showAddAlbum) {
            AddAlbumSheet(
                onDismiss = { if (remote?.createState != ActionState.Busy) showAddAlbum = false },
                serverState = remote?.createState,
                onCreate = { name ->
                    if (remote == null) {
                        state.createAlbum(name)
                        showAddAlbum = false
                    } else remote.createAlbum(name, draftId) {}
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
                    state.profilePhoto = null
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
                        .clickable(role = Role.Tab) { onSelect(index) }
                        .semantics {
                            contentDescription = label
                            this.selected = active
                        },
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

/** Sheet for a new album. The name is trimmed and may be up to 50 characters, like on the server. */
@Composable
fun AddAlbumSheet(onDismiss: () -> Unit, serverState: ActionState? = null, onCreate: (String) -> Unit) {
    val name = rememberTextFieldState()
    val title = name.text.toString().trim()
    val length = title.codePointCount(0, title.length)
    val busy = serverState == ActionState.Busy
    val tooLong = length > PREVIEW_TITLE_MAX_LENGTH
    GlassSheetOverlay(onDismiss = onDismiss) {
        Text("새 앨범 만들기", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        GlassNameField(name, label = "앨범 이름", enabled = !busy)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                "$length/$PREVIEW_TITLE_MAX_LENGTH",
                fontSize = 11.sp,
                color = if (tooLong) Danger else TextMuted,
            )
        }
        if (serverState is ActionState.Failed) Text(serverState.message, color = Danger)
        if (serverState == null) Text(stringResource(R.string.albums_preview_notice), fontSize = 10.5.sp, color = TextMuted)
        RaisedButton(
            text = if (busy) "만드는 중…" else "만들기",
            onClick = { onCreate(title) },
            modifier = Modifier.fillMaxWidth(),
            enabled = length > 0 && !tooLong && !busy,
        )
    }
}
