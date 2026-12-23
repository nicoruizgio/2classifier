package com.screen.classifier.classifier

import org.junit.Assert.assertEquals
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The native code of `llama.cpp`, with a model that answers with [onGenerate] or [onDecide]. A generative
 * model has one token per character, and a decision model one per UTF-8 byte.
 */
internal class FakeLlamaCppBridge(
    private val decisionType: String? = null,
    private val lastError: String = "native error",
    private val reusedPrefixTokens: Int = 0,
    private val onCountPromptTokens: () -> Unit = {},
    private val onGenerate: () -> String? = { error("Not used") },
    private val onDecide: () -> FloatArray? = { error("Not used") },
) : LlamaCppNativeBridge {
    data class Generation(
        val promptPrefix: String,
        val unitSuffix: String,
        val gbnfGrammar: String?,
        val temperature: Float,
    )

    @Volatile
    var cores = 4
    private var threads = 0

    /** The thread count of each generation or decision. */
    val threadsUsed = mutableListOf<Int>()
    var generated: Generation? = null
    var asked: Pair<String, List<String>>? = null
    val loads = AtomicInteger()
    val frees = AtomicInteger()
    val abortRequested = AtomicBoolean()

    override fun readDecisionType(modelPath: String): String? = decisionType

    override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long =
        HANDLE.also { loads.incrementAndGet() }

    override fun allowedCores(): Int = cores

    override fun setThreadCount(handle: Long, threads: Int) {
        assertEquals(HANDLE, handle)
        this.threads = threads
    }

    override fun freeModel(handle: Long) {
        frees.incrementAndGet()
    }

    override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int = text.length

    override fun countPromptTokens(handle: Long, prompt: String): Int {
        onCountPromptTokens()
        return prompt.encodeToByteArray().size
    }

    override fun generate(
        handle: Long,
        promptPrefix: String,
        unitSuffix: String,
        gbnfGrammar: String?,
        maxTokens: Int,
        temperature: Float,
    ): String? {
        threadsUsed += threads
        generated = Generation(promptPrefix, unitSuffix, gbnfGrammar, temperature)
        return onGenerate()
    }

    override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? {
        threadsUsed += threads
        asked = prompt to options
        return onDecide()
    }

    override fun setAbortRequested(handle: Long, requested: Boolean) = abortRequested.set(requested)
    override fun getLastError(handle: Long): String = lastError
    override fun getLastReusedPrefixTokens(handle: Long): Int = reusedPrefixTokens

    private companion object {
        const val HANDLE = 42L
    }
}
