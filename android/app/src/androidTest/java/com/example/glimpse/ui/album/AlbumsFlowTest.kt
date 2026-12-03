package com.example.glimpse.ui.album

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.glimpse.data.AlbumDetail
import com.example.glimpse.data.GlimpseRepository
import com.example.glimpse.data.LocalPreviewRepository
import com.example.glimpse.ui.theme.GlimpseTheme
import org.junit.Rule
import org.junit.Test

/**
 * Preview mode (no server) runs the glass preview screens. These tests walk the album flow:
 * bottom bar "앨범" tab, the "새 앨범" sheet, the album detail screen and the photo picker.
 */
class AlbumsFlowTest {
    @get:Rule val compose = createComposeRule()

    private val emptyMessage = "아직 앨범이 없어요. 새 앨범을 만들어 보세요."

    private fun openAlbumsTab() = compose.onNodeWithContentDescription("앨범").performClick()
    private fun nameField() = compose.onNode(hasSetTextAction())
    private fun submit() = compose.onNode(hasText("만들기") and hasClickAction())

    @Test fun signedInOwnerCreatesAndRenamesAlbumWithMixedText() {
        val store = LocalPreviewRepository()
        val repository = object : GlimpseRepository by store {
            override val isRemote = true
            override val isSignedIn = false
            override suspend fun signIn(email: String, password: String) = Unit
            override suspend fun albumDetail(albumId: String) = AlbumDetail(store.albums().first { it.id == albumId }, 1)
        }
        compose.setContent { GlimpseTheme { AlbumsApp(repository) } }
        compose.onNode(hasText("이메일") and hasSetTextAction()).performTextInput("student@example.com")
        compose.onNode(hasText("비밀번호") and hasSetTextAction()).performTextInput("test1234")
        compose.onNode(hasText("로그인") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithContentDescription("홈").assertIsSelected()
        openAlbumsTab()
        compose.onNodeWithText("+ 새 앨범").performClick()
        nameField().performTextInput("전주")
        nameField().performTextInput("Trip")
        nameField().performTextInput("2026")
        submit().performClick()
        compose.onNodeWithText("전주Trip2026").performScrollTo().performClick()
        compose.onNodeWithText("내 사진").assertExists()
        compose.onNodeWithText("앨범 설정").performClick()
        compose.onNodeWithText("앨범 이름 변경").performScrollTo().performClick()
        nameField().assertTextContains("전주Trip2026")
        nameField().performTextReplacement("AI")
        nameField().performTextInput("동아리")
        nameField().performTextInput("2")
        compose.onNode(hasText("저장") and hasClickAction()).performClick()
        compose.onNodeWithText("AI동아리2").assertExists()
        compose.onNodeWithText("← 앨범으로").performClick()
        compose.onNodeWithText("AI동아리2").assertExists()
        compose.onNodeWithText("← 내 앨범").performClick()
        compose.onNodeWithContentDescription("앨범").assertIsSelected()
        compose.onNodeWithText("AI동아리2").assertExists()
    }

    @Test fun profileSavesMixedNicknameInCurrentSession() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        compose.onNodeWithContentDescription("내 정보").performClick()
        compose.onNodeWithText("개인정보 수정").performScrollTo().performClick()
        nameField().performTextReplacement("23")
        nameField().performTextInput("학번")
        nameField().performTextInput("AI")
        compose.onNode(hasText("저장") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("23학번AI").assertExists()
        compose.onNodeWithText("개인정보 수정").performScrollTo().performClick()
        nameField().assertTextContains("23학번AI")
    }

    @Test fun previewRenamesFromSettingsOnly() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        openAlbumsTab()
        compose.onNodeWithText("+ 새 앨범").performClick()
        nameField().performTextInput("전북대AI2026")
        submit().performClick()
        compose.onNodeWithText("전북대AI2026").performClick()
        compose.onNodeWithText("앨범 이름 변경").assertDoesNotExist()
        compose.onNodeWithText("앨범 설정").performClick()
        compose.onNodeWithText("앨범 이름 변경").performClick()
        nameField().performTextReplacement("MT2학년")
        compose.onNode(hasText("저장") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("MT2학년").assertExists()
    }

    @Test fun validatesNameCreatesAlbumAndOpensPhotoPreview() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        openAlbumsTab()
        compose.onNodeWithText(emptyMessage).assertIsDisplayed()
        compose.onNodeWithText("+ 새 앨범").performClick()
        submit().assertIsNotEnabled()
        nameField().performTextInput("   ")
        submit().assertIsNotEnabled()
        nameField().performTextReplacement("가".repeat(51))
        submit().assertIsNotEnabled()
        nameField().performTextReplacement("  제주 여행  ")
        submit().performClick()
        // The title is trimmed, and the new album appears in the list.
        compose.onNodeWithText("제주 여행").assertIsDisplayed().performClick()
        compose.onNodeWithText("멤버 1명 · 사진 0장").assertIsDisplayed()
        compose.onNodeWithText("사진 추가").performClick()
        compose.onNodeWithText("사진 선택").assertIsDisplayed()
        compose.onNodeWithText("← 앨범으로").performClick()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("사진 0장 · 멤버 1명", substring = true).assertIsDisplayed()
    }

    @Test fun closingSheetDoesNotCreateAlbum() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        openAlbumsTab()
        compose.onNodeWithText("+ 새 앨범").performClick()
        nameField().performTextInput("취소할 앨범")
        // Tapping the dark area outside the sheet closes it without creating anything.
        compose.onNodeWithContentDescription("시트 닫기").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(emptyMessage).assertIsDisplayed()
        // A reopened sheet starts empty.
        compose.onNodeWithText("+ 새 앨범").performClick()
        submit().assertIsNotEnabled()
    }

    @Test fun draftAndCreatedAlbumsSurviveActivityRestoration() {
        val restore = StateRestorationTester(compose)
        restore.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        openAlbumsTab()
        compose.onNodeWithText("+ 새 앨범").performClick()
        nameField().performTextInput("클라우드 팀")
        restore.emulateSavedInstanceStateRestore()
        // Still on the albums tab, with the sheet open and the typed name kept.
        nameField().assertTextContains("클라우드 팀")
        submit().performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("클라우드 팀").assertIsDisplayed().performClick()
        restore.emulateSavedInstanceStateRestore()
        // Still on the album detail screen.
        compose.onNodeWithText("멤버 1명 · 사진 0장").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("클라우드 팀").assertIsDisplayed()
    }
}
