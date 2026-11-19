package com.example.glimpse.data

data class Album(val id: String, val title: String, val status: String, val role: String)

data class AlbumPhoto(val id: String, val status: String, val createdAt: String, val displayUrl: String)

data class UploadTicket(val photoId: String, val uploadUrl: String, val method: String, val headers: Map<String, String>)

enum class UploadStep { REQUESTING, UPLOADING, CONFIRMING }
