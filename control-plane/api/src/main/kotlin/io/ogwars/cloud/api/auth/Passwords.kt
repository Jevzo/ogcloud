package io.ogwars.cloud.api.auth

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder

/** bcrypt for every stored password and client secret (D-0089); nothing else is accepted. */
object Passwords {
    private const val BCRYPT = "bcrypt"

    fun encoder(): PasswordEncoder = DelegatingPasswordEncoder(BCRYPT, mapOf(BCRYPT to BCryptPasswordEncoder()))
}

/** [PasswordEncoder.encode] is nullable only to pass a null input through; ours are never null. */
fun PasswordEncoder.hash(raw: String): String = encode(raw) ?: error("The password encoder returned no hash")
