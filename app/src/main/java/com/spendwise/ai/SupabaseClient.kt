
package com.spendwise.ai

import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage

object SupabaseClient {

    val client by lazy {

        val url = BuildConfig.SUPABASE_URL.trim()
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()

        require(url.isNotBlank()) {
            "Supabase URL is not configured"
        }

        require(key.isNotBlank()) {
            "Supabase publishable key is not configured"
        }

        require(url.startsWith("https://")) {
            "Invalid Supabase URL"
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
