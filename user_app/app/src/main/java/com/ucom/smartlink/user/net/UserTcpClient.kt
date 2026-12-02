package com.ucom.smartlink.user.net

import android.os.Build
import com.ucom.smartlink.user.BuildConfig
import com.ucom.smartlink.user.config.ServerProfile
import com.ucom.smartlink.user.protocol.EzCar10Wire
import com.ucom.smartlink.user.protocol.UserProtocolCodec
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

enum class TcpStage {
    DISCONNECTED,
    CONNECTING,
    AUTHENTICATING,
    CONNECTED,
    RECONNECTING,
    AUTH_ERROR
}

/**
 * Persistent plaintext-JSON TCP client compatible with EzCar10 User connections (`DTYPE="U"`).
 */
class UserTcpClient(
    private val scope: CoroutineScope,
    private val onStageChanged: (TcpStage, String) -> Unit,
    private val onPacketReceived: suspend (JSONObject) -> Unit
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
        stop(sendLogout = false)
        activeProfile = profile
        sessionJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 2_000L
            while (isActive) {
                var sock: Socket? = null
                var keepAliveJob: Job? = null
                try {
                    onStageChanged(TcpStage.CONNECTING, "${profile.mode.displayName} 접속 중...")
                    sock = Socket().apply {
                        tcpNoDelay = true
                        keepAlive = true
                        soTimeout = SO_TIMEOUT_MS
                        connect(InetSocketAddress(profile.host, profile.port), CONNECT_TIMEOUT_MS)
                    }
                    activeSocket = sock
                    activeOutput = sock.getOutputStream()

                    onStageChanged(TcpStage.AUTHENTICATING, "서버 로그인 인증 중...")
                    val loginJson = UserProtocolCodec.buildLogInJson(
                        userId = profile.userId,
                        password = profile.password,
                        osVersion = Build.VERSION.RELEASE ?: "14",
                        modelName = Build.MODEL ?: "Android",
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val loginFlags = EzCar10Wire.FLAG_SERVER_OR_AUTH or EzCar10Wire.FLAG_JSON
                    sendRawFrame(EzCar10Wire.packFrame(loginFlags, loginJson.toString(), encryptAes = false))

                    val input = BufferedInputStream(sock.getInputStream())
                    val firstPacket = readPacket(input)
                    val loginResp = firstPacket.jsonText?.let { JSONObject(it) }
                        ?: throw IllegalStateException("서버 로그인 응답이 비어 있습니다.")
                    val respOk = loginResp.optString("RESPONSE").equals("OK", ignoreCase = true) ||
                        loginResp.optInt("ERRORCODE", -1) == 0
                    if (!respOk) {
                        val reason = loginResp.optString("REASON", "아이디 또는 비밀번호 오류")
                        onStageChanged(TcpStage.AUTH_ERROR, "인증 실패: $reason")
                        break
                    }

                    isConnectedAndLoggedIn = true
                    backoffMs = 2_000L
                    onStageChanged(TcpStage.CONNECTED, "${profile.mode.displayName} 연결됨")

                    keepAliveJob = launch(Dispatchers.IO) {
                        while (isActive && isConnectedAndLoggedIn) {
                            delay(KEEP_ALIVE_INTERVAL_MS)
                            runCatching {
                                sendRawFrame(EzCar10Wire.buildKeepAlive())
                            }.onFailure {
                                closeSocketQuietly(sock)
                            }
                        }
                    }

                    while (isActive) {
                        val packet = readPacket(input)
                        if (packet.isKeepAlive) continue
                        val jsonText = packet.jsonText ?: continue
                        onPacketReceived(JSONObject(jsonText))
                    }
                } catch (_: CancellationException) {
                    break
                } catch (e: Exception) {
                    isConnectedAndLoggedIn = false
                    onStageChanged(TcpStage.RECONNECTING, "서버 재연결 대기 (${backoffMs / 1000}초)")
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
                    val frame = EzCar10Wire.packFrame(
                        EzCar10Wire.FLAG_SERVER_OR_AUTH or EzCar10Wire.FLAG_JSON,
                        UserProtocolCodec.buildLogOutJson(profile.userId).toString(),
                        encryptAes = false
                    )
                    out.write(frame)
                    out.flush()
                }
                closeSocketQuietly(sock)
            }
        } else {
            closeSocketQuietly(sock)
        }
        onStageChanged(TcpStage.DISCONNECTED, "연결 안 됨")
    }

    suspend fun sendCommandJson(json: JSONObject): Boolean {
        val flags = EzCar10Wire.FLAG_REQ or EzCar10Wire.FLAG_JSON
        val bytes = EzCar10Wire.packFrame(flags, json.toString(), encryptAes = false)
        return sendRawFrame(bytes)
    }

    private suspend fun sendRawFrame(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val out = activeOutput ?: return@withLock false
            runCatching {
                out.write(bytes)
                out.flush()
                true
            }.getOrElse {
                closeSocketQuietly(activeSocket)
                false
            }
        }
    }

    private fun readPacket(input: BufferedInputStream): EzCar10Wire.DecodedPacket {
        val header = readFully(input, EzCar10Wire.HEADER_SIZE)
        for (i in 0 until 8) {
            if (header[i] != EzCar10Wire.MAGIC[i]) {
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
        return EzCar10Wire.unpackPayload(flags, payload)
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
                    val loginJson = UserProtocolCodec.buildLogInJson(
                        userId = profile.userId,
                        password = profile.password,
                        osVersion = Build.VERSION.RELEASE ?: "14",
                        modelName = Build.MODEL ?: "Android",
                        appVersion = BuildConfig.VERSION_NAME
                    )
                    val loginFrame = EzCar10Wire.packFrame(
                        EzCar10Wire.FLAG_SERVER_OR_AUTH or EzCar10Wire.FLAG_JSON,
                        loginJson.toString(),
                        encryptAes = false
                    )
                    val out = sock.getOutputStream()
                    out.write(loginFrame)
                    out.flush()

                    val input = BufferedInputStream(sock.getInputStream())
                    val header = ByteArray(EzCar10Wire.HEADER_SIZE)
                    var hRead = 0
                    while (hRead < header.size) {
                        val n = input.read(header, hRead, header.size - hRead)
                        if (n < 0) throw EOFException("서버 응답 없음")
                        hRead += n
                    }
                    val buf = ByteBuffer.wrap(header, 8, 8).order(ByteOrder.BIG_ENDIAN)
                    val flags = buf.int
                    val payloadLen = buf.int
                    val payload = ByteArray(payloadLen)
                    var pRead = 0
                    while (pRead < payloadLen) {
                        val n = input.read(payload, pRead, payloadLen - pRead)
                        if (n < 0) throw EOFException("서버 응답 끊김")
                        pRead += n
                    }
                    val packet = EzCar10Wire.unpackPayload(flags, payload)
                    val json = JSONObject(packet.jsonText ?: "{}")
                    val ok = json.optString("RESPONSE").equals("OK", ignoreCase = true) ||
                        json.optInt("ERRORCODE", -1) == 0
                    if (ok) {
                        val logoutFrame = EzCar10Wire.packFrame(
                            EzCar10Wire.FLAG_SERVER_OR_AUTH or EzCar10Wire.FLAG_JSON,
                            UserProtocolCodec.buildLogOutJson(profile.userId).toString(),
                            encryptAes = false
                        )
                        out.write(logoutFrame)
                        out.flush()
                        Result.success("${profile.mode.displayName} 로그인 확인 완료")
                    } else {
                        val reason = json.optString("REASON", "아이디 또는 비밀번호 오류")
                        Result.failure(IllegalStateException(reason))
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    runCatching { sock?.close() }
                }
            }

        suspend fun sendAccountRequest(
            host: String,
            port: Int,
            requestJson: JSONObject
        ): Result<JSONObject> = withContext(Dispatchers.IO) {
            var sock: Socket? = null
            try {
                sock = Socket().apply {
                    tcpNoDelay = true
                    soTimeout = 7_000
                    connect(InetSocketAddress(host.trim(), port), 5_000)
                }
                val frame = EzCar10Wire.packFrame(
                    EzCar10Wire.FLAG_SERVER_OR_AUTH or EzCar10Wire.FLAG_JSON,
                    requestJson.toString(),
                    encryptAes = false
                )
                val out = sock.getOutputStream()
                out.write(frame)
                out.flush()

                val input = BufferedInputStream(sock.getInputStream())
                val header = ByteArray(EzCar10Wire.HEADER_SIZE)
                var hRead = 0
                while (hRead < header.size) {
                    val n = input.read(header, hRead, header.size - hRead)
                    if (n < 0) throw EOFException("서버 응답 없음")
                    hRead += n
                }
                val buf = ByteBuffer.wrap(header, 8, 8).order(ByteOrder.BIG_ENDIAN)
                val flags = buf.int
                val payloadLen = buf.int
                if (payloadLen < 2 || payloadLen > 4 * 1024 * 1024) {
                    throw IllegalStateException("잘못된 응답 길이: $payloadLen")
                }
                val payload = ByteArray(payloadLen)
                var pRead = 0
                while (pRead < payloadLen) {
                    val n = input.read(payload, pRead, payloadLen - pRead)
                    if (n < 0) throw EOFException("서버 응답 끊김")
                    pRead += n
                }
                val packet = EzCar10Wire.unpackPayload(flags, payload)
                val respJson = JSONObject(packet.jsonText ?: "{}")
                Result.success(respJson)
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                runCatching { sock?.close() }
            }
        }
    }
}
