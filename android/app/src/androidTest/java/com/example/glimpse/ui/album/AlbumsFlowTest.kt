package com.example.glimpse.ui.album

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.example.glimpse.data.LocalPreviewRepository
import com.example.glimpse.ui.theme.GlimpseTheme
import org.junit.Rule
import org.junit.Test

class AlbumsFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun validatesNameCreatesAlbumAndOpensPhotoPreview() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        compose.onNodeWithText("아직 앨범이 없어요").assertIsDisplayed()
        compose.onNodeWithText("앨범 만들기").performClick()
        // The screen heading and button share a label; select the clickable one.
        val submit = compose.onNode(hasText("앨범 만들기") and hasClickAction())
        submit.assertIsNotEnabled()
        compose.onNodeWithText("앨범 이름").performTextInput("   ")
        submit.assertIsNotEnabled()
        compose.onNodeWithText("앨범 이름").performTextReplacement("가".repeat(51))
        submit.assertIsNotEnabled()
        compose.onNodeWithText("앨범 이름").performTextReplacement("  제주 여행  ")
        submit.performClick()
        compose.onNodeWithText("제주 여행").assertIsDisplayed().performClick()
        compose.onNodeWithText("사진 골라 미리보기").performClick()
        compose.onNodeWithText("사진 선택").assertIsDisplayed()
        compose.onNodeWithText("← 앨범으로").performClick()
        compose.onNodeWithText("← 내 앨범").performClick()
        compose.onNodeWithText("1개").assertIsDisplayed()
    }

    @Test fun cancellingDraftDoesNotCreateAlbum() {
        compose.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        compose.onNodeWithText("앨범 만들기").performClick()
        compose.onNodeWithText("앨범 이름").performTextInput("취소할 앨범")
        compose.onNodeWithText("← 내 앨범").performClick()
        compose.onNodeWithText("계속 작성").performClick()
        compose.onNodeWithText("앨범 이름").assertTextContains("취소할 앨범")
        compose.onNodeWithText("← 내 앨범").performClick()
        compose.onNodeWithText("작성 취소").performClick()
        compose.onNodeWithText("아직 앨범이 없어요").assertIsDisplayed()
    }

    @Test fun draftAndCreatedAlbumsSurviveActivityRestoration() {
        val restore = StateRestorationTester(compose)
        restore.setContent { GlimpseTheme { AlbumsApp(LocalPreviewRepository()) } }
        compose.onNodeWithText("앨범 만들기").performClick()
        compose.onNodeWithText("앨범 이름").performTextInput("클라우드 팀")
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("앨범 이름").assertTextContains("클라우드 팀")
        compose.onNode(hasText("앨범 만들기") and hasClickAction()).performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("클라우드 팀").assertIsDisplayed().performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("클라우드 팀").assertIsDisplayed()
        compose.onNodeWithText("← 내 앨범").performClick()
        compose.onNodeWithText("1개").assertIsDisplayed()
    }
}
