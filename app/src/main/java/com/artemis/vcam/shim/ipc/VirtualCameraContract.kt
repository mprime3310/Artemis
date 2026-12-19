package com.artemis.vcam.shim.ipc

import android.net.Uri

object VirtualCameraContract {
    const val AUTHORITY = "com.artemis.vcam.legacy"
    val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")

    /** Read-only file descriptor of the active image/MP4 for legacy hook loaders. */
    val ACTIVE_MEDIA_URI: Uri = CONTENT_URI.buildUpon().appendPath("active_media").build()

    val STATUS_VISIBILITY_URI: Uri = CONTENT_URI.buildUpon().appendPath("heartbeat").build()

    const val METHOD_ATTACH = "attach"
    const val METHOD_DETACH = "detach"
    const val METHOD_STATUS = "status"
    const val METHOD_RENDER_NV21 = "renderNv21"
    const val METHOD_RENDER_JPEG = "renderJpeg"
    const val METHOD_HEARTBEAT = "heartbeat"
    /** Legacy (non-libxposed) hook loaders poll the framing state through this call. */
    const val METHOD_GET_STATE = "getState"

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
