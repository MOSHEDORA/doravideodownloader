package com.cliptube.mobile.engine

import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.data.TunnelState
import com.cliptube.mobile.state.HostState
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Java outbound reverse SSH tunnel exposing the phone's local HTTP dashboard
 * over a public HTTPS URL that works from ANY network (4G/5G/Wi-Fi, behind NAT/CGNAT)
 * with zero router setup or port forwarding.
 *
 * Uses localhost.run (primary) and Pinggy over port 443 (fallback).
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
        val password: String,
        val pty: Boolean
    )

    private val providers = listOf(
        Provider(
            name = "localhost.run",
            host = "localhost.run",
            port = 22,
            user = "nokey",
            remotePort = 80,
            password = "",
            pty = false
        ),
        Provider(
            name = "pinggy.io",
            host = "a.pinggy.io",
            port = 443,
            user = "free",
            remotePort = 0,
            password = "",
            pty = true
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
        workerThread = Thread({ runLoop() }, "ClipTubePublicTunnel").apply {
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
                HostState.log("Tunnel", "Opening internet HTTPS tunnel via ${provider.name}…")

                val jsch = JSch()
                val session = jsch.getSession(provider.user, provider.host, provider.port)
                if (provider.password.isNotEmpty()) {
                    session.setPassword(provider.password)
                }
                val config = Properties().apply {
                    put("StrictHostKeyChecking", "no")
                    put("PreferredAuthentications", "none,keyboard-interactive,password,publickey")
                }
                session.setConfig(config)
                session.setServerAliveInterval(25_000)
                session.setServerAliveCountMax(3)
                session.connect(20_000)
                activeSession = session

                // Forward remote HTTPS tunnel traffic to this phone's loopback dashboard server
                session.setPortForwardingR(provider.remotePort, "127.0.0.1", localPort)

                val channel = session.openChannel("shell") as ChannelShell
                channel.setPty(provider.pty)
                val inputStream = channel.inputStream
                channel.connect(15_000)
                activeChannel = channel

                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                    while (running.get() && session.isConnected && !channel.isClosed) {
                        val rawLine = reader.readLine() ?: break
                        val clean = ANSI_REGEX.replace(rawLine, "").trim()
                        if (clean.isEmpty()) continue
                        val urlMatch = PUBLIC_URL_REGEX.find(clean)?.value
                        if (urlMatch != null) {
                            val normalized = urlMatch.trimEnd('/', '.', ',', ';')
                            if (!connectedUrl || HostState.snapshot.value.publicUrl != normalized) {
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
                                HostState.log("Tunnel", "Public Internet URL live: $normalized", LogLevel.OK)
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
