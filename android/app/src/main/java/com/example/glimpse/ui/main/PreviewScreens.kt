package com.example.glimpse.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.glimpse.R
import com.example.glimpse.ui.theme.Danger
import com.example.glimpse.ui.theme.TextPrimary

// Every screen sits on the GlassRoot wallpaper. Cards and buttons are glass surfaces,
// so there are no solid panels. Bottom padding keeps content clear of the glass tab bar.

// ---------- Home (mockup: 홈) ----------

@Composable
fun HomeTab(albums: List<DemoAlbum>, photo: ImageBitmap?, onProfile: () -> Unit) {
    val allPhotos = albums.flatMap { it.photos }
    val cal = java.util.Calendar.getInstance()
    // The last six months, ending with the current month (for example 7월 to 12월 in December).
    val thisMonth = cal.get(java.util.Calendar.MONTH) + 1
    val monthly = (5 downTo 0)
        .map { back -> ((thisMonth - 1 - back + 12) % 12) + 1 }
        .map { m -> "${m}월" to allPhotos.count { it.month == m } }
    val week = listOf("일", "월", "화", "수", "목", "금", "토")
    val dateText = "${cal.get(java.util.Calendar.MONTH) + 1}월 " +
        "${cal.get(java.util.Calendar.DAY_OF_MONTH)}일 " +
        "${week[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]}요일"

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlimpseAppIcon(size = 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(dateText, fontSize = 11.sp, color = TextMuted)
                Text("안녕하세요", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            }
            Avatar(name = "나", size = 34, photo = photo, onClick = onProfile)
        }
        PreviewNotice(stringResource(R.string.albums_preview_notice))
        RaisedCard(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                DonutChart(
                    parts = albums.mapIndexed { i, a -> a.photos.size to DemoPalette[i % DemoPalette.size] },
                    centerTop = "${allPhotos.size}",
                    centerBottom = "사진",
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    albums.forEachIndexed { i, a ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(DemoPalette[i % DemoPalette.size]))
                            Text("${a.title} ${a.photos.size}", fontSize = 11.sp, color = TextMuted)
                        }
                    }
                    if (albums.isEmpty()) {
                        Text("아직 앨범이 없어요", fontSize = 11.sp, color = TextMuted)
                    }
                }
            }
        }
        RaisedCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionTitle("월별 사진", "최근 6개월")
                BarChart(monthly)
            }
        }
        SectionTitle("최근 추억")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) {
                GlassSurface(Modifier.weight(1f).height(72.dp), radius = 14.dp) {}
            }
        }
    }
}

/** Small note that this is preview mode: nothing here is saved to a server. */
@Composable
fun PreviewNotice(text: String) {
    RaisedCard(Modifier.fillMaxWidth()) {
        Text(text, fontSize = 10.5.sp, color = TextPrimary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
    }
}

// ---------- Albums (mockup: 앨범) ----------

@Composable
fun AlbumsTab(albums: List<DemoAlbum>, onOpen: (Int) -> Unit, onAdd: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PageTitle("앨범")
            Spacer(Modifier.weight(1f))
            RaisedButton("+ 새 앨범", onAdd, compact = true)
        }
        if (albums.isEmpty()) {
            Text("아직 앨범이 없어요. 새 앨범을 만들어 보세요.", fontSize = 12.sp, color = TextMuted)
        } else {
            RaisedCard(Modifier.fillMaxWidth()) {
                Column {
                    albums.forEachIndexed { i, album ->
                        if (i > 0) ListDivider()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(album.id) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AlbumStack(album.photos)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    album.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "사진 ${album.photos.size}장 · 멤버 ${album.members}명",
                                    fontSize = 11.sp,
                                    color = TextMuted,
                                )
                            }
                            LineIconView(LineIcon.Chevron, TextMuted, size = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AlbumDetailScreen(album: DemoAlbum, onBack: () -> Unit, onShare: () -> Unit, onAddPhoto: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(album.title, onBack)
        RaisedCard(Modifier.fillMaxWidth()) {
            Text(
                "멤버 ${album.members}명 · 사진 ${album.photos.size}장",
                fontSize = 12.sp,
                color = TextMuted,
                modifier = Modifier.padding(14.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RaisedButton("추억 공유", onShare, Modifier.weight(1f))
            RaisedButton("사진 추가", onAddPhoto, Modifier.weight(1f), primary = false)
        }
        PreviewNotice(stringResource(R.string.album_preview_hint))
        SectionTitle("최근 사진")
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            repeat(2) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    repeat(2) {
                        GlassSurface(
                            Modifier.weight(1f).aspectRatio(1f / 1.1f),
                            radius = 14.dp,
                        ) {}
                    }
                }
            }
        }
    }
}

// ---------- Notifications (mockup: 알림) ----------

@Composable
fun NotificationsTab(
    requests: List<DemoRequest>,
    onInvite: () -> Unit,
    onAccept: (DemoRequest) -> Unit,
    onReject: (DemoRequest) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            RaisedButton("친구 초대", onInvite, compact = true, primary = false)
        }
        if (requests.isEmpty()) {
            Text("새 알림이 없어요.", fontSize = 12.sp, color = TextMuted)
        }
        requests.forEach { req ->
            RaisedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(name = req.from, size = 34)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(req.from, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text(req.kind, fontSize = 11.sp, color = TextMuted)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RaisedButton("수락", { onAccept(req) }, Modifier.weight(1f), compact = true)
                        RaisedButton("거절", { onReject(req) }, Modifier.weight(1f), primary = false, compact = true)
                    }
                }
            }
        }
    }
}

// ---------- Friend search (mockup: 친구 추가) ----------

@Composable
fun FriendSearchScreen(onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val sent = remember { mutableStateListOf<String>() }
    val results = DemoUsers.filter { query.isNotBlank() && it.contains(query.trim(), ignoreCase = true) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("친구 추가", onBack)
        GlassField(value = query, onValueChange = { query = it }, placeholder = "닉네임을 입력하세요")
        if (query.isBlank()) {
            Text("닉네임으로 친구를 찾아보세요.", fontSize = 12.sp, color = TextMuted)
        } else if (results.isEmpty()) {
            Text("검색 결과가 없어요.", fontSize = 12.sp, color = TextMuted)
        }
        if (results.isNotEmpty()) {
            RaisedCard(Modifier.fillMaxWidth()) {
                Column {
                    results.forEachIndexed { i, name ->
                        val requested = name in sent
                        if (i > 0) ListDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(name, size = 34)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            RaisedButton(
                                text = if (requested) "요청 보냄" else "친구 요청",
                                onClick = { if (!requested) sent.add(name) },
                                primary = !requested,
                                enabled = !requested,
                                compact = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------- Friends & sharing (mockup: 친구) ----------

@Composable
fun FriendsTab(friends: List<String>, onInvite: () -> Unit, onShare: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            RaisedButton("친구 추가", onInvite, compact = true, primary = false)
        }
        RaisedButton("추억 공유", onShare, Modifier.fillMaxWidth())
        if (friends.isEmpty()) {
            Text("아직 친구가 없어요. 친구 추가로 초대해 보세요.", fontSize = 12.sp, color = TextMuted)
        } else {
            RaisedCard(Modifier.fillMaxWidth()) {
                Column {
                    friends.forEachIndexed { i, name ->
                        if (i > 0) ListDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(name, size = 34)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            LineIconView(LineIcon.Chevron, TextMuted, size = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ShareScreen(friends: List<String>, albums: List<DemoAlbum>, presetAlbumId: Int?, onBack: () -> Unit) {
    var mode by rememberSaveable { mutableIntStateOf(if (presetAlbumId != null && presetAlbumId >= 0) 1 else 0) }
    var albumId by remember { mutableIntStateOf(presetAlbumId ?: -1) }
    val picked = remember { mutableStateListOf<String>() }
    val chosenFriends = remember { mutableStateListOf<String>() }
    var sharedOnce by remember { mutableStateOf(false) }
    val canShare = chosenFriends.isNotEmpty() && (if (mode == 0) picked.isNotEmpty() else albumId >= 0)

    Column(
        Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("추억 공유", onBack)

        // Segment control: photos / album.
        GlassSurface(Modifier.fillMaxWidth().height(36.dp), radius = 12.dp) {
            Row(Modifier.fillMaxSize().padding(3.dp)) {
                listOf("사진", "앨범").forEachIndexed { i, label ->
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(9.dp))
                            .then(
                                if (mode == i) {
                                    Modifier.border(0.6.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { mode = i },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (mode == i) TextPrimary else TextMuted,
                        )
                    }
                }
            }
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (mode == 0) {
                val pool = albums.flatMap { a -> a.photos.map { a.title to it } }
                if (pool.isEmpty()) {
                    Text("공유할 사진이 없어요.", fontSize = 12.sp, color = TextMuted)
                    repeat(2) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(3) {
                                GlassSurface(Modifier.weight(1f).aspectRatio(1f), radius = 14.dp) {}
                            }
                        }
                    }
                } else {
                    pool.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (albumTitle, photo) ->
                                val key = "$albumTitle/${photo.label}"
                                val on = key in picked
                                Box(Modifier.weight(1f).aspectRatio(1f)) {
                                    GlassSurface(
                                        Modifier
                                            .fillMaxSize()
                                            .graphicsLayer { alpha = if (on) 1f else 0.5f }
                                            .clickable { if (on) picked.remove(key) else picked.add(key) },
                                        radius = 14.dp,
                                    ) {}
                                    if (on) {
                                        SelectTick(Modifier.align(Alignment.TopEnd).padding(6.dp))
                                    }
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                RaisedCard(Modifier.fillMaxWidth()) {
                    Column {
                        albums.forEachIndexed { i, a ->
                            if (i > 0) ListDivider()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { albumId = a.id }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(a.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary, modifier = Modifier.weight(1f))
                                Text(
                                    if (albumId == a.id) "선택됨" else "사진 ${a.photos.size}장",
                                    fontSize = 11.sp,
                                    color = TextMuted,
                                )
                            }
                        }
                    }
                }
            }

            SectionTitle("함께 나눌 친구")
            if (friends.isEmpty()) {
                Text("공유할 친구가 없어요.", fontSize = 12.sp, color = TextMuted)
            } else {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    friends.forEach { f ->
                        val on = f in chosenFriends
                        GlassSurface(
                            Modifier
                                .height(28.dp)
                                .clickable { if (on) chosenFriends.remove(f) else chosenFriends.add(f) },
                            radius = 12.dp,
                            tint = if (on) Color.White.copy(alpha = 0.14f) else Color.Transparent,
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                f,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                                modifier = Modifier.padding(horizontal = 11.dp),
                            )
                        }
                    }
                }
            }
            if (sharedOnce) {
                Text("미리보기: 서버를 연결하면 실제로 공유됩니다.", fontSize = 11.sp, color = TextMuted)
            }
        }

        RaisedButton(
            text = "공유하기",
            onClick = { sharedOnce = true },
            modifier = Modifier.fillMaxWidth(),
            enabled = canShare,
        )
    }
}

// ---------- Profile (mockup: 내 정보) ----------

@Composable
fun ProfileTab(photo: ImageBitmap?, onPhotoClick: () -> Unit, onEdit: () -> Unit, onPassword: () -> Unit) {
    var dialog by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageTitle("내 정보")
        RaisedCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(76.dp)) {
                    Avatar(name = "나", size = 76, photo = photo, onClick = onPhotoClick)
                    // Camera badge sits outside the circle, at the bottom-right corner.
                    GlassSurface(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 3.dp, y = 3.dp)
                            .size(26.dp)
                            .clickable(onClick = onPhotoClick),
                        radius = 999.dp,
                        tint = Color.White.copy(alpha = 0.14f),
                        contentAlignment = Alignment.Center,
                    ) {
                        LineIconView(LineIcon.Camera, TextPrimary, size = 13.dp)
                    }
                }
                Text("나", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                Text("user@example.com", fontSize = 12.sp, color = TextMuted)
            }
        }
        RaisedCard(Modifier.fillMaxWidth()) {
            Column {
                ProfileMenuRow(LineIcon.Edit, "개인정보 수정", onClick = onEdit)
                ListDivider()
                ProfileMenuRow(LineIcon.Lock, "비밀번호 변경", onClick = onPassword)
                ListDivider()
                ProfileMenuRow(LineIcon.Logout, "로그아웃", onClick = { dialog = "logout" }, showChevron = false)
                ListDivider()
                ProfileMenuRow(LineIcon.Trash, "회원 탈퇴", onClick = { dialog = "withdraw" }, color = Danger, showChevron = false)
            }
        }
    }

    if (dialog.isNotEmpty()) {
        val isLogout = dialog == "logout"
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text(if (isLogout) "로그아웃할까요?" else "정말 탈퇴할까요?") },
            text = { Text("미리보기에서는 실제로 처리되지 않아요. 서버를 연결하면 동작합니다.") },
            confirmButton = {
                TextButton(onClick = { dialog = "" }) {
                    Text(if (isLogout) "로그아웃" else "탈퇴", color = Danger)
                }
            },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text("취소") } },
        )
    }
}

/** Bottom sheet for choosing the profile photo. Shown by PreviewApp over the whole screen. */
@Composable
fun ProfilePhotoSheet(onPick: () -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    GlassSheetOverlay(onDismiss = onDismiss) {
        Text("프로필 사진", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        RaisedButton("앨범에서 선택", onClick = onPick, modifier = Modifier.fillMaxWidth())
        RaisedButton("기본 프로필로", onClick = onReset, modifier = Modifier.fillMaxWidth(), primary = false)
        RaisedButton("닫기", onClick = onDismiss, modifier = Modifier.fillMaxWidth(), primary = false)
    }
}

@Composable
private fun ProfileMenuRow(
    icon: LineIcon,
    text: String,
    onClick: () -> Unit,
    color: Color = TextPrimary,
    showChevron: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIconView(icon, color, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 14.sp, color = color, modifier = Modifier.weight(1f))
        if (showChevron) {
            LineIconView(LineIcon.Chevron, TextMuted, size = 16.dp)
        }
    }
}

// ---------- Edit profile & password (sub-screens of 내 정보) ----------

@Composable
fun EditProfileScreen(photo: ImageBitmap?, onBack: () -> Unit) {
    var nickname by remember { mutableStateOf("나") }
    var saved by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("개인정보 수정", onBack)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(name = "나", size = 76, photo = photo)
        }
        GlassField(
            value = nickname,
            onValueChange = { nickname = it; saved = false },
            placeholder = "닉네임",
        )
        RaisedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("이메일", fontSize = 11.sp, color = TextMuted)
                Text("user@example.com", fontSize = 14.sp, color = TextPrimary)
            }
        }
        RaisedButton("저장", { saved = true }, Modifier.fillMaxWidth(), enabled = nickname.isNotBlank())
        if (saved) {
            Text("미리보기: 서버를 연결하면 저장됩니다.", fontSize = 11.sp, color = TextMuted)
        }
    }
}

@Composable
fun ChangePasswordScreen(onBack: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var done by remember { mutableStateOf(false) }
    val valid = current.isNotEmpty() && next.length >= 8 && next == confirm
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("비밀번호 변경", onBack)
        GlassField(value = current, onValueChange = { current = it; done = false }, placeholder = "현재 비밀번호", password = true)
        GlassField(value = next, onValueChange = { next = it; done = false }, placeholder = "새 비밀번호 (8자 이상)", password = true)
        GlassField(value = confirm, onValueChange = { confirm = it; done = false }, placeholder = "새 비밀번호 확인", password = true)
        if (confirm.isNotEmpty() && next != confirm) {
            Text("비밀번호가 서로 달라요.", fontSize = 11.sp, color = Danger)
        }
        RaisedButton("변경하기", { done = true }, Modifier.fillMaxWidth(), enabled = valid)
        if (done) {
            Text("미리보기: 서버를 연결하면 변경됩니다.", fontSize = 11.sp, color = TextMuted)
        }
    }
}
