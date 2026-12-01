package com.example.glimpse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceCropTest {
    @Test
    fun noFaceMeansNoFace() {
        assertEquals(SingleFaceResult.NoFace, FaceCropRules.checkSingleFace(emptyList()))
    }

    @Test
    fun oneFaceIsAccepted() {
        val face = FaceBox(400, 300, 600, 500)
        assertEquals(SingleFaceResult.Single(face), FaceCropRules.checkSingleFace(listOf(face)))
    }

    @Test
    fun severalFacesAreRejectedWithTheCount() {
        val faces = listOf(FaceBox(0, 0, 10, 10), FaceBox(20, 0, 30, 10))
        assertEquals(SingleFaceResult.MultipleFaces(2), FaceCropRules.checkSingleFace(faces))
    }

    @Test
    fun cropCentersOnTheFace() {
        // 얼굴 200px, 여백 포함 400px 정사각형이 얼굴 중심(500, 400)에 놓여야 한다.
        val crop = FaceCropRules.squareCrop(FaceBox(400, 300, 600, 500), imageWidth = 1000, imageHeight = 800)
        assertEquals(CropRect(300, 200, 700, 600), crop)
    }

    @Test
    fun cropIsMovedInsideWhenFaceIsNearTheTopLeftCorner() {
        val crop = FaceCropRules.squareCrop(FaceBox(0, 0, 100, 100), imageWidth = 1000, imageHeight = 800)
        assertEquals(CropRect(0, 0, 200, 200), crop)
    }

    @Test
    fun cropIsMovedInsideWhenFaceIsNearTheBottomRightCorner() {
        val crop = FaceCropRules.squareCrop(FaceBox(900, 300, 1000, 400), imageWidth = 1000, imageHeight = 800)
        assertEquals(CropRect(800, 250, 1000, 450), crop)
    }

    @Test
    fun cropNeverLeavesTheImageOrStopsBeingSquare() {
        val image = 640 to 480
        val faces = listOf(
            FaceBox(0, 0, 50, 50),
            FaceBox(590, 430, 640, 480),
            FaceBox(300, 200, 340, 260),
            FaceBox(10, 10, 630, 470), // 얼굴이 사진 거의 전체인 경우
        )
        for (face in faces) {
            val crop = FaceCropRules.squareCrop(face, image.first, image.second)
            assertEquals("square for $face", crop.side, crop.bottom - crop.top)
            assertTrue("inside for $face", crop.left >= 0 && crop.top >= 0)
            assertTrue("inside for $face", crop.right <= image.first && crop.bottom <= image.second)
        }
    }

    @Test
    fun whenFaceIsLargerThanTheImageTheCropIsTheLargestSquareThatFits() {
        // 얼굴 200px이면 여백 포함 400px이 필요하지만 사진은 300x120이라 120px 정사각형이 최대다.
        val crop = FaceCropRules.squareCrop(FaceBox(50, 0, 250, 200), imageWidth = 300, imageHeight = 120)
        assertEquals(CropRect(90, 0, 210, 120), crop)
    }
}
