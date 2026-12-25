package com.barkfluff.BarkCloud.data

import org.junit.Assert.assertEquals
import org.junit.Test

class GlobalParamSignInTest {
    @Test fun `only a new sign-in reports itself`() {
        val global = GlobalParam.withTokenStore(object : TokenStoreAccess {
            private var bundle: TokenBundle? = null
            override fun read() = bundle
            override fun save(bundle: TokenBundle) { this.bundle = bundle }
            override fun clear() { bundle = null }
        })
        val refreshTokens = mutableListOf<String?>()
        global.onSignedIn = { refreshTokens += global.refreshToken }

        global.saveTokens("access", Long.MAX_VALUE, "refresh", Long.MAX_VALUE)
        global.userId = "user"
        global.saveRefreshedAccessToken("access-2", Long.MAX_VALUE)

        assertEquals(listOf<String?>("refresh"), refreshTokens)
    }
}
