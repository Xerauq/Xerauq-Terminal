package com.xerauq.xerauqterminal

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.lib.Constants
import java.io.OutputStream
import java.io.File

/** Explicit CLI subset backed by the same JGit version CodeAssist uses. */
internal object GitCommands {
    private fun path(cwd: File, s: String) = File(s).let { if (it.isAbsolute) it else File(cwd, s) }
    fun run(cwd: File, input: List<String>, out: ToolOutput): Int {
        var root = cwd;
        var args = input
        while (args.firstOrNull() == "-C") {
            require(args.size >= 2); root = path(root, args[1]); args = args.drop(2)
        }
        require(root.isDirectory) { "Not a directory: $root" }
        val cmd = args.firstOrNull() ?: "help";
        val a = args.drop(1)
        when (cmd) {
            "help", "--help" -> {
                out.print("JGit command subset\n  git init [DIR]\n  git clone URL [DIR]\n  git status [--short]\n  git add FILE... | git add . | git add -A\n  git commit -m MESSAGE\n  git log [-n COUNT] [--oneline]\n  git diff [--cached]\n  git branch [NAME]\n  git checkout [-b] BRANCH | git switch [-c] BRANCH\n  git remote [-v] | git remote add NAME URL\n  git config [--local] KEY [VALUE]\n  git fetch [REMOTE]\n  git pull [REMOTE [BRANCH]]\n  git push [-u] [REMOTE [BRANCH]]\n  git -C DIRECTORY <command>\nGit is JGit, not the full native Git CLI. HTTPS credentials may need configuration outside this command subset.\n"); return 0
            }

            "version", "--version" -> {
                out.print("JGit 6.10.1 (CodeAssist host)\n"); return 0
            }

            "init" -> {
                require(a.size <= 1);
                val dir = a.firstOrNull()?.let { path(root, it) } ?: root; Git.init().setDirectory(dir).call()
                    .use { out.print("Initialized repository in ${it.repository.directory}\n") }; return 0
            }

            "clone" -> {
                require(a.size in 1..2 && !a[0].startsWith("-")) { "Usage: git clone URL [DIR]" }
                val dest = a.getOrNull(1) ?: a[0].trimEnd('/').substringAfterLast('/').substringAfterLast(':')
                    .removeSuffix(".git")
                require(dest.isNotBlank());
                val dir = path(root, dest); out.print("Cloning into '$dir'...\n")
                Git.cloneRepository().setURI(a[0]).setDirectory(dir).setTimeout(30).call()
                    .use { out.print("Clone complete.\n") }; return 0
            }
        }
        val repo = FileRepositoryBuilder().findGitDir(root).build()
        repo.use { repository ->
            Git(repository).use { git ->
                val r = git.repository
                fun pattern(s: String): String {
                    val f = path(root, s).canonicalFile.toPath();
                    val base =
                        r.workTree.canonicalFile.toPath(); require(f.startsWith(base)) { "Path outside repository: $s" }; return base.relativize(
                        f
                    ).toString().replace(File.separatorChar, '/').ifEmpty { "." }
                }
                return when (cmd) {
                    "status" -> {
                        require(a.all { it == "--short" || it == "-s" });
                        val status = git.status().call();
                        val short = a.isNotEmpty()
                        if (!short) out.print("On branch ${r.branch}\n")
                        val files = sortedSetOf<String>().apply {
                            addAll(status.added); addAll(status.changed); addAll(status.removed); addAll(status.modified); addAll(
                            status.missing
                        ); addAll(status.untracked); addAll(status.conflicting)
                        }
                        files.forEach { f ->
                            val x = when (f) {
                                in status.conflicting -> 'U'; in status.added -> 'A'; in status.changed -> 'M'; in status.removed -> 'D'; else -> ' '
                            };
                            val y = when (f) {
                                in status.conflicting -> 'U'; in status.modified -> 'M'; in status.missing -> 'D'; else -> ' '
                            }; out.print(if (f in status.untracked) "?? $f\n" else "$x$y $f\n")
                        }
                        if (files.isEmpty() && !short) out.print("nothing to commit, working tree clean\n"); 0
                    }

                    "add" -> {
                        require(a.isNotEmpty()); require(a.all { !it.startsWith("-") || it == "-A" || it == "--all" || it == "-u" }) { "Unsupported git add option" }
                        val update = a.contains("-u");
                        val all = a.contains("-A") || a.contains("--all")
                        val paths = a.filterNot { it.startsWith("-") }.ifEmpty { listOf(".") }.map(::pattern)
                        if (!update) git.add().apply { paths.forEach { addFilepattern(it) } }.call()
                        if (update || all || paths.contains(".")) git.add().setUpdate(true)
                            .apply { paths.forEach { addFilepattern(it) } }.call(); 0
                    }

                    "commit" -> {
                        require(a.size == 2 && a[0] == "-m") { "Usage: git commit -m MESSAGE" };
                        val c = git.commit().setMessage(a[1])
                            .call(); out.print("[${r.branch} ${c.name.take(7)}] ${c.shortMessage}\n"); 0
                    }

                    "log" -> {
                        var count = 20;
                        var one = false;
                        var i = 0
                        while (i < a.size) {
                            when (a[i]) {
                                "--oneline" -> one = true; "-n" -> {
                                i++; count = a.getOrNull(i)?.toIntOrNull() ?: error("Missing count")
                            }; else -> error("Unsupported log option: ${a[i]}")
                            }; i++
                        }
                        require(count in 1..1000); git.log().setMaxCount(count).call()
                            .forEach { c -> out.print(if (one) "${c.name.take(7)} ${c.shortMessage}\n" else "commit ${c.name}\nAuthor: ${c.authorIdent.name} <${c.authorIdent.emailAddress}>\n\n    ${c.fullMessage.trim()}\n\n") }; 0
                    }

                    "diff" -> {
                        require(a.all { it == "--cached" || it == "--staged" });
                        val stream = object : OutputStream() {
                            override fun write(b: Int) {
                                out.bytes(byteArrayOf(b.toByte()))
                            };
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                out.bytes(b.copyOfRange(off, off + len))
                            }
                        }; git.diff().setCached(a.isNotEmpty()).setOutputStream(stream).call(); 0
                    }

                    "branch" -> {
                        require(a.size <= 1); if (a.isEmpty()) git.branchList().call().forEach { b ->
                            val name =
                                b.name.removePrefix(Constants.R_HEADS); out.print("${if (name == r.branch) "*" else " "} $name\n")
                        } else {
                            require(!a[0].startsWith("-")); git.branchCreate().setName(a[0]).call()
                        }; 0
                    }

                    "checkout", "switch" -> {
                        val create =
                            a.firstOrNull() == "-b" || a.firstOrNull() == "-c"; require(a.size == if (create) 2 else 1);
                        val name = a.last(); require(!name.startsWith("-")); git.checkout().setName(name)
                            .setCreateBranch(create).call(); out.print("Switched to branch '$name'\n"); 0
                    }

                    "remote" -> {
                        when {
                            a.isEmpty() || a == listOf("-v") -> git.remoteList().call().forEach { remote ->
                                if (a.isEmpty()) out.print("${remote.name}\n") else {
                                    remote.getURIs()
                                        .forEach { out.print("${remote.name}\t$it (fetch)\n") }; (remote.getPushURIs()
                                        .ifEmpty { remote.getURIs() }).forEach { out.print("${remote.name}\t$it (push)\n") }
                                }
                            }; a.size == 3 && a[0] == "add" -> {
                            git.remoteAdd().setName(a[1]).setUri(org.eclipse.jgit.transport.URIish(a[2])).call()
                        }; else -> error("Usage: git remote [-v] | git remote add NAME URL")
                        }; 0
                    }

                    "config" -> {
                        val opts =
                            a.filterNot { it == "--local" }; require(opts.size in 1..2 && opts.none { it.startsWith("-") });
                        val key = opts[0].split('.'); require(key.size >= 2);
                        val section = key.first();
                        val subsection = if (key.size > 2) key.subList(1, key.lastIndex).joinToString(".") else null;
                        val name = key.last(); if (opts.size == 2) {
                            r.config.setString(section, subsection, name, opts[1]); r.config.save(); 0
                        } else {
                            val v = r.config.getString(section, subsection, name) ?: return 1; out.print("$v\n"); 0
                        }
                    }

                    "fetch" -> {
                        require(a.size <= 1 && a.none { it.startsWith("-") });
                        val f = git.fetch().setTimeout(30); a.firstOrNull()?.let { f.setRemote(it) };
                        val result = f.call(); out.print(result.messages.orEmpty()); result.trackingRefUpdates.forEach {
                            out.print(
                                "${it.remoteName} -> ${it.localName}: ${it.result}\n"
                            )
                        }; 0
                    }

                    "pull" -> {
                        require(a.size <= 2 && a.none { it.startsWith("-") });
                        val p = git.pull().setTimeout(30); a.getOrNull(0)?.let { p.setRemote(it) }; a.getOrNull(1)
                            ?.let { p.setRemoteBranchName(it) };
                        val result = p.call(); out.print("$result\n"); if (result.isSuccessful) 0 else 1
                    }

                    "push" -> {
                        val upstream = a.contains("-u") || a.contains("--set-upstream");
                        val opts =
                            a.filterNot { it == "-u" || it == "--set-upstream" }; require(opts.size <= 2 && opts.none {
                            it.startsWith(
                                "-"
                            )
                        });
                        val remote = opts.getOrNull(0) ?: "origin";
                        val branch = opts.getOrNull(1) ?: r.branch; require(
                            !branch.contains(':') && !branch.startsWith(
                                "+"
                            )
                        );
                        val p = git.push().setRemote(remote).setTimeout(30).add(branch);
                        var ok = true
                        p.call().forEach { result ->
                            out.print(result.messages.orEmpty()); result.remoteUpdates.forEach { update ->
                            out.print("${update.remoteName}: ${update.status}\n"); if (update.status.name !in setOf(
                                "OK",
                                "UP_TO_DATE"
                            )
                        ) ok = false
                        }
                        }
                        if (ok && upstream) {
                            r.config.setString("branch", branch, "remote", remote); r.config.setString(
                                "branch",
                                branch,
                                "merge",
                                Constants.R_HEADS + branch
                            ); r.config.save()
                        }; if (ok) 0 else 1
                    }

                    else -> {
                        out.error("Unsupported Git command: $cmd. See git help.\n"); 2
                    }
                }
            }
        }
    }
}
