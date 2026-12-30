package com.orgzly.android.git

import android.os.Build
import androidx.annotation.RequiresApi
import com.orgzly.android.App
import org.eclipse.jgit.annotations.NonNull
import org.eclipse.jgit.api.TransportCommand
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.internal.transport.sshd.OpenSshServerKeyDatabase
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RemoteSession
import org.eclipse.jgit.transport.SshSessionFactory
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.SshTransport
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.sshd.ServerKeyDatabase
import org.eclipse.jgit.transport.sshd.SshdSession
import org.eclipse.jgit.transport.sshd.SshdSessionFactory
import org.eclipse.jgit.util.FS
import java.io.File
import java.security.KeyPair

class GitSshKeyTransportSetter: GitTransportSetter {
    private val configCallback: TransportConfigCallback
    private val context = App.getAppContext()

    private val sessions: SyncSshSessions

    init {
        val factory = object : SshdSessionFactory(null, null) {

            override fun getHomeDirectory(): File { return context.filesDir }

            override fun getDefaultPreferredAuthentications(): String { return "publickey" }

            override fun createServerKeyDatabase(
                @NonNull homeDir: File,
                @NonNull sshDir: File
            ): ServerKeyDatabase {
                // We override this method because we want to set "askAboutNewFile" to False.
                return OpenSshServerKeyDatabase(
                    false,
                    getDefaultKnownHostsFiles(sshDir)
                )
            }

            @RequiresApi(Build.VERSION_CODES.N)
            override fun getDefaultKeys(@NonNull sshDir: File): Iterable<KeyPair>? {
                return if (SshKey.exists) {
                    listOf(SshKey.getKeyPair())
                } else {
                    SshKey.promptForKeyGeneration()
                    null
                }
            }
        }

        sessions = SyncSshSessions(factory)

        // org.apache.sshd.common.config.keys.IdentityUtils freaks out if user.home is not set
        System.setProperty("user.home", context.filesDir.toString())

        configCallback = TransportConfigCallback { transport: Transport ->
            val sshTransport = transport as SshTransport
            sshTransport.sshSessionFactory = sessions
        }
    }

    override fun beginSync() {
        sessions.reuse = true
    }

    override fun close() = sessions.close()

    override fun setTransport(tc: TransportCommand<*, *>): TransportCommand<*, *> {
        tc.setTransportConfigCallback(configCallback)
        tc.setCredentialsProvider(SshCredentialsProvider())
        return tc
    }

}

/** Share a session only within one sync and only for the same SSH endpoint. */
internal class SyncSshSessions(private val factory: SshSessionFactory) : SshSessionFactory(), AutoCloseable {
    var reuse = false
    private var uri: URIish? = null
    @Volatile private var session: RemoteSession? = null

    override fun getType() = factory.type

    override fun getSession(uri: URIish, credentials: CredentialsProvider?, fs: FS, timeout: Int): RemoteSession {
        if (uri == this.uri) session?.let { return it }
        val opened = factory.getSession(uri, credentials, fs, timeout)
        if (reuse && session == null) {
            session = opened
            this.uri = uri
            // Some servers close their side after a command or an idle timeout.
            if (opened is SshdSession) opened.addCloseListener { if (session === it) session = null }
        }
        return opened
    }

    override fun releaseSession(remote: RemoteSession) {
        if (remote !== session) factory.releaseSession(remote)
    }

    override fun close() {
        reuse = false
        session?.let { factory.releaseSession(it) }
        session = null
        (factory as? AutoCloseable)?.close()
    }
}
