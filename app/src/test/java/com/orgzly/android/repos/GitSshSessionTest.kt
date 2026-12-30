package com.orgzly.android.repos

import com.orgzly.android.git.SyncSshSessions
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RemoteSession
import org.eclipse.jgit.transport.SshSessionFactory
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.util.FS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class GitSshSessionTest {
    private val url = URIish("ssh://git@example.org/notes.git")
    private var disconnected = 0

    private val factory = object : SshSessionFactory() {
        override fun getType() = "test"

        override fun getSession(uri: URIish, credentials: CredentialsProvider?, fs: FS, timeout: Int) =
            object : RemoteSession {
                override fun exec(command: String, timeout: Int): Process = error("Unexpected command")
                override fun disconnect() { disconnected++ }
            }
    }

    @Test
    fun fetchAndPushShareOnlyTheirOwnSession() {
        SyncSshSessions(factory).use { sessions ->
            sessions.reuse = true
            val fetch = sessions.getSession(url, null, FS.DETECTED, 0)
            sessions.releaseSession(fetch)
            val push = sessions.getSession(URIish(url.toString()), null, FS.DETECTED, 0)
            assertSame(fetch, push)
            sessions.releaseSession(push)
            assertEquals(0, disconnected)

            val other = sessions.getSession(url.setHost("other.example.org"), null, FS.DETECTED, 0)
            assertNotSame(fetch, other)
            sessions.releaseSession(other)
            assertEquals(1, disconnected)
        }
        assertEquals(2, disconnected)
    }

    @Test
    fun standaloneOperationsReleaseImmediately() {
        val sessions = SyncSshSessions(factory)
        sessions.releaseSession(sessions.getSession(url, null, FS.DETECTED, 0))
        assertEquals(1, disconnected)
    }
}
