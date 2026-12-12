package com.habibitservice.myshare

import android.app.AlertDialog
import android.os.SystemClock
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlin.math.max

internal fun MainActivity.nearbyReceive() {
    val options = AdvertisingOptions.Builder()
        .setStrategy(Strategy.P2P_POINT_TO_POINT)
        .setConnectionType(ConnectionType.DISRUPTIVE)
        .build()

    client.startAdvertising("MS|$qrId|${deviceName()}", serviceId, connection, options)
        .addOnSuccessListener { show("প্রেরকের জন্য অপেক্ষা করছি...") }
        .addOnFailureListener { show("সমস্যা: ${it.message}") }
}

internal fun MainActivity.nearbyDiscover() {
    val options = DiscoveryOptions.Builder()
        .setStrategy(Strategy.P2P_POINT_TO_POINT)
        .build()

    client.startDiscovery(serviceId, discovery, options)
        .addOnSuccessListener { show("ফোন খোঁজা হচ্ছে...") }
        .addOnFailureListener { show("সমস্যা: ${it.message}") }
}

internal fun MainActivity.sendFailed(message: String) {
    sendingId = null
    show(message)
}

internal fun MainActivity.sendNextNearby() {
    val target = endpoint ?: return sendFailed("সংযোগ নেই")
    val item = nearbyQueue.firstOrNull()

    if (item == null) {
        sendingId = null
        updateTransfer(
            true,
            fmtFiles(nearbyTotal),
            nearbyTotalBytes,
            nearbyTotalBytes,
            nearbyLastSpeed,
            ""
        )
        show("সব ফাইল পাঠানো হয়েছে ✅ ($nearbyDone টি)")
        return
    }

    try {
        val pfd = contentResolver.openFileDescriptor(item.uri, "r")
            ?: return sendFailed("ফাইল খোলা যায়নি: ${item.name}")

        val payload = Payload.fromFile(pfd)
        sendingId = payload.id

        show("পাঠানো শুরু হচ্ছে... (${nearbyDone + 1}/$nearbyTotal)")

        val info = "${payload.id}|${item.name}"

        client.sendPayload(target, Payload.fromBytes(info.toByteArray()))
            .addOnFailureListener {
                sendFailed("নাম পাঠানো যায়নি: ${it.message}")
            }

        client.sendPayload(target, payload)
            .addOnFailureListener {
                sendFailed("ফাইল পাঠানো যায়নি: ${it.message}")
            }
    } catch (e: Exception) {
        sendFailed("ফাইল খোলা যায়নি: ${e.message}")
    }
}

internal fun MainActivity.createPayloadCallback(): PayloadCallback {
    val activity = this

    return object : PayloadCallback() {

        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val bytes = payload.asBytes() ?: return
                val text = String(bytes)

                if (text.startsWith("AUTH|")) {
                    activity.handleAuth(id, text.substring(5))
                    return
                }

                if (text == "AUTHOK") {
                    activity.handleAuthOk()
                    return
                }

                if (activity.awaitingProof) {
                    activity.client.disconnectFromEndpoint(id)
                    return
                }

                val parts = text.split("|", limit = 2)
                val fileId = parts[0].toLongOrNull() ?: return
                if (parts.size < 2) return

                activity.names[fileId] = parts[1]
                activity.saveIfReady(fileId)

            } else if (payload.type == Payload.Type.FILE) {

                if (activity.awaitingProof) {
                    activity.client.disconnectFromEndpoint(id)
                    return
                }

                activity.incoming[payload.id] = payload

                if (activity.screen != "transfer") {
                    activity.beginTransfer(false)
                }

                activity.show("ফাইল আসছে...")
            }
        }

        override fun onPayloadTransferUpdate(
            id: String,
            update: PayloadTransferUpdate
        ) {
            val fileId = update.payloadId
            val sending = fileId == activity.sendingId

            if (!sending && fileId !in activity.incoming) return

            val now = SystemClock.elapsedRealtime()
            val start = activity.startTimes.getOrPut(fileId) { now }
            val seconds = max((now - start) / 1000.0, 0.5)
            val moved = update.bytesTransferred
            val speed = moved / 1048576.0 / seconds

            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    if (sending) {
                        val current =
                            activity.nearbyQueue.firstOrNull()?.name ?: ""

                        activity.updateTransfer(
                            true,
                            activity.fmtFiles(activity.nearbyTotal),
                            activity.nearbyTotalBytes,
                            activity.nearbyDoneBytes + moved,
                            speed,
                            "(${activity.nearbyDone + 1}/${activity.nearbyTotal}) $current"
                        )
                    } else {
                        activity.updateTransfer(
                            false,
                            "1 ফাইল",
                            update.totalBytes,
                            moved,
                            speed,
                            activity.names[fileId] ?: ""
                        )
                    }
                }

                PayloadTransferUpdate.Status.SUCCESS -> {
                    activity.startTimes.remove(fileId)

                    if (sending) {
                        val finished =
                            activity.nearbyQueue.firstOrNull()

                        if (finished != null) {
                            activity.nearbyQueue.removeAt(0)
                            activity.items = activity.items - finished
                            activity.nearbyDoneBytes +=
                                maxOf(finished.size, 0L)

                            activity.addHistory(
                                finished.name,
                                finished.size,
                                true
                            )
                        }

                        activity.nearbyDone++
                        activity.nearbyLastSpeed = speed
                        activity.sendingId = null
                        activity.sendNextNearby()

                    } else {
                        activity.done += fileId
                        activity.saveIfReady(fileId)
                    }
                }

                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    activity.startTimes.remove(fileId)

                    if (sending) {
                        activity.sendFailed("পাঠানো ব্যর্থ")
                    } else {
                        activity.show("গ্রহণ ব্যর্থ")
                    }
                }
            }
        }
    }
}

internal fun MainActivity.createConnectionCallback():
    ConnectionLifecycleCallback {

    val activity = this

    return object : ConnectionLifecycleCallback() {

        override fun onConnectionInitiated(
            id: String,
            info: ConnectionInfo
        ) {
            val raw = info.endpointName

            if (activity.role != 2 && activity.pairSecret.isNotEmpty()) {
                // প্রেরক: QR স্ক্যান করা হয়েছে, নিজে গ্রহণ করে প্রমাণ পাঠাবে
                activity.proofToSend = makeProof(
                    activity.pairSecret,
                    info.authenticationDigits
                )
                activity.client.acceptConnection(id, activity.payloads)

            } else if (
                activity.role == 2 &&
                activity.qrSecret.isNotEmpty() &&
                raw.startsWith("MSQ|")
            ) {
                // প্রাপক: প্রমাণ না আসা পর্যন্ত কিছু নেবে না
                activity.expectedProof = makeProof(
                    activity.qrSecret,
                    info.authenticationDigits
                )
                activity.awaitingProof = true
                activity.client.acceptConnection(id, activity.payloads)

                activity.host.postDelayed({
                    if (activity.awaitingProof) {
                        activity.awaitingProof = false
                        activity.client.disconnectFromEndpoint(id)
                        activity.show("যাচাই হয়নি, সংযোগ বাতিল")
                    }
                }, 10000)

            } else {
                AlertDialog.Builder(activity)
                    .setTitle("${niceName(raw)} এর সাথে যুক্ত হবেন?")
                    .setMessage(
                        "দুই ফোনে কোড মিলিয়ে নিন: ${info.authenticationDigits}"
                    )
                    .setCancelable(false)
                    .setPositiveButton("হ্যাঁ") { _, _ ->
                        activity.client.acceptConnection(
                            id,
                            activity.payloads
                        )
                    }
                    .setNegativeButton("না") { _, _ ->
                        activity.client.rejectConnection(id)
                    }
                    .show()
            }
        }

        override fun onConnectionResult(
            id: String,
            result: ConnectionResolution
        ) {
            if (result.status.isSuccess) {
                activity.client.stopAdvertising()
                activity.client.stopDiscovery()
                activity.endpoint = id

                if (activity.role != 2 && activity.pairSecret.isNotEmpty()) {
                    activity.show("যাচাই করা হচ্ছে…")
                    activity.client.sendPayload(
                        id,
                        Payload.fromBytes(
                            ("AUTH|" + activity.proofToSend).toByteArray()
                        )
                    )
                } else if (activity.awaitingProof) {
                    activity.show("যাচাই করা হচ্ছে…")
                } else {
                    activity.onConnected()
                }
            } else {
                activity.awaitingProof = false
                activity.show("সংযোগ হয়নি, আবার চেষ্টা করুন")
            }
        }

        override fun onDisconnected(id: String) {
            activity.endpoint = null
            activity.sendingId = null
            activity.awaitingProof = false
            activity.show("সংযোগ বিচ্ছিন্ন")
        }
    }
}

internal fun MainActivity.createDiscoveryCallback():
    EndpointDiscoveryCallback {

    val activity = this

    return object : EndpointDiscoveryCallback() {

        override fun onEndpointFound(
            id: String,
            info: DiscoveredEndpointInfo
        ) {
            if (activity.pairId.isNotEmpty() &&
                idOf(info.endpointName) != activity.pairId
            ) {
                return
            }

            activity.client.stopDiscovery()

            val me = if (activity.pairSecret.isNotEmpty()) {
                "MSQ|${activity.pairId}|${activity.deviceName()}"
            } else {
                "MS|0|${activity.deviceName()}"
            }

            val options = ConnectionOptions.Builder()
                .setConnectionType(ConnectionType.DISRUPTIVE)
                .build()

            activity.client.requestConnection(
                me,
                id,
                activity.connection,
                options
            ).addOnFailureListener {
                activity.show("সমস্যা: ${it.message}")
            }
        }

        override fun onEndpointLost(id: String) {}
    }
}

internal fun MainActivity.saveIfReady(fileId: Long) {
    if (fileId !in done) return

    val name = names[fileId] ?: return
    val payload = incoming[fileId] ?: return
    val source = payload.asFile()?.asUri() ?: return
    val size = payload.asFile()?.size ?: 0L

    done -= fileId
    incoming.remove(fileId)
    names.remove(fileId)

    Thread {
        try {
            val saved = saveToMyShare(name) { out ->
                contentResolver.openInputStream(source)!!
                    .use { it.copyTo(out, 256 * 1024) }
            }

            addHistory(saved, size, false)
            updateTransfer(false, "1 ফাইল", size, size, 0.0, saved)
            show("সেভ হয়েছে ✅ $folderName/$saved")

        } catch (e: Exception) {
            show("সেভ করা যায়নি: ${e.message}")
        }
    }.start()
}
