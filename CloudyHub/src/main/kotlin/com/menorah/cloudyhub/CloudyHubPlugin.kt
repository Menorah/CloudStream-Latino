package com.menorah.cloudyhub

import android.content.Context
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CloudyHubPlugin : Plugin() {
    private val activeServiceProviders = LinkedHashMap<String, CloudyHubServiceProvider>()

    override fun load(context: Context) {
        CloudyHubRatingBadges.setPluginResources(resources)
        val configStore = AndroidCloudyHubConfigStore(context)
        val networkClient = CloudyHubNetworkClient()
        val aggregator = CloudyHubAggregator(configStore)

        val generalProvider = CloudyHubGeneralProvider(configStore, networkClient, aggregator)
        registerMainAPI(generalProvider)

        val initialSettings = configStore.read()
        syncServiceProviders(initialSettings, configStore, networkClient, aggregator, notifyReload = false)
        CloudyHubRatingsOverlayInstaller.install(context)

        openSettings = { ctx ->
            CloudyHubSettingsDialog.show(ctx, configStore, aggregator) { updated ->
                networkClient.clearCaches()
                aggregator.clearCaches()
                CloudyHubRatingRegistry.clear()
                syncServiceProviders(updated, configStore, networkClient, aggregator, notifyReload = true)
            }
        }
    }

    override fun beforeUnload() {
        CloudyHubRatingsOverlayInstaller.uninstall()
        CloudyHubRatingBadges.setPluginResources(null)
    }

    private fun syncServiceProviders(
        settings: CloudyHubSettings,
        configStore: CloudyHubConfigStore,
        networkClient: CloudyHubNetworkClient,
        aggregator: CloudyHubAggregator,
        notifyReload: Boolean,
    ) {
        val desiredIds = settings.enabledServices

        // Unregister deselected service MainAPIs
        val toRemove = activeServiceProviders.keys.filter { it !in desiredIds }
        for (serviceId in toRemove) {
            val provider = activeServiceProviders.remove(serviceId) ?: continue
            runCatching {
                APIHolder.removePluginMapping(provider)
                APIHolder.allProviders.withLock {
                    APIHolder.allProviders.removeAll { it === provider || it.name == provider.name }
                }
            }
        }

        // Register newly enabled service MainAPIs
        for (svc in StreamingService.entries) {
            if (svc.id in desiredIds && svc.id !in activeServiceProviders) {
                val alreadyRegistered = runCatching {
                    APIHolder.allProviders.withLock {
                        APIHolder.allProviders.any { it.name == svc.providerName }
                    }
                }.getOrDefault(false)
                if (!alreadyRegistered) {
                    val provider = CloudyHubServiceProvider(svc, configStore, networkClient, aggregator)
                    registerMainAPI(provider)
                    activeServiceProviders[svc.id] = provider
                }
            }
        }

        if (notifyReload) {
            runCatching {
                MainActivity.reloadHomeEvent.invoke(true)
            }
        }
    }
}
