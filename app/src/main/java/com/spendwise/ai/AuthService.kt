
package com.spendwise.ai

import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email

object AuthService {

    private val client
        get() = SupabaseClient.client

    suspend fun signUp(
        email: String,
        password: String
    ) {
        client.auth.signUpWith(Email) {
            this.email = email
            this.password = password
        }
    }

    suspend fun signIn(
        email: String,
        password: String
    ) {
        client.auth.signInWith(Email) {
            this.email = email
            this.password = password
        }
    }

    suspend fun signOut() {
        client.auth.signOut()
    }
}
