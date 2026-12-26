package com.hazukieq.hkrime.deploy

import androidx.annotation.VisibleForTesting
import com.hazukieq.hkrime.data.AppPrefs

/**
 * REC-0003 independent feature flags with safe rollback switches.
 * Disabling any flag restores the previous path cleanly without changing disk formats.
 */
object DeployFeatureFlags {
    const val KEY_ISOLATED_DICT_BUILD = "deploy__isolated_dict_build"
    const val KEY_LAZY_SCHEMA_ACTIVATION = "deploy__lazy_schema_activation"
    const val KEY_IDLE_SCHEMA_EVICTION = "deploy__idle_schema_eviction"

    @VisibleForTesting
    internal var isolatedDictBuildOverride: Boolean? = null

    @VisibleForTesting
    internal var lazySchemaActivationOverride: Boolean? = null

    @VisibleForTesting
    internal var idleSchemaEvictionOverride: Boolean? = null

    val isolatedDictBuildEnabled: Boolean
        get() = isolatedDictBuildOverride ?: readPref(KEY_ISOLATED_DICT_BUILD, true)

    val lazySchemaActivationEnabled: Boolean
        get() = lazySchemaActivationOverride ?: readPref(KEY_LAZY_SCHEMA_ACTIVATION, true)

    val idleSchemaEvictionEnabled: Boolean
        get() = idleSchemaEvictionOverride ?: readPref(KEY_IDLE_SCHEMA_EVICTION, true)

    fun setIsolatedDictBuildEnabled(enabled: Boolean) {
        writePref(KEY_ISOLATED_DICT_BUILD, enabled)
    }

    fun setLazySchemaActivationEnabled(enabled: Boolean) {
        writePref(KEY_LAZY_SCHEMA_ACTIVATION, enabled)
    }

    fun setIdleSchemaEvictionEnabled(enabled: Boolean) {
        writePref(KEY_IDLE_SCHEMA_EVICTION, enabled)
    }

    fun summary(): String =
        "isolated=$isolatedDictBuildEnabled lazy=$lazySchemaActivationEnabled idle=$idleSchemaEvictionEnabled"

    @VisibleForTesting
    internal fun resetOverrides() {
        isolatedDictBuildOverride = null
        lazySchemaActivationOverride = null
        idleSchemaEvictionOverride = null
    }

    private fun readPref(key: String, default: Boolean): Boolean =
        runCatching { AppPrefs.defaultInstance().shared.getBoolean(key, default) }
            .getOrDefault(default)

    private fun writePref(key: String, value: Boolean) {
        runCatching { AppPrefs.defaultInstance().shared.edit().putBoolean(key, value).apply() }
    }
}
