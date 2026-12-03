package com.example.glimpse.data

import kotlin.math.max
import kotlin.math.min

/** 사진 속 얼굴 한 개의 위치(픽셀). ML Kit 결과를 이 형태로 바꿔서 넘긴다. */
data class FaceBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/** 잘라낼 영역(픽셀). right와 bottom은 포함하지 않는 경계다. */
data class CropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val side: Int get() = right - left
}

sealed interface SingleFaceResult {
    data object NoFace : SingleFaceResult
    data class MultipleFaces(val count: Int) : SingleFaceResult
    data class Single(val face: FaceBox) : SingleFaceResult
}

/**
 * 얼굴 등록(설계서 S05)에서 앱이 쓰는 보조 규칙이다.
 * 서버 검증을 대신하지 않는다. 앱은 얼굴이 한 명인지 미리 알려 주고, 정면 사진을 정사각형으로 자르는 데만 쓴다.
 */
object FaceCropRules {
    /** 얼굴 크기 대비 주변에 더하는 여백 비율(한쪽 기준). 제안값이며 실제 사진으로 조정한다. */
    const val MARGIN_RATIO = 0.5f

    fun checkSingleFace(faces: List<FaceBox>): SingleFaceResult = when (faces.size) {
        0 -> SingleFaceResult.NoFace
        1 -> SingleFaceResult.Single(faces[0])
        else -> SingleFaceResult.MultipleFaces(faces.size)
    }

    /**
     * 얼굴 중심을 기준으로 정사각형 영역을 만든다.
     * 사진 밖으로 나가면 사진 안으로 밀어 넣고, 사진이 작으면 가능한 가장 큰 정사각형을 쓴다.
     */
    fun squareCrop(face: FaceBox, imageWidth: Int, imageHeight: Int): CropRect {
        require(imageWidth > 0 && imageHeight > 0) { "image size must be positive" }
        val wanted = (max(face.width, face.height) * (1f + 2f * MARGIN_RATIO)).toInt()
        val side = min(wanted, min(imageWidth, imageHeight)).coerceAtLeast(1)
        val left = (face.centerX - side / 2).coerceIn(0, imageWidth - side)
        val top = (face.centerY - side / 2).coerceIn(0, imageHeight - side)
        return CropRect(left, top, left + side, top + side)
    }
}
