
package com.spendwise.ai

import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage

object SupabaseClient {

    private val supabaseUrl: String
        get() = BuildConfig.SUPABASE_URL.trim()

    private val supabaseKey: String
        get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()

    val client by lazy {

        require(supabaseUrl.isNotBlank()) {
            "Supabase URL is missing. Check your BuildConfig configuration."
        }

        require(supabaseKey.isNotBlank()) {
            "Supabase publishable key is missing. Check your BuildConfig configuration."
        }

        require(
            supabaseUrl.startsWith("https://")
        ) {
            "Invalid Supabase URL. HTTPS is required."
        }

        createSupabaseClient(
            supabaseUrl = supabaseUrl,
            supabaseKey = supabaseKey
        ) {
            install(Auth)
            install(Postgrest)
            install(Storage)
        }
    }
}
