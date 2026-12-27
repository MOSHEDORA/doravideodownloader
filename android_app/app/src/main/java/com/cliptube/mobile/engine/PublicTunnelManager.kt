package com.cliptube.mobile.engine

import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.data.TunnelState
import com.cliptube.mobile.state.HostState
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Java outbound reverse SSH tunnel exposing the phone's local HTTP dashboard
 * over a public HTTPS URL that works from ANY network (4G/5G/Wi-Fi, behind NAT/CGNAT)
 * with zero router setup or port forwarding.
 *
 * Uses Pinggy over port 443 (primary — firewall/5G-friendly) and localhost.run (fallback).
 */
class PublicTunnelManager(private val localPortProvider: () -> Int) {
    private val running = AtomicBoolean(false)
    @Volatile private var workerThread: Thread? = null
    @Volatile private var activeSession: Session? = null
    @Volatile private var activeChannel: ChannelShell? = null

    private data class Provider(
        val name: String,
        val host: String,
        val port: Int,
        val user: String,
        val remotePort: Int,
        val preferredAuth: String,
        val ignoreShellTimeout: Boolean
    )

    private val providers = listOf(
        Provider(
            name = "pinggy.io",
            host = "a.pinggy.io",
            port = 443,
            user = "free",
            remotePort = 0,
            preferredAuth = "password,keyboard-interactive,none",
            ignoreShellTimeout = false
        ),
        Provider(
            name = "localhost.run",
            host = "localhost.run",
            port = 22,
            user = "nokey",
            remotePort = 80,
            preferredAuth = "none,password,keyboard-interactive,publickey",
            ignoreShellTimeout = true
        )
    )

    fun start() {
        if (!running.compareAndSet(false, true)) return
        HostState.updateSnapshot {
            it.copy(
                tunnelState = TunnelState.CONNECTING,
                publicUrl = null,
                tunnelProvider = null,
                tunnelError = null
            )
        }
        workerThread = Thread({ runLoop() }, "D-DownloaderPublicTunnel").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        closeActive()
        workerThread?.interrupt()
        workerThread = null
        HostState.updateSnapshot {
            it.copy(
                tunnelState = TunnelState.STOPPED,
                publicUrl = null,
                tunnelProvider = null,
                tunnelError = null
            )
        }
        HostState.log("Tunnel", "Internet tunnel stopped.")
    }

    private fun closeActive() {
        runCatching { activeChannel?.disconnect() }
        activeChannel = null
        runCatching { activeSession?.disconnect() }
        activeSession = null
    }

    private fun runLoop() {
        var providerIdx = 0
        var backoffMs = 3000L

        while (running.get() && !Thread.currentThread().isInterrupted) {
            val provider = providers[providerIdx % providers.size]
            val localPort = localPortProvider()
            var connectedUrl = false

            try {
                HostState.updateSnapshot {
                    it.copy(
                        tunnelState = TunnelState.CONNECTING,
                        tunnelProvider = provider.name,
                        tunnelError = null
                    )
                }
                HostState.log("Tunnel", "Opening HTTPS tunnel via ${provider.name}…")

                val jsch = JSch()
                val session = jsch.getSession(provider.user, provider.host, provider.port)
                // Anonymous tunnel services accept an empty password/passphrase prompt
                session.userInfo = object : UserInfo {
                    override fun getPassphrase(): String = ""
                    override fun getPassword(): String = ""
                    override fun promptPassword(message: String?): Boolean = true
                    override fun promptPassphrase(message: String?): Boolean = true
                    override fun promptYesNo(message: String?): Boolean = true
                    override fun showMessage(message: String?) {}
                }
                val config = Properties().apply {
                    put("StrictHostKeyChecking", "no")
                    put("PreferredAuthentications", provider.preferredAuth)
                }
                session.setConfig(config)
                session.setServerAliveInterval(25_000)
                session.setServerAliveCountMax(3)
                session.connect(15_000)
                activeSession = session

                session.setPortForwardingR(provider.remotePort, "127.0.0.1", localPort)

                val channel = session.openChannel("shell") as ChannelShell
                channel.setPty(false)
                val inputStream = channel.inputStream
                try {
                    channel.connect(if (provider.ignoreShellTimeout) 5_000 else 15_000)
                } catch (e: JSchException) {
                    // localhost.run streams the live URL without sending a reply to RequestShell
                    val isTimeout = e.message?.contains("timeout", ignoreCase = true) == true
                    if (!(provider.ignoreShellTimeout && isTimeout)) throw e
                }
                activeChannel = channel

                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                    while (running.get() && session.isConnected && !channel.isClosed) {
                        val rawLine = reader.readLine() ?: break
                        val clean = ANSI_REGEX.replace(rawLine, "").trim()
                        if (clean.isEmpty()) continue
                        val urlMatch = PUBLIC_URL_REGEX.find(clean)?.value
                        if (urlMatch != null) {
                            val normalized = urlMatch.trimEnd('/', '.', ',', ';')
                            if (!connectedUrl || (provider.name == "pinggy.io" && normalized.contains("pinggy-free.link"))) {
                                connectedUrl = true
                                backoffMs = 3000L
                                HostState.updateSnapshot {
                                    it.copy(
                                        tunnelState = TunnelState.ONLINE,
                                        publicUrl = normalized,
                                        tunnelProvider = provider.name,
                                        tunnelError = null
                                    )
                                }
                                HostState.log("Tunnel", "Internet URL live: $normalized", LogLevel.OK)
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Throwable) {
                val msg = e.message?.take(120) ?: e.javaClass.simpleName
                HostState.updateSnapshot {
                    it.copy(
                        tunnelState = TunnelState.ERROR,
                        publicUrl = null,
                        tunnelError = "${provider.name}: $msg"
                    )
                }
                HostState.log("Tunnel", "${provider.name} failed: $msg", LogLevel.WARN)
            } finally {
                closeActive()
            }

            if (!running.get()) break

            if (!connectedUrl) {
                providerIdx = (providerIdx + 1) % providers.size
            }
            HostState.updateSnapshot {
                it.copy(
                    tunnelState = TunnelState.CONNECTING,
                    publicUrl = null
                )
            }
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
                break
            }
            backoffMs = (backoffMs * 2).coerceAtMost(20_000L)
        }
    }

    companion object {
        private val ANSI_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
        private val PUBLIC_URL_REGEX = Regex(
            """https://[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*\.(?:lhr\.life|localhost\.run|pinggy\.link|pinggy\.net|pinggy-free\.link)""",
            RegexOption.IGNORE_CASE
        )
    }
}
