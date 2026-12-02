package com.ucom.smartlink.car.net

import android.os.Build
import com.ucom.smartlink.car.BuildConfig
import com.ucom.smartlink.car.config.ServerMode
import com.ucom.smartlink.car.config.ServerProfile
import com.ucom.smartlink.car.log.OnDemandLogger
import com.ucom.smartlink.car.protocol.EzCar10Codec
import com.ucom.smartlink.car.protocol.EzCar10Crypto
import com.ucom.smartlink.car.service.LinkPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Persistent async/coroutine TCP client implementing `EzCar10\0` framing, AES-128-ECB,
 * 30s Keep-Alive, `70s` socket read timeout, and automatic exponential backoff.
 */
class EzCarTcpClient(
    private val scope: CoroutineScope,
    private val logger: OnDemandLogger,
    private val onStateChanged: (LinkPhase, String) -> Unit,
    private val onServerRequest: suspend (flags: Int, json: JSONObject) -> Unit
) {
    private val writeMutex = Mutex()
    private var sessionJob: Job? = null

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeOutput: OutputStream? = null

    @Volatile
    private var activeProfile: ServerProfile? = null

    @Volatile
    var isConnectedAndLoggedIn: Boolean = false
        private set

    fun start(profile: ServerProfile) {
        stop()
        activeProfile = profile
        sessionJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 2_000L
            while (isActive) {
                var sock: Socket? = null
                var keepAliveJob: Job? = null
                try {
                    val endpointDesc = if (profile.mode == ServerMode.COMPANY) {
                        profile.mode.displayName
                    } else {
                        "${profile.host}:${profile.port}"
                    }
                    onStateChanged(LinkPhase.CONNECTING, "$endpointDesc 접속 중")
                    logger.i(TAG, "TCP connecting to $endpointDesc (${profile.mode.displayName})")
                    sock = Socket().apply {
                        tcpNoDelay = true
                        keepAlive = true
                        soTimeout = SO_TIMEOUT_MS
                        connect(InetSocketAddress(profile.host, profile.port), CONNECT_TIMEOUT_MS)
                    }
                    activeSocket = sock
                    activeOutput = sock.getOutputStream()

                    onStateChanged(LinkPhase.AUTHENTICATING, "서버 로그인 인증 중")
                    val loginJson = EzCar10Codec.buildLogInJson(
                        userId = profile.userId,
                        password = profile.password,
                        osVersion = Build.VERSION.RELEASE ?: "14",
                        modelName = Build.MODEL ?: "Android",
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val loginFlags = EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES
                    sendRawFrame(EzCar10Crypto.packFrame(loginFlags, loginJson.toString(), encryptAes = true))

                    val input = BufferedInputStream(sock.getInputStream())
                    val firstPacket = readPacket(input)
                    val loginResp = firstPacket.jsonText?.let { JSONObject(it) }
                        ?: throw IllegalStateException("서버 로그인 응답이 비어 있습니다.")

                    val respOk = loginResp.optString("RESPONSE").equals("OK", ignoreCase = true) ||
                        loginResp.optInt("ERRORCODE", -1) == 0
                    if (!respOk) {
                        val err = loginResp.optString("REASON", "아이디 또는 비밀번호 오류")
                        logger.e(TAG, "Server login rejected: $err (${loginResp.optInt("ERRORCODE")})")
                        onStateChanged(LinkPhase.AUTH_ERROR, "인증 실패: $err")
                        break
                    }

                    isConnectedAndLoggedIn = true
                    backoffMs = 2_000L
                    onStateChanged(LinkPhase.CONNECTED, "${profile.mode.displayName} 연결됨")
                    logger.i(TAG, "Server login OK (${profile.userId})")

                    keepAliveJob = launch(Dispatchers.IO) {
                        while (isActive && isConnectedAndLoggedIn) {
                            delay(KEEP_ALIVE_INTERVAL_MS)
                            runCatching {
                                sendRawFrame(EzCar10Crypto.buildKeepAlive())
                                logger.d(TAG, "KeepAlive TX")
                            }.onFailure {
                                closeSocketQuietly(sock)
                            }
                        }
                    }

                    while (isActive) {
                        val packet = readPacket(input)
                        if (packet.isKeepAlive) {
                            logger.d(TAG, "KeepAlive RX")
                            continue
                        }
                        val jsonText = packet.jsonText ?: continue
                        val json = JSONObject(jsonText)
                        val cmd = json.optString("CMD", "")
                        logger.d(TAG, "RX CMD=$cmd flags=0x%08X".format(packet.flags))
                        if (cmd.equals("NotiEvent", ignoreCase = true)) {
                            continue
                        }
                        if (cmd.equals("ForceLogOut", ignoreCase = true)) {
                            logger.w(TAG, "ForceLogOut received from server")
                            isConnectedAndLoggedIn = false
                            onStateChanged(LinkPhase.AUTH_ERROR, "다른 기기에서 차량앱 로그인됨")
                            return@launch
                        }
                        onServerRequest(packet.flags, json)
                    }
                } catch (_: CancellationException) {
                    break
                } catch (e: Exception) {
                    isConnectedAndLoggedIn = false
                    logger.w(TAG, "TCP session error: ${e.message}")
                    onStateChanged(LinkPhase.RECONNECTING, "재연결 대기 (${backoffMs / 1000}초)")
                } finally {
                    isConnectedAndLoggedIn = false
                    keepAliveJob?.cancel()
                    closeSocketQuietly(sock)
                    activeSocket = null
                    activeOutput = null
                }

                if (!isActive) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    fun triggerImmediateReconnect() {
        val sock = activeSocket
        if (sock != null && !isConnectedAndLoggedIn) {
            closeSocketQuietly(sock)
        }
    }

    fun stop(sendLogout: Boolean = false) {
        val profile = activeProfile
        val out = activeOutput
        val sock = activeSocket
        val wasLoggedIn = isConnectedAndLoggedIn
        isConnectedAndLoggedIn = false
        sessionJob?.cancel()
        sessionJob = null
        activeSocket = null
        activeOutput = null

        if (sendLogout && wasLoggedIn && profile != null && out != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val json = EzCar10Codec.buildLogOutJson(profile.userId)
                    val frame = EzCar10Crypto.packFrame(
                        EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES,
                        json.toString(),
                        encryptAes = true
                    )
                    out.write(frame)
                    out.flush()
                }
                closeSocketQuietly(sock)
            }
        } else {
            closeSocketQuietly(sock)
        }
        onStateChanged(LinkPhase.IDLE, "연결 중지")
    }

    suspend fun sendJson(flags: Int, json: JSONObject): Boolean {
        val bytes = EzCar10Crypto.packFrame(flags, json.toString(), encryptAes = true)
        return sendRawFrame(bytes)
    }

    private suspend fun sendRawFrame(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val out = activeOutput ?: return@withLock false
            runCatching {
                out.write(bytes)
                out.flush()
                true
            }.getOrElse { e ->
                logger.w(TAG, "TCP write failed: ${e.message}")
                closeSocketQuietly(activeSocket)
                false
            }
        }
    }

    private fun readPacket(input: BufferedInputStream): EzCar10Crypto.DecodedPacket {
        val header = readFully(input, EzCar10Crypto.HEADER_SIZE)
        for (i in 0 until 8) {
            if (header[i] != EzCar10Crypto.MAGIC[i]) {
                throw IllegalStateException("Invalid EzCar10 magic header")
            }
        }
        val buf = ByteBuffer.wrap(header, 8, 8).order(ByteOrder.BIG_ENDIAN)
        val flags = buf.int
        val payloadLen = buf.int
        if (payloadLen < 2 || payloadLen > 4 * 1024 * 1024) {
            throw IllegalStateException("Invalid payload length: $payloadLen")
        }
        val payload = readFully(input, payloadLen)
        return EzCar10Crypto.unpackPayload(flags, payload)
    }

    private fun readFully(input: BufferedInputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(out, read, len - read)
            if (n < 0) throw EOFException("Socket closed by peer")
            read += n
        }
        return out
    }

    private fun closeSocketQuietly(sock: Socket?) {
        runCatching { sock?.close() }
    }

    companion object {
        private const val TAG = "TCP"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val SO_TIMEOUT_MS = 70_000
        private const val KEEP_ALIVE_INTERVAL_MS = 30_000L
        private const val MAX_BACKOFF_MS = 30_000L

        suspend fun verifyCredentials(profile: ServerProfile): Result<String> =
            withContext(Dispatchers.IO) {
                var sock: Socket? = null
                try {
                    sock = Socket().apply {
                        tcpNoDelay = true
                        soTimeout = 7_000
                        connect(InetSocketAddress(profile.host, profile.port), 5_000)
                    }
                    val loginJson = EzCar10Codec.buildLogInJson(
                        userId = profile.userId,
                        password = profile.password,
                        osVersion = Build.VERSION.RELEASE ?: "14",
                        modelName = Build.MODEL ?: "Android",
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val loginFrame = EzCar10Crypto.packFrame(
                        EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES,
                        loginJson.toString(),
                        encryptAes = true
                    )
                    val out = sock.getOutputStream()
                    out.write(loginFrame)
                    out.flush()

                    val input = BufferedInputStream(sock.getInputStream())
                    val header = ByteArray(EzCar10Crypto.HEADER_SIZE)
                    var read = 0
                    while (read < header.size) {
                        val n = input.read(header, read, header.size - read)
                        if (n < 0) throw EOFException("서버 응답 없음")
                        read += n
                    }
                    val buf = ByteBuffer.wrap(header, 8, 8).order(ByteOrder.BIG_ENDIAN)
                    val flags = buf.int
                    val payloadLen = buf.int
                    val payload = ByteArray(payloadLen)
                    var pRead = 0
                    while (pRead < payloadLen) {
                        val n = input.read(payload, pRead, payloadLen - pRead)
                        if (n < 0) throw EOFException("서버 페이로드 끊김")
                        pRead += n
                    }
                    val packet = EzCar10Crypto.unpackPayload(flags, payload)
                    val json = JSONObject(packet.jsonText ?: "{}")
                    val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true) ||
                        json.optInt("ERRORCODE", -1) == 0
                    if (ok) {
                        // Send LogOut cleanly so persistent bridge session takes over without conflict
                        val logoutFrame = EzCar10Crypto.packFrame(
                            EzCar10Crypto.FLAG_SERVER_OR_AUTH or EzCar10Crypto.FLAG_JSON or EzCar10Crypto.FLAG_AES,
                            EzCar10Codec.buildLogOutJson(profile.userId).toString(),
                            encryptAes = true
                        )
                        out.write(logoutFrame)
                        out.flush()
                        Result.success("${profile.mode.displayName} 로그인 확인 완료")
                    } else {
                        val reason = json.optString("REASON", "아이디 또는 비밀번호가 일치하지 않습니다.")
                        Result.failure(IllegalStateException(reason))
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    runCatching { sock?.close() }
                }
            }
    }
}
