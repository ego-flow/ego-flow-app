package io.egoflow.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureProviderRegistryTest {
  @Test
  fun serviceLoaderFindsEveryRegisteredProviderModule() {
    val factories = CaptureProviderRegistry.discoverFactories().map { it.javaClass.name }.toSet()

    // The two shipped modules, found through their own META-INF/services files...
    assertTrue(factories.toString(), "io.egoflow.app.device.meta.MetaCaptureProviderFactory" in factories)
    assertTrue(factories.toString(), "io.egoflow.app.device.phone.PhoneCaptureProviderFactory" in factories)
    // ...and a new device added by registration alone, with no app code naming it.
    assertTrue(factories.toString(), FakeCaptureProviderFactory::class.java.name in factories)
  }

  @Test
  fun aNewlyRegisteredProviderBecomesAvailableWithoutCodeChanges() {
    val fakeFactory =
        CaptureProviderRegistry.discoverFactories().single { it is FakeCaptureProviderFactory }

    val registry = CaptureProviderRegistry.load(NoContextDeps, listOf(fakeFactory))

    val provider = registry[FakeCaptureProvider.FAKE_ID]!!
    assertEquals("fake_glasses", provider.descriptor.backendDeviceType)
  }

  @Test
  fun providersAreOrderedByDisplayOrderAndLookedUpById() {
    val late = FakeCaptureProvider(id = "late", displayOrder = 200)
    val early = FakeCaptureProvider(id = "early", displayOrder = 0)
    val middle = FakeCaptureProvider(id = "middle", displayOrder = 100)

    val registry = CaptureProviderRegistry(listOf(late, early, middle))

    assertEquals(listOf("early", "middle", "late"), registry.providers.map { it.descriptor.id.value })
    assertSame(middle, registry[middle.descriptor.id])
    assertNull(registry[io.egoflow.app.core.capture.api.CaptureProviderId("missing")])
  }

  @Test(expected = IllegalArgumentException::class)
  fun duplicateIdsAreRejected() {
    CaptureProviderRegistry(listOf(FakeCaptureProvider(id = "same"), FakeCaptureProvider(id = "same")))
  }
}
