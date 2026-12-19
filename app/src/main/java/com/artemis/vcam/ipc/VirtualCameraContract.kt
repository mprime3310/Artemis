package com.artemis.vcam.ipc

import android.net.Uri

object VirtualCameraContract {
    const val AUTHORITY = "com.artemis.vcam.stream"
    val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")

    val STATUS_VISIBILITY_URI: Uri = CONTENT_URI.buildUpon().appendPath("heartbeat").build()

    const val METHOD_ATTACH = "attach"
    const val METHOD_DETACH = "detach"
    const val METHOD_STATUS = "status"
    const val METHOD_RENDER_NV21 = "renderNv21"
    const val METHOD_RENDER_JPEG = "renderJpeg"
    const val METHOD_HEARTBEAT = "heartbeat"

    const val EXTRA_SURFACE = "surface"
    const val EXTRA_WIDTH = "width"
    const val EXTRA_HEIGHT = "height"
    const val EXTRA_FORMAT = "format"
    const val EXTRA_DEATH = "death"
    const val EXTRA_QUALITY = "quality"
    const val EXTRA_ACTIVE = "active"

    const val RESULT_STREAM_ID = "stream_id"
    const val RESULT_ENABLED = "enabled"
    const val RESULT_HAS_IMAGE = "has_image"
    const val RESULT_BYTES = "bytes"
    const val RESULT_ERROR = "error"
}
