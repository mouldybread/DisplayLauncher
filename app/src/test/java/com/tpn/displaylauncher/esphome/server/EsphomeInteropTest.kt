package com.tpn.displaylauncher.esphome.server

import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.entities.FakeBackend
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real aioesphomeapi client (scripts/ci/esphome_client.py) against the server. It needs
 * Python with aioesphomeapi installed, so it runs only when ESPHOME_INTEROP=1; the esphome-interop
 * job of the PR workflow sets that after installing the pinned client. ESPHOME_PYTHON names the
 * interpreter (default python3).
 *
 * A skipped test counts as passed, so a green Gradle run does not show that the real client ran.
 * The esphome-interop job therefore also runs scripts/ci/check-interop-results.py, which fails
 * unless exactly the expected number of tests ran and none was skipped. Keep that number in
 * .github/workflows/pr.yml in step with the tests here (2). The build job runs these tests too,
 * without ESPHOME_INTEROP, and they skip there.
 *
 * Both tests run the server in the release configuration: plaintext is not allowed and the Noise
 * key is set. The script gets the key in the environment, not on the command line.
 *
 * The client script expects the apps Alpha and Beta, and the Remote install setting on (see
 * esphome_client.py). It connects with the key, launches Beta with the select, launches
 * com.example.alpha with the service, and calls the service with an empty name. The fake backend
 * must record the first two, in that order, and nothing else.
 *
 * CP5: when the script prints READY, this test adds the app Gamma. The server must notice (the
 * test checks every half second, the real server every five), ask the subscribed client to
 * reconnect, and the script then checks that the select lists Gamma too.
 *
 * CP6: the script ends by connecting with a key that is wrong in one byte, and checks that the
 * client reports a wrong key. The second test connects in plaintext and must be refused.
 */
class EsphomeInteropTest {
    private val identity = DeviceIdentity(name = "dl-interop", macAddress = "02:00:00:00:00:01")
    private val key = ByteArray(32) { (it * 5 + 3).toByte() }

    private fun assumeInterop() {
        assumeTrue(
            "Set ESPHOME_INTEROP=1 with aioesphomeapi installed to run this",
            System.getenv("ESPHOME_INTEROP") == "1"
        )
    }

    @Test
    fun `the aioesphomeapi client uses the encrypted connection, follows a change of the app list, and a wrong key is refused`() {
        assumeInterop()
        val alpha = AppInfo("Alpha", "com.example.alpha")
        val beta = AppInfo("Beta", "com.example.beta")
        val backend = FakeBackend(initialApps = listOf(alpha, beta), initialRemoteInstall = true)
        val limits = EsphomeServer.Limits(appCheckMs = 500, allowPlaintext = false)
        val server = EsphomeServer.start(identity, 0, limits, backend, NoiseKeySource { key.copyOf() })
        try {
            runClient(server) {
                backend.appList = listOf(alpha, beta, AppInfo("Gamma", "com.example.gamma"))
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (backend.launched.size < 2 && System.nanoTime() < deadline) Thread.sleep(50)
            // The client has finished, so the empty call has been read; give the server a moment to
            // handle it before checking that it launched nothing.
            Thread.sleep(300)
            assertEquals(listOf("com.example.beta", "com.example.alpha"), backend.launched.toList())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `the aioesphomeapi client cannot connect in plaintext to a release configuration`() {
        assumeInterop()
        val server = EsphomeServer.start(
            identity,
            0,
            EsphomeServer.Limits(allowPlaintext = false),
            noiseKey = NoiseKeySource { key.copyOf() }
        )
        try {
            runClient(server, "plaintext-refused")
        } finally {
            server.stop()
        }
    }

    /** Starts the script. [onReady] runs when the script prints READY, on the thread that reads its output. */
    private fun runClient(server: EsphomeServer, mode: String? = null, onReady: () -> Unit = {}) {
        val python = System.getenv("ESPHOME_PYTHON") ?: "python3"
        val command = listOf(
            python,
            findScript().path,
            server.port.toString(),
            identity.name,
            identity.macAddress
        ) + listOfNotNull(mode)
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        builder.environment()["ESPHOME_NOISE_KEY"] = NoiseKey.encode(key)
        val process = builder.start()

        val output = StringBuffer()
        val reader = Thread {
            process.inputStream.bufferedReader().forEachLine { line ->
                output.append(line).append('\n')
                if (line == "READY") onReady()
            }
        }.apply {
            isDaemon = true
            start()
        }

        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("The client did not finish in 90 seconds:\n$output")
        }
        reader.join(5_000)
        assertEquals("The client failed:\n$output", 0, process.exitValue())
    }

    private fun findScript(): File {
        val relative = "scripts/ci/esphome_client.py"
        val candidates = listOf(File(relative), File("../$relative"), File("../../$relative"))
        return candidates.firstOrNull { it.isFile } ?: throw AssertionError("$relative was not found")
    }
}
