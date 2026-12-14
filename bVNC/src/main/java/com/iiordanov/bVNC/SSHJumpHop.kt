package com.iiordanov.bVNC

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.util.Base64
import android.util.Log
import com.iiordanov.bVNC.dialogs.GetTextFragment
import com.iiordanov.pubkeygenerator.PubkeyUtils
import com.trilead.ssh2.KnownHosts
import com.trilead.ssh2.LocalPortForwarder
import com.undatech.opaque.Connection
import com.undatech.opaque.RemoteClientLibConstants
import com.undatech.remoteClientUi.R
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyPair
import java.util.concurrent.CountDownLatch

/**
 * First SSH hop (jump host). Public-key authentication only (ed25519 etc.).
 *
 * Settings live as JSON in Connection.sshJump:
 * {enabled, server, port, user, privKey, passphrase, keepPassphrase, hostKey}
 *
 * open() connects, verifies the host key (asking the user the first time), authenticates
 * with the key and forwards 127.0.0.1:<returned port> to targetHost:targetPort through this
 * hop. The final SSH connection is then made to that local port (same as ProxyJump).
 */
class SSHJumpHop(
    private val conn: Connection,
    private val context: Context,
    private val handler: Handler,
) : GetTextFragment.OnFragmentDismissedListener {
    private val cfg = JSONObject(conn.sshJump)
    private val server = cfg.optString("server")
    private val port = cfg.optInt("port", 22)
    private val user = cfg.optString("user")
    private val privKey = cfg.optString("privKey")
    private var passphrase = cfg.optString("passphrase")
    private var savedHostKey = cfg.optString("hostKey")

    private var connection: com.trilead.ssh2.Connection? = null
    private var forwarder: LocalPortForwarder? = null
    private var inputLatch = CountDownLatch(1)

    @Volatile
    private var userCancelled = false

    @Volatile
    private var hostKeyAccepted = false

    private fun save() {
        cfg.put("passphrase", if (cfg.optBoolean("keepPassphrase", true)) passphrase else "")
        cfg.put("hostKey", savedHostKey)
        conn.sshJump = cfg.toString()
        conn.save(context)
    }

    @Throws(Exception::class)
    fun open(targetHost: String, targetPort: Int): Int {
        if (server.isEmpty() || user.isEmpty() || privKey.isEmpty()) {
            throw Exception(context.getString(R.string.error_ssh_jump_incomplete))
        }
        val c = com.trilead.ssh2.Connection(server, port)
        connection = c
        c.setCompression(false)
        val info = try {
            c.connect(null, 6000, 24000)
        } catch (e: IOException) {
            throw Exception(context.getString(R.string.error_ssh_jump_unable_to_connect) + ": " + server, e)
        }
        val presentedKey = Base64.encodeToString(info.serverHostKey, Base64.DEFAULT)

        if (savedHostKey != presentedKey) {
            val changed = savedHostKey.isNotEmpty()
            val data = Bundle()
            data.putBoolean("keyChangeDetected", changed)
            data.putString("serverHostKey", presentedKey)
            data.putString(
                "hostKeySignature",
                KnownHosts.createHexFingerprint(info.serverHostKeyAlgorithm, info.serverHostKey)
            )
            data.putString("server", server)
            val msg = Message()
            msg.what = RemoteClientLibConstants.DIALOG_SSH_JUMP_CERT
            msg.obj = data
            inputLatch = CountDownLatch(1)
            handler.sendMessage(msg)
            awaitUser()
            if (userCancelled || !hostKeyAccepted) throw Exception(context.getString(R.string.error_ssh_jump_hostkey_rejected))
        }

        var kp: KeyPair? = PubkeyUtils.decryptAndRecoverKeyPair(privKey, passphrase)
        var attempts = 0
        while (kp == null) {
            if (++attempts > 3) throw Exception(context.getString(R.string.error_ssh_keypair_decryption_failure))
            inputLatch = CountDownLatch(1)
            handler.sendEmptyMessage(RemoteClientLibConstants.GET_SSH_JUMP_PASSPHRASE)
            awaitUser()
            if (userCancelled) throw Exception(context.getString(R.string.error_ssh_keypair_decryption_failure))
            kp = PubkeyUtils.decryptAndRecoverKeyPair(privKey, passphrase)
        }
        if (!c.authenticateWithPublicKey(user, kp)) {
            throw Exception(context.getString(R.string.error_ssh_jump_auth_fail))
        }

        var tries = 0
        while (tries < MAX_PORT_TRIES) {
            val local = LOCAL_PORT_START + tries
            try {
                forwarder = c.createLocalPortForwarder(InetSocketAddress("127.0.0.1", local), targetHost, targetPort)
                return local
            } catch (e: IOException) {
                tries++
            }
        }
        throw Exception(context.getString(R.string.error_ssh_port_forwarding_failure))
    }

    private fun awaitUser() {
        while (true) {
            try {
                inputLatch.await()
                return
            } catch (e: InterruptedException) {
                Log.w(TAG, "interrupted while waiting for user")
            }
        }
    }

    /** Called from the UI thread when the user accepts the host key dialog. */
    fun acceptHostKey(key: String) {
        savedHostKey = key
        hostKeyAccepted = true
        save()
        inputLatch.countDown()
    }

    fun rejectHostKey() {
        hostKeyAccepted = false
        inputLatch.countDown()
    }

    override fun onTextObtained(
        dialogId: String,
        obtainedStrings: Array<String>,
        dialogCancelled: Boolean,
        keep: Boolean
    ) {
        if (dialogCancelled) {
            userCancelled = true
            inputLatch.countDown()
            handler.sendEmptyMessage(RemoteClientLibConstants.DISCONNECT_NO_MESSAGE)
            return
        }
        passphrase = obtainedStrings[0]
        cfg.put("keepPassphrase", keep)
        save()
        inputLatch.countDown()
    }

    fun close() {
        try {
            forwarder?.close()
        } catch (e: Exception) {
        }
        connection?.close()
        connection = null
    }

    companion object {
        private const val TAG = "SSHJumpHop"
        private const val LOCAL_PORT_START = 23000
        private const val MAX_PORT_TRIES = 1000

        @JvmStatic
        fun isEnabled(conn: Connection): Boolean {
            val s = conn.sshJump
            if (s.isNullOrEmpty()) return false
            return try {
                JSONObject(s).optBoolean("enabled", false)
            } catch (e: Exception) {
                false
            }
        }
    }
}
