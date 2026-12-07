package io.github.loopholetv.ui.multiview

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/** A store of its own that builds view models the way its parent owner does. */
private class HostedStoreOwner(parent: ViewModelStoreOwner?) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
    private val defaults = parent as? HasDefaultViewModelProviderFactory
    override val viewModelStore = ViewModelStore()
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory =
        defaults?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()

    /**
     * The parent's extras (application, saved-state registry), except that view models are owned by this store, so
     * their saved-state handles live and end here, and the parent's navigation arguments are not passed on.
     */
    override val defaultViewModelCreationExtras: CreationExtras = MutableCreationExtras(
        defaults?.defaultViewModelCreationExtras ?: CreationExtras.Empty,
    ).apply {
        this[VIEW_MODEL_STORE_OWNER_KEY] = this@HostedStoreOwner
        this[DEFAULT_ARGS_KEY] = Bundle()
    }
}

/**
 * Runs [content] with a view model store of its own, cleared when [content] leaves the composition, so a screen
 * shown now and then inside one navigation entry leaves no view models behind in that entry.
 */
@Composable
fun HostedViewModelStore(content: @Composable () -> Unit) {
    val parent = LocalViewModelStoreOwner.current
    val owner = remember { HostedStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
}
