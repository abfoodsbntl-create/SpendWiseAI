package com.spendwise.ai

import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage

object SupabaseClient {

    /**
     * Shared Supabase client.
     *
     * SUPABASE_URL may be either:
     * - the full project URL, e.g. https://your-project-ref.supabase.co
     * - the project reference, e.g. your-project-ref
     *
     * Keep the publishable key in BuildConfig. Do not put a service-role key
     * in the Android application.
     */
    val client by lazy {
        val configuredUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()

        require(configuredUrl.isNotBlank()) {
            "Supabase URL is not configured. Set SUPABASE_URL in your app Gradle configuration."
        }

        require(key.isNotBlank()) {
            "Supabase publishable key is not configured. Set SUPABASE_PUBLISHABLE_KEY in your app Gradle configuration."
        }

        val url = when {
            configuredUrl.startsWith("https://", ignoreCase = true) ||
                configuredUrl.startsWith("http://", ignoreCase = true) -> configuredUrl
            else -> "https://$configuredUrl.supabase.co"
        }.trimEnd('/')

        require(url.startsWith("https://", ignoreCase = true)) {
            "Invalid Supabase URL. Use an HTTPS project URL."
        }

        createSupabaseClient(
            supabaseUrl = url,
            supabaseKey = key
        ) {
            install(Auth)
            install(Postgrest)
            install(Storage)
        }
    }
}
