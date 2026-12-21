package com.aeriotv.android.feature.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * [compute] on the main thread once, for the first frame, then on a background thread each time
 * [inputs] change; the previous value stays up meanwhile.
 *
 * Do not write `produceState(initialValue = compute(), ...)` instead: an argument is worked out on
 * every recomposition, so each change of input ran the whole computation on the main thread first.
 */
@Composable
internal fun <T> produceOffMain(vararg inputs: Any?, debounceMs: Long = 0L, compute: () -> T): State<T> {
    val first = remember { compute() }
    return produceState(first, *inputs) {
        if (debounceMs > 0) delay(debounceMs)
        value = withContext(Dispatchers.Default) { compute() }
    }
}
