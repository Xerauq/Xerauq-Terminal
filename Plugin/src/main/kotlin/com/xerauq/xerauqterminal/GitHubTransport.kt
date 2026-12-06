package com.xerauq.xerauqterminal

import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.TransportHttp
import org.eclipse.jgit.transport.TransportGitSsh
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.http.HttpConnection
import org.eclipse.jgit.transport.http.HttpConnectionFactory2
import org.eclipse.jgit.transport.http.JDKHttpConnectionFactory
import java.io.IOException
import java.net.Proxy
import java.net.URL

internal object GitHubTransport {

    private val repositoryPattern =
    Regex("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")

    private fun repositoryPath(
        uri: URIish
    ): String? {
        if (!uri.getScheme().equals(
                "https",
                ignoreCase = true
            ) ||
            !uri.getHost().equals(
                "github.com",
                ignoreCase = true
            ) ||
            uri.getPort() !in listOf(-1, 443) ||
            uri.getUser() != null ||
            uri.getPass() != null
        ) {
            return null
        }

        val path = uri.getPath()
        ?.trimEnd('/')
        ?: return null

        if (!repositoryPattern.matches(path)) {
            return null
        }

        if (path.split('/').any {
                it == "." || it == ".."
            }
        ) {
            return null
        }

        return path
    }

    private class Provider(
        private val expectedPath: String,
        private val generation: Long,
        private val cancel: Cancellation
    ) : CredentialsProvider() {

        private var rejected = false

        override fun isInteractive(): Boolean = false

        override fun supports(
            vararg items: CredentialItem
        ): Boolean {
            return items.all {
                it is CredentialItem.Username ||
                it is CredentialItem.Password
            }
        }

        override fun reset(uri: URIish) {
            rejected = true
        }

        override fun get(
            uri: URIish,
            vararg items: CredentialItem
        ): Boolean {
            if (cancel.cancelled ||
                rejected ||
                repositoryPath(uri) != expectedPath ||
                !supports(*items)
            ) {
                return false
            }

            val credentials = try {
                GitHubAuthentication.credentialsFor(
                    generation,
                    cancel
                )
            } catch (e: GitHubAuthentication.SignInRequired) {
                GitHubAccountUi.requestSignIn(
                    requiredGeneration = e.requiredGeneration,
                    repositoryPath = expectedPath,
                    cancel = cancel
                )

                throw e
            }

            try {
                if (cancel.cancelled) {
                    return false
                }

                items.forEach { item ->
                    when (item) {
                        is CredentialItem.Username -> {
                            item.setValue(
                                "x-access-token"
                            )
                        }

                        is CredentialItem.Password -> {
                            item.setValue(
                                credentials.token
                            )
                        }
                    }
                }

                return true
            } finally {
                credentials.wipe()
            }
        }
    }

    private class SecureConnectionFactory(
        private val expectedPath: String
    ) : HttpConnectionFactory2 {

        private val delegate =
        JDKHttpConnectionFactory()

        private fun validate(url: URL) {
            val path = url.path.orEmpty()

            val sameRepository =
            path == expectedPath ||
            path.startsWith("$expectedPath/")

            if (!url.protocol.equals(
                    "https",
                    ignoreCase = true
                ) ||
                !url.host.equals(
                    "github.com",
                    ignoreCase = true
                ) ||
                url.port !in listOf(-1, 443) ||
                url.userInfo != null ||
                !sameRepository ||
                path.contains('%') ||
                path.contains('\\') ||
                path.split('/').any {
                    it == "." || it == ".."
                }
            ) {
                throw IOException(
                    "GitHub authentication blocked an unexpected connection destination."
                )
            }
        }

        override fun create(
            url: URL
        ): HttpConnection {
            validate(url)

            return delegate.create(url)
        }

        override fun create(
            url: URL,
            proxy: Proxy?
        ): HttpConnection {
            validate(url)

            return delegate.create(url, proxy)
        }

        override fun newSession():
        HttpConnectionFactory2.GitSession {

            val session = delegate.newSession()

            return object :
            HttpConnectionFactory2.GitSession {

                override fun configure(
                    connection: HttpConnection,
                    sslVerify: Boolean
                ): HttpConnection {
                    if (!sslVerify) {
                        throw IOException(
                            "GitHub authentication requires TLS certificate verification."
                        )
                    }

                    return session.configure(
                        connection,
                        true
                    )
                }

                override fun close() {
                    session.close()
                }
            }
        }
    }

    fun callback(
        cancel: Cancellation
    ): TransportConfigCallback {
        val generation =
        GitHubAuthentication.currentGeneration()

        val sshGeneration =
        GitSshTransport.currentGeneration()

        val sshFactory by lazy {
            GitSshTransport.Factory(
                sshGeneration,
                cancel
            )
        }

        return TransportConfigCallback { transport ->
            if (transport is TransportGitSsh) {
                transport.setSshSessionFactory(
                    sshFactory
                )
            } else if (transport is TransportHttp) {
                val path = repositoryPath(
                    transport.uri
                )

                if (path != null) {
                    transport.httpConnectionFactory =
                    SecureConnectionFactory(path)

                    transport.credentialsProvider =
                    Provider(
                        expectedPath = path,
                        generation = generation,
                        cancel = cancel
                    )
                }
            }
        }
    }
}
