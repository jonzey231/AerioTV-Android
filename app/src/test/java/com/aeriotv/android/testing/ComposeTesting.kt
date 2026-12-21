package com.aeriotv.android.testing

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows.shadowOf

/**
 * Lets the Compose test rule start a plain ComponentActivity under Robolectric. The app's manifest
 * does not list one, and adding the test manifest library would put it in the debug app too.
 * Use as the rule with the lower order, before the Compose rule.
 */
class ComponentActivityRule : TestWatcher() {
    override fun starting(description: Description) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
    }
}

/**
 * The ViewModels a screen asks hiltViewModel() for, given up front. The owner has no default
 * factory, so hiltViewModel() asks the store, which already holds each one under the key it uses.
 */
class TestViewModels(vararg viewModels: Pair<Class<out ViewModel>, ViewModel>) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    init {
        for ((type, vm) in viewModels) {
            ViewModelProvider(viewModelStore, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
            }).get(@Suppress("UNCHECKED_CAST") (type as Class<ViewModel>))
        }
    }

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides this, content = content)
    }
}

inline fun <reified T : ViewModel> vm(instance: T): Pair<Class<out ViewModel>, ViewModel> = T::class.java to instance
