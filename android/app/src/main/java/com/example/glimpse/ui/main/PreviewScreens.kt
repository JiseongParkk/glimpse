package com.example.glimpse.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.example.glimpse.ui.theme.*

// ---------- Home ----------

@Composable
fun HomeTab(albums: List<DemoAlbum>, onProfile: () -> Unit, onAlbums: () -> Unit) {
    val allPhotos = albums.flatMap { it.photos }
    val monthly = listOf(6, 7, 8, 9, 10, 11).map { m -> "${m}월" to allPhotos.count { it.month == m } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Glimpse", style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.height(6.dp))
                Text("그날의 나를, 다시 만나 보세요.", style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            }
            Avatar(name = "나", size = 44, onClick = onProfile)
        }
        RaisedCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SectionTitle("내 추억 한눈에")
                DonutChart(
                    parts = albums.mapIndexed { i, a -> a.photos.size to DemoPalette[i % DemoPalette.size] },
                    centerTop = "${allPhotos.size}장",
                    centerBottom = "앨범 ${albums.size}개",
                )
                albums.forEachIndexed { i, a ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(DemoPalette[i % DemoPalette.size]))
                        Spacer(Modifier.width(10.dp))
                        Text(a.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text("${a.photos.size}장", style = MaterialTheme.typography.labelLarge, color = TextMuted)
                    }
                }
            }
        }
        RaisedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle("월별 사진", "최근 6개월")
                BarChart(monthly)
            }
        }
        RaisedButton("앨범 전체 보기", onAlbums, Modifier.fillMaxWidth(), primary = false)
    }
}

// ---------- Albums ----------

@Composable
fun AlbumsTab(albums: List<DemoAlbum>, onOpen: (Int) -> Unit, onAdd: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionTitle("내 앨범", "${albums.size}개")
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 80.dp),
            ) {
                if (albums.isEmpty()) {
                    item {
                        Text("아직 앨범이 없어요. 아래 + 버튼으로 만들어 보세요.", color = TextMuted)
                    }
                }
                items(albums, key = { it.id }) { album ->
                    RaisedCard(Modifier.fillMaxWidth(), onClick = { onOpen(album.id) }) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            AlbumStack(album.photos.take(5))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(album.title, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("멤버 ${album.members}명", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                                Text("사진 ${album.photos.size}장", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                            }
                        }
                    }
                }
            }
        }
        RaisedButton(
            text = "+ 앨범 추가",
            onClick = onAdd,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
        )
    }
}

@Composable
fun AlbumDetailScreen(album: DemoAlbum, onBack: () -> Unit, onShare: () -> Unit, onAddPhoto: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        ScreenHeader(album.title, onBack)
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("멤버 ${album.members}명 · 사진 ${album.photos.size}장",
                style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RaisedButton("추억 공유하기", onShare, Modifier.weight(1f))
                RaisedButton("사진 추가", onAddPhoto, Modifier.weight(1f), primary = false)
            }
            SectionTitle("최근 사진", "최대 5장")
            if (album.photos.isEmpty()) {
                Text("아직 사진이 없어요.", color = TextMuted)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    album.photos.take(5).forEach { photo ->
                        PhotoTile(photo, Modifier.weight(1f).aspectRatio(3f / 4f))
                    }
                }
            }
        }
    }
}

// ---------- Notifications ----------

@Composable
fun NotificationsTab(
    requests: List<DemoRequest>,
    onInvite: () -> Unit,
    onAccept: (DemoRequest) -> Unit,
    onReject: (DemoRequest) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("알림", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            RaisedButton("친구 초대", onInvite, primary = false)
        }
        if (requests.isEmpty()) {
            Text("새 알림이 없어요.", color = TextMuted)
        }
        requests.forEach { req ->
            RaisedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${req.from} · ${req.kind}", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RaisedButton("수락", { onAccept(req) }, Modifier.weight(1f))
                        RaisedButton("거절", { onReject(req) }, Modifier.weight(1f), primary = false)
                    }
                }
            }
        }
    }
}

@Composable
fun FriendSearchScreen(onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val sent = remember { mutableStateListOf<String>() }
    val results = DemoUsers.filter { query.isNotBlank() && it.contains(query.trim(), ignoreCase = true) }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeader("친구 초대", onBack)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("닉네임 검색") },
            placeholder = { Text("닉네임을 입력하세요") },
        )
        if (query.isBlank()) {
            Text("닉네임으로 친구를 찾아보세요.", color = TextMuted)
        } else if (results.isEmpty()) {
            Text("검색 결과가 없어요.", color = TextMuted)
        }
        results.forEach { name ->
            val requested = name in sent
            RaisedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name, size = 40)
                    Spacer(Modifier.width(12.dp))
                    Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    RaisedButton(
                        text = if (requested) "요청 보냄" else "친구 요청",
                        onClick = { if (!requested) sent.add(name) },
                        primary = !requested,
                        enabled = !requested,
                    )
                }
            }
        }
    }
}

// ---------- Friends & sharing ----------

@Composable
fun FriendsTab(friends: List<String>, onInvite: () -> Unit, onShare: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("친구", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            RaisedButton("친구 추가", onInvite, primary = false)
            Spacer(Modifier.width(8.dp))
            RaisedButton("추억 공유하기", onShare)
        }
        if (friends.isEmpty()) {
            Text("아직 친구가 없어요. 알림에서 친구를 초대해 보세요.", color = TextMuted)
        }
        friends.forEach { name ->
            RaisedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name, size = 40)
                    Spacer(Modifier.width(12.dp))
                    Text(name, style = MaterialTheme.typography.titleMedium)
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

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("추억 공유하기", onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RaisedButton("사진 선택", { mode = 0 }, Modifier.weight(1f), primary = mode == 0)
                RaisedButton("앨범 선택", { mode = 1 }, Modifier.weight(1f), primary = mode == 1)
            }
            if (mode == 0) {
                val pool = albums.flatMap { a -> a.photos.map { a.title to it } }
                if (pool.isEmpty()) Text("공유할 사진이 없어요.", color = TextMuted)
                pool.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (albumTitle, photo) ->
                            val key = "$albumTitle/${photo.label}"
                            val on = key in picked
                            PhotoTile(
                                photo,
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .graphicsLayer { alpha = if (on) 1f else 0.5f }
                                    .clickable { if (on) picked.remove(key) else picked.add(key) },
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                albums.forEach { a ->
                    val on = albumId == a.id
                    RaisedCard(Modifier.fillMaxWidth(), onClick = { albumId = a.id }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(a.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text(
                                if (on) "선택됨" else "사진 ${a.photos.size}장",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (on) VioletLight else TextMuted,
                            )
                        }
                    }
                }
            }
            SectionTitle("함께 나눌 친구")
            if (friends.isEmpty()) Text("공유할 친구가 없어요.", color = TextMuted)
            friends.forEach { f ->
                val on = f in chosenFriends
                RaisedCard(Modifier.fillMaxWidth(), onClick = { if (on) chosenFriends.remove(f) else chosenFriends.add(f) }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(f, size = 36)
                        Spacer(Modifier.width(12.dp))
                        Text(f, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(if (on) "선택됨" else "", style = MaterialTheme.typography.labelLarge, color = VioletLight)
                    }
                }
            }
            if (sharedOnce) {
                Text("미리보기: 서버를 연결하면 실제로 공유됩니다.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            RaisedButton(
                text = "공유하기",
                onClick = { sharedOnce = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = canShare,
            )
        }
    }
}

// ---------- Profile ----------

@Composable
fun ProfileTab(onEdit: () -> Unit, onPassword: () -> Unit) {
    var dialog by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(8.dp))
        Avatar(name = "나", size = 96)
        Text("나", style = MaterialTheme.typography.titleLarge)
        Text("user@example.com", style = MaterialTheme.typography.bodyMedium, color = TextMuted)
        Spacer(Modifier.height(8.dp))
        RaisedCard(Modifier.fillMaxWidth()) {
            Column {
                MenuRow("개인정보 수정", onClick = onEdit)
                MenuRow("비밀번호 변경", onClick = onPassword)
                MenuRow("로그아웃", onClick = { dialog = "logout" })
                MenuRow("회원 탈퇴", onClick = { dialog = "withdraw" }, color = Danger)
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

@Composable
private fun MenuRow(text: String, onClick: () -> Unit, color: Color = TextPrimary) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
    )
}

@Composable
fun EditProfileScreen(onBack: () -> Unit) {
    var nickname by remember { mutableStateOf("나") }
    var saved by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeader("개인정보 수정", onBack)
        OutlinedTextField(
            value = nickname,
            onValueChange = { nickname = it; saved = false },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("닉네임") },
        )
        OutlinedTextField(
            value = "user@example.com",
            onValueChange = {},
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = false,
            label = { Text("이메일") },
        )
        RaisedButton("저장", { saved = true }, Modifier.fillMaxWidth(), enabled = nickname.isNotBlank())
        if (saved) {
            Text("미리보기: 서버를 연결하면 저장됩니다.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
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
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeader("비밀번호 변경", onBack)
        PasswordField("현재 비밀번호", current) { current = it; done = false }
        PasswordField("새 비밀번호 (8자 이상)", next) { next = it; done = false }
        PasswordField("새 비밀번호 확인", confirm) { confirm = it; done = false }
        if (confirm.isNotEmpty() && next != confirm) {
            Text("비밀번호가 서로 달라요.", style = MaterialTheme.typography.bodySmall, color = Danger)
        }
        RaisedButton("변경하기", { done = true }, Modifier.fillMaxWidth(), enabled = valid)
        if (done) {
            Text("미리보기: 서버를 연결하면 변경됩니다.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

@Composable
private fun PasswordField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}
