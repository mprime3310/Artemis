package com.artemis.vcam.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy

/** Observes only the fields a consumer needs, not every framing update. */
@Composable
internal fun <T, R> State<T>.select(projection: (T) -> R): State<R> = remember(this, projection) {
    derivedStateOf(structuralEqualityPolicy()) { projection(value) }
}
