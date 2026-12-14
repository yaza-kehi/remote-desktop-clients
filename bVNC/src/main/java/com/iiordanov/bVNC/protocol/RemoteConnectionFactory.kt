package com.iiordanov.bVNC.protocol

import android.content.Context
import com.undatech.opaque.Connection
import com.undatech.opaque.Viewable

/** This fork only supports RDP. */
class RemoteConnectionFactory(
    val context: Context,
    val connection: Connection?,
    val viewable: Viewable,
    private val hideKeyboardAndExtraKeys: Runnable,
) {
    fun build(): RemoteConnection =
        RemoteRdpConnection(context, connection, viewable, hideKeyboardAndExtraKeys)
}
