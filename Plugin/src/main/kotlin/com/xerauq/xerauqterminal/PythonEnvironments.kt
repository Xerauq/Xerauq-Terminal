package com.xerauq.xerauqterminal

/** Proprietary Android venv adapter. Uses CPython 3.14's real pyvenv.cfg prefix
 * handling, but never copies or executes native binaries in writable storage. */
internal object PythonEnvironments {
    private val create = """
        import argparse
        import os
        import pathlib
        import re
        import shlex
        import shutil
        import sys
        import sysconfig

        parser = argparse.ArgumentParser(prog='python -m venv', description='Create an isolated Xerauq Python environment. Existing directories are never cleared.')
        parser.add_argument('--without-pip', action='store_true')
        parser.add_argument('--private', action='store_true', help='Create named environments in plugin-private storage')
        parser.add_argument('directories', nargs='+')
        options = parser.parse_args(sys.argv[1:])
        base = pathlib.Path(sys.base_prefix)
        executable = pathlib.Path(sys._base_executable)
        version = f'{sys.version_info.major}.{sys.version_info.minor}'
        for raw in options.directories:
            if options.private:
                if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,63}', raw):
                    parser.error('private environment name must contain 1–64 letters, numbers, dots, underscores or hyphens')
                root = pathlib.Path(os.environ['XERAUQ_VENV_ROOT'])
                root.mkdir(mode=0o700, parents=True, exist_ok=True)
                path = root / raw
            else:
                path = pathlib.Path(raw).absolute()
            if any(ord(c) < 32 or ord(c) == 127 or c == ':' for c in str(path)):
                parser.error('environment path contains an unsupported character')
            if path.exists() or path.is_symlink():
                parser.error(f'environment destination already exists: {path}')
            path.mkdir(mode=0o700, parents=False, exist_ok=False)
            try:
                bindir = path / 'bin'
                bindir.mkdir()
                site = pathlib.Path(sysconfig.get_path('purelib', scheme='venv', vars={'base': str(path), 'platbase': str(path)}))
                site.mkdir(parents=True)
                (path / 'include').mkdir()
                # Always use the APK launcher. A logical executable path lets the
                # native getpath code discover pyvenv.cfg even on shared storage.
                (path / 'pyvenv.cfg').write_text(f'home = {executable.parent}\ninclude-system-site-packages = false\nversion = {version}.{sys.version_info.micro}\n', encoding='utf-8')
                if not options.without_pip:
                    bundled = base / 'lib' / f'python{version}' / 'site-packages'
                    shutil.copytree(bundled / 'pip', site / 'pip')
                    for metadata in bundled.glob('pip-*.dist-info'):
                        shutil.copytree(metadata, site / metadata.name)
                # The shell wrapper does not need a symlink. On filesystems that
                # support them, these also make subprocess(sys.executable) possible
                # while inheriting the runtime environment from the wrapper.
                for name in ('python', 'python3', f'python{version}'):
                    try:
                        (bindir / name).symlink_to(executable)
                    except OSError:
                        pass
                (bindir / 'activate').write_text('venv activate ' + shlex.quote(str(path)) + '\n', encoding='utf-8')
                (path / '.xerauq-venv').write_text(version + '\n', encoding='ascii')
                print(f'Created environment: {path}')
                print('Activate: . ' + shlex.quote(str(bindir / 'activate')))
            except BaseException:
                # Keep partial files for inspection rather than recursively deleting
                # anything in a user-specified location.
                print(f'Environment creation incomplete: {path}', file=sys.stderr)
                raise
    """.trimIndent()

    fun shellFunctions(): String = """
        venv() {
            typeset _xq_env _xq_previous _xq_target
            case "${'$'}{1-}" in
                activate)
                    if [ "${'$'}#" -eq 3 ] && [ "${'$'}2" = '--private' ]; then
                        case "${'$'}3" in ''|[!a-zA-Z0-9]*|*[!a-zA-Z0-9_.-]*) printf '%s\n' 'Invalid private environment name.' >&2; return 2;; esac
                        _xq_target="${'$'}__xq_venv_root/${'$'}3"
                    elif [ "${'$'}#" -eq 2 ]; then _xq_target=${'$'}2
                    else printf '%s\n' 'Usage: venv activate DIRECTORY | venv activate --private NAME' >&2; return 2; fi
                    _xq_env=${'$'}(cd -- "${'$'}_xq_target" && pwd -P) || return 1
                    [ -f "${'$'}_xq_env/.xerauq-venv" ] && [ -f "${'$'}_xq_env/pyvenv.cfg" ] || { printf '%s\n' 'Not a Xerauq Python environment.' >&2; return 1; }
                    [ "${'$'}(cat "${'$'}_xq_env/.xerauq-venv")" = '3.14' ] || { printf '%s\n' 'Incompatible Python environment version.' >&2; return 1; }
                    _xq_previous=${'$'}{__xq_venv-}
                    __xq_venv=${'$'}_xq_env
                    # Fail closed if CPython does not initialize a real isolated prefix.
                    if ! __xq_python_exec -I -S -c 'import sys, os; assert sys.prefix == os.environ["VIRTUAL_ENV"] and sys.prefix != sys.base_prefix' ; then
                        __xq_venv=${'$'}_xq_previous; return 1
                    fi
                    export VIRTUAL_ENV="${'$'}__xq_venv"
                    if ! __xq_python_refresh; then
                        __xq_venv=${'$'}_xq_previous
                        if [ -n "${'$'}__xq_venv" ]; then export VIRTUAL_ENV="${'$'}__xq_venv"; else unset VIRTUAL_ENV; fi
                        __xq_python_refresh || :
                        return 1
                    fi
                    printf 'Active Python environment: %s\n' "${'$'}__xq_venv";;
                deactivate) deactivate;;
                home) printf '%s\n' "${'$'}__xq_venv_root";;
                status) printf '%s\n' "${'$'}{__xq_venv:-No active Python environment}";;
                create) shift; __xq_python_base -I -S -c @CREATE@ "${'$'}@";;
                *) printf '%s\n' 'Usage: venv create [--private] DIRECTORY | venv activate [--private] DIRECTORY | venv home | venv status | deactivate';;
            esac
        }
        deactivate() {
            unset __xq_venv VIRTUAL_ENV
            __xq_python_refresh
        }
    """.trimIndent().replace("@CREATE@", shellQuote(create))
}
