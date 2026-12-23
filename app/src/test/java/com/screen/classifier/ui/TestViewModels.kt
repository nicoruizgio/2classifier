package com.screen.classifier.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/**
 * Tracks the view models a test creates so their coroutines can be finished before
 * `Dispatchers.resetMain()`, which throws if one is still using the main dispatcher.
 */
internal class TestViewModels {
    private val viewModels = mutableListOf<ViewModel>()

    fun <T : ViewModel> track(viewModel: T): T = viewModel.also(viewModels::add)

    fun cancelAndJoinAll() = runBlocking {
        viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
    }
}
