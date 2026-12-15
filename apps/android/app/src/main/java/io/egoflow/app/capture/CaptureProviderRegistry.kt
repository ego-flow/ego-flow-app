package io.egoflow.app.capture

import android.content.Context
import io.egoflow.app.core.capture.api.CaptureProvider
import io.egoflow.app.core.capture.api.CaptureProviderDeps
import io.egoflow.app.core.capture.api.CaptureProviderFactory
import io.egoflow.app.core.capture.api.CaptureProviderId
import java.util.ServiceLoader

/**
 * The capture providers on the classpath, discovered with [ServiceLoader] and ordered by
 * [io.egoflow.app.core.capture.api.CaptureProviderDescriptor.displayOrder].
 *
 * Each `:device-*` module registers its factory under
 * `META-INF/services/io.egoflow.app.core.capture.api.CaptureProviderFactory`; depending on the
 * module from `:app` is all it takes for its provider to appear. Nothing here names a provider.
 */
class CaptureProviderRegistry(providers: List<CaptureProvider>) {
  val providers: List<CaptureProvider> = providers.sortedBy { it.descriptor.displayOrder }

  private val byId: Map<CaptureProviderId, CaptureProvider> =
      this.providers.associateBy { it.descriptor.id }

  init {
    val duplicates =
        this.providers.groupBy { it.descriptor.id }.filterValues { it.size > 1 }.keys
    require(duplicates.isEmpty()) {
      "Duplicate capture provider ids: ${duplicates.joinToString { it.value }}"
    }
  }

  operator fun get(id: CaptureProviderId): CaptureProvider? = byId[id]

  companion object {
    fun discoverFactories(
        classLoader: ClassLoader = CaptureProviderRegistry::class.java.classLoader!!,
    ): List<CaptureProviderFactory> =
        ServiceLoader.load(CaptureProviderFactory::class.java, classLoader).toList()

    fun load(
        deps: CaptureProviderDeps,
        factories: List<CaptureProviderFactory> = discoverFactories(),
    ): CaptureProviderRegistry = CaptureProviderRegistry(factories.map { it.create(deps) })

    @Volatile private var instance: CaptureProviderRegistry? = null

    /** Process-wide registry: providers hold SDK state that every screen shares. */
    fun get(context: Context): CaptureProviderRegistry =
        instance
            ?: synchronized(this) {
              instance ?: load(CaptureProviderDeps(context)).also { instance = it }
            }
  }
}
