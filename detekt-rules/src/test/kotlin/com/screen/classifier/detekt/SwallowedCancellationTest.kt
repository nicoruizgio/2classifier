package com.screen.classifier.detekt

import dev.detekt.api.Config
import dev.detekt.test.junit.KotlinCoreEnvironmentTest
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@KotlinCoreEnvironmentTest
class SwallowedCancellationTest(private val env: KotlinEnvironmentContainer) {

    /** Lines of the snippet (1-based, imports excluded) where the rule reports. */
    private fun reportedLines(snippet: String): List<Int> =
        SwallowedCancellation(Config.empty)
            .lintWithContext(env, IMPORTS + snippet.trimIndent())
            .map { it.entity.location.source.line - IMPORTS.lines().size + 1 }
            .sorted()

    private fun assertReportedAt(vararg lines: Int, snippet: String) =
        assertEquals(lines.toList(), reportedLines(snippet))

    private fun assertAllowed(snippet: String) =
        assertEquals(emptyList<Int>(), reportedLines(snippet))

    @Test
    fun `reports a broad catch around a suspending call`() = assertReportedAt(
        4,
        snippet = """
        suspend fun load() {
            try {
                delay(1)
            } catch (t: Throwable) {
                println(t)
            }
        }
        """,
    )

    @Test
    fun `reports every supertype of CancellationException and the type itself`() {
        listOf("Exception", "RuntimeException", "IllegalStateException", "CancellationException").forEach { type ->
            assertReportedAt(
                2,
                snippet = """
                suspend fun load() {
                    try { delay(1) } catch (e: $type) { println(e) }
                }
                """,
            )
        }
    }

    @Test
    fun `allows a catch that cannot receive CancellationException`() = assertAllowed(
        """
        suspend fun load() {
            try { delay(1) } catch (e: java.io.IOException) { println(e) }
        }
        """,
    )

    @Test
    fun `allows cancellation that is cleaned up and rethrown before a broad catch`() = assertAllowed(
        """
        suspend fun load(cleanUp: suspend () -> Unit) {
            try {
                delay(1)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { cleanUp() }
                throw cancelled
            } catch (t: Throwable) {
                println(t)
            }
        }
        """,
    )

    @Test
    fun `allows a broad catch that cleans up and rethrows`() = assertAllowed(
        """
        suspend fun load() {
            try {
                delay(1)
            } catch (t: Throwable) {
                println("clean up")
                throw t
            }
        }
        """,
    )

    @Test
    fun `allows a broad catch that rethrows only cancellation`() = assertAllowed(
        """
        suspend fun braces() {
            try { delay(1) } catch (t: Throwable) {
                if (t is CancellationException) { println("clean up"); throw t }
                println(t)
            }
        }
        suspend fun noBraces() {
            try { delay(1) } catch (t: Throwable) {
                if (t is CancellationException) throw t
                println(t)
            }
        }
        """,
    )

    @Test
    fun `reports a rethrow that does not always happen`() = assertReportedAt(
        3, 9, 14, 19,
        snippet = """
        suspend fun conditional(verbose: Boolean) {
            try { delay(1) }
            catch (t: Throwable) {
                if (verbose) throw t
            }
        }
        suspend fun returnsFirst(verbose: Boolean) {
            try { delay(1) }
            catch (t: Throwable) {
                if (verbose) return
                throw t
            }
            try { delay(1) }
            catch (t: Throwable) {
                if (t !is CancellationException) throw t
                println(t)
            }
            try { delay(1) }
            catch (t: Throwable) {
                launchLater { throw t }
            }
        }
        fun launchLater(block: () -> Unit) = println(block)
        """,
    )

    @Test
    fun `tells a return that leaves the catch from one inside the clean-up`() = assertReportedAt(
        11,
        snippet = """
        suspend fun load(files: List<java.io.File>, skip: Boolean) {
            try { delay(1) } catch (t: Throwable) {
                files.forEach {
                    if (skip) return@forEach
                    it.delete()
                }
                throw t
            }
            withContext(Dispatchers.IO) {
                try { delay(1) }
                catch (t: Throwable) {
                    if (skip) return@withContext
                    throw t
                }
            }
        }
        """,
    )

    @Test
    fun `reports cancellation replaced by another exception`() = assertReportedAt(
        3,
        snippet = """
        suspend fun load() {
            try { delay(1) }
            catch (e: CancellationException) {
                throw IllegalArgumentException(e)
            }
        }
        """,
    )

    @Test
    fun `reports runCatching around a suspending call`() = assertReportedAt(
        1, 3, 4, 7,
        snippet = """
        suspend fun load() = runCatching { delay(1) }
        class Runner(scope: CoroutineScope, load: suspend () -> Unit) {
            init { scope.launch { runCatching { load() } } }
            val task: suspend () -> Unit = { runCatching { load() } }
        }
        suspend fun context() {
            runCatching { coroutineContext.ensureActive() }
        }
        """,
    )

    @Test
    fun `allows catches with no suspending call of their own`() = assertAllowed(
        """
        suspend fun close(file: java.io.Closeable, scope: CoroutineScope) {
            runCatching { file.close() }
            try { file.close() } catch (t: Throwable) { println(t) }
            runCatching { scope.launch { delay(1) } }
            runCatching { runBlocking { delay(1) } }
        }
        """,
    )

    @Test
    fun `looks through inline lambdas on both sides of the catch`() = assertReportedAt(
        3, 5,
        snippet = """
        suspend fun load(mutex: Mutex, items: List<Long>) {
            mutex.withLock {
                try { items.forEach { delay(it) } } catch (t: Throwable) { println(t) }
            }
            items.forEach { runCatching { delay(it) } }
        }
        """,
    )

    @Test
    fun `reports suspending iteration`() = assertReportedAt(
        2,
        snippet = """
        suspend fun drain(channel: Channel<Int>) {
            runCatching { for (item in channel) println(item) }
        }
        """,
    )

    private companion object {
        val IMPORTS = """
            import kotlin.coroutines.coroutineContext
            import kotlinx.coroutines.*
            import kotlinx.coroutines.channels.Channel
            import kotlinx.coroutines.sync.Mutex
            import kotlinx.coroutines.sync.withLock

        """.trimIndent() + "\n"
    }
}
