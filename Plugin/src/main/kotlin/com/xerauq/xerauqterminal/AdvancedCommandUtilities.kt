package com.xerauq.xerauqterminal


internal object AdvancedCommandUtilities {
    private val helper = """
        # Proprietary command utilities.
        import argparse
        import csv
        import gzip
        import io
        import json
        import os
        import re
        import sqlite3
        import stat
        import sys
        import urllib.error
        import urllib.parse
        import urllib.request
        from pathlib import Path
        
        LIMIT = 512 * 1024 * 1024
        TEXT_LIMIT = 8 * 1024 * 1024
        
        
        def read_bounded(stream, limit):
            data = stream.read(limit + 1)
            if len(data) > limit:
                raise ValueError('Input exceeds size limit')
            return data
        
        
        def read_file(name, limit=TEXT_LIMIT):
            if name == '-':
                return read_bounded(sys.stdin.buffer, limit)
            if not Path(name).is_file():
                raise ValueError('Input must be a regular file')
            with Path(name).open('rb') as stream:
                if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                    raise ValueError('Input must be a regular file')
                return read_bounded(stream, limit)
        
        
        def write_new(name, writer):
            path = Path(name)
            with path.open('xb') as out:
                try:
                    writer(out)
                    out.flush()
                except BaseException:
                    try:
                        if os.path.samestat(os.fstat(out.fileno()), path.lstat()):
                            path.unlink()
                    except OSError:
                        pass
                    raise
        
        
        def copy_bounded(source, target, limit=LIMIT):
            total = 0
            while True:
                data = source.read(65536)
                if not data:
                    return total
                total += len(data)
                if total > limit:
                    raise ValueError('Data exceeds 512 MiB limit')
                target.write(data)
        
        
        def parse_json(data):
            def invalid(value):
                raise ValueError('Invalid JSON constant: ' + value)
            return json.loads(data, parse_constant=invalid)
        
        
        def render_json(value, compact=False):
            return json.dumps(value, ensure_ascii=True, allow_nan=False,
                              indent=None if compact else 2, separators=(',', ':') if compact else None)

        def query_tokens(expr):
            if not expr.startswith('.'):
                raise ValueError('Expected a path starting with .')
            i = 1
            tokens = []
            while i < len(expr):
                if expr[i] == '[':
                    i += 1
                    if expr[i:i+1] == ']':
                        tokens.append(('each', None)); i += 1
                    elif expr[i:i+1] == '"':
                        key, consumed = json.JSONDecoder().raw_decode(expr[i:])
                        i += consumed
                        if expr[i:i+1] != ']':
                            raise ValueError('Expected ]')
                        tokens.append(('key', key)); i += 1
                    else:
                        match = re.match(r'-?[0-9]+\]', expr[i:])
                        if not match:
                            raise ValueError('Expected array index, [] or quoted key')
                        tokens.append(('index', int(match.group()[:-1]))); i += len(match.group())
                else:
                    match = re.match(r'[A-Za-z_][A-Za-z0-9_]*', expr[i:])
                    if not match:
                        raise ValueError('Unsupported query syntax')
                    tokens.append(('key', match.group())); i += len(match.group())
                if i < len(expr) and expr[i] == '.':
                    i += 1
                    if i == len(expr) or expr[i] == '[':
                        raise ValueError('Expected property name after .')
                elif i < len(expr) and expr[i] != '[':
                    raise ValueError('Expected . or [')
            return tokens
        
        
        def split_query(expr):
            parts, start, quoted, escaped = [], 0, False, False
            for i, ch in enumerate(expr):
                if escaped:
                    escaped = False
                elif quoted and ch == '\\':
                    escaped = True
                elif ch == '"':
                    quoted = not quoted
                elif ch == '|' and not quoted:
                    parts.append(expr[start:i].strip()); start = i + 1
            parts.append(expr[start:].strip())
            if quoted or not all(parts) or len(parts) > 64:
                raise ValueError('Invalid or excessively long query')
            return parts
        
        
        def query(expr, value):
            values = [value]
            for part in split_query(expr):
                if part in ('keys', 'length', 'type'):
                    result = []
                    for item in values:
                        if part == 'keys':
                            if isinstance(item, dict): result.append(sorted(item))
                            elif isinstance(item, list): result.append(list(range(len(item))))
                            else: raise ValueError('keys requires object or array')
                        elif part == 'length':
                            if item is None: result.append(0)
                            elif isinstance(item, (dict, list, str)): result.append(len(item))
                            elif isinstance(item, (int, float)) and not isinstance(item, bool): result.append(abs(item))
                            else: raise ValueError('length unsupported for boolean')
                        else:
                            result.append('null' if item is None else 'boolean' if isinstance(item, bool) else 'object' if isinstance(item, dict) else 'array' if isinstance(item, list) else 'string' if isinstance(item, str) else 'number')
                    values = result
                    continue
                tokens = query_tokens(part)
                if len(tokens) > 64:
                    raise ValueError('Query too deep')
                for kind, key in tokens:
                    result = []
                    for item in values:
                        if kind == 'each':
                            if isinstance(item, dict): result.extend(item.values())
                            elif isinstance(item, list): result.extend(item)
                            else: raise ValueError('[] requires object or array')
                        elif item is None: result.append(None)
                        elif kind == 'key' and isinstance(item, dict): result.append(item.get(key))
                        elif kind == 'index' and isinstance(item, list): result.append(item[key] if -len(item) <= key < len(item) else None)
                        else: raise ValueError('Query does not match JSON value type')
                        if len(result) > 100000:
                            raise ValueError('Too many query results')
                    values = result
            return values
        
        
        def json_cmd(args):
            p = argparse.ArgumentParser(prog='xq jq', description='Limited jq-style paths, array iteration, keys, length, type and pipes; not full jq.')
            p.add_argument('-r', '--raw-output', action='store_true')
            p.add_argument('-c', '--compact-output', action='store_true')
            p.add_argument('query'); p.add_argument('input', nargs='?', default='-')
            a = p.parse_args(args)
            if len(a.query) > 4096: raise ValueError('Query too long')
            for value in query(a.query, parse_json(read_file(a.input))):
                print(value if a.raw_output and isinstance(value, str) else render_json(value, a.compact_output))
        
        
        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, req, fp, code, msg, headers, newurl):
                return None
        
        
        def http_cmd(args):
            p = argparse.ArgumentParser(prog='xq http', description='HTTP(S) client; no redirects or insecure TLS mode. Output defaults to stdout.')
            p.add_argument('-X', '--method', choices=['GET','HEAD','POST','PUT','PATCH','DELETE'], default='GET')
            p.add_argument('-H', '--header', action='append', default=[])
            p.add_argument('--data-file'); p.add_argument('-o', '--output')
            p.add_argument('--headers', action='store_true', help='Print response status and headers to stderr')
            p.add_argument('--timeout', type=float, default=15); p.add_argument('url')
            a = p.parse_args(args)
            u = urllib.parse.urlsplit(a.url)
            if u.scheme not in ('http','https') or not u.hostname or u.username is not None or u.password is not None:
                raise ValueError('Use HTTP(S) URL without embedded credentials')
            if not 0 < a.timeout <= 120: raise ValueError('Timeout must be >0 and <=120 seconds')
            headers = {'Accept-Encoding':'identity'}
            for line in a.header:
                name, sep, value = line.partition(':')
                if not sep or not re.fullmatch(r"[!#${'$'}%&'*+.^_`|~0-9A-Za-z-]+", name) or any(ord(c)<32 or ord(c)==127 for c in value):
                    raise ValueError('Invalid HTTP header')
                if name.lower() in ('content-length','transfer-encoding','host','connection','accept-encoding'):
                    raise ValueError('Header is managed by the HTTP client: '+name)
                headers[name] = value.strip()
            data = read_file(a.data_file) if a.data_file else None
            if data is not None and a.method in ('GET','HEAD'): raise ValueError('Select a request-body method with -X')
            request = urllib.request.Request(a.url, data=data, headers=headers, method=a.method)
            with urllib.request.build_opener(NoRedirect()).open(request, timeout=a.timeout) as response:
                if a.headers:
                    print('HTTP', response.status, file=sys.stderr)
                    for name, value in response.headers.items(): print(f'{name}: {value!r}', file=sys.stderr)
                expected = response.headers.get('Content-Length')
                size = int(expected) if expected is not None and a.method != 'HEAD' else None
                if size is not None and not 0 <= size <= LIMIT: raise ValueError('Response exceeds size limit')
                def save(out):
                    n = copy_bounded(response, out)
                    if size is not None and n != size: raise ValueError('Incomplete HTTP response')
                if a.output: write_new(a.output, save)
                else: save(sys.stdout.buffer)
        
        
        def sqlite_cmd(args):
            p = argparse.ArgumentParser(prog='xq sqlite', description='Read-only SQLite by default; --write explicitly permits changes and new databases.')
            p.add_argument('--write', action='store_true'); p.add_argument('database'); p.add_argument('sql', nargs='?')
            a = p.parse_args(args)
            path = Path(a.database).resolve()
            if not a.write and not path.is_file(): raise ValueError('Database must exist (use --write to create)')
            uri = path.as_uri() + ('?mode=rwc' if a.write else '?mode=ro')
            con = sqlite3.connect(uri, uri=True, isolation_level=None, timeout=5)
            try:
                if not a.write: con.execute('PRAGMA query_only=ON')
                con.execute('PRAGMA trusted_schema=OFF')
                def authorize(action, arg1, arg2, db, trigger):
                    if action in (sqlite3.SQLITE_ATTACH, sqlite3.SQLITE_DETACH): return sqlite3.SQLITE_DENY
                    if action == sqlite3.SQLITE_PRAGMA and (arg1 or '').lower() in ('query_only','trusted_schema','writable_schema'): return sqlite3.SQLITE_DENY
                    if action == sqlite3.SQLITE_FUNCTION and (arg2 or '').lower() == 'load_extension': return sqlite3.SQLITE_DENY
                    return sqlite3.SQLITE_OK
                con.set_authorizer(authorize)
                def run(sql):
                    cursor = con.execute(sql)
                    if cursor.description:
                        header = '\t'.join(json.dumps(d[0], ensure_ascii=True) for d in cursor.description)
                        print(header)
                        total = len(header) + 1
                        for count, row in enumerate(cursor):
                            if count >= 10000: raise ValueError('Result exceeds 10,000 rows; use LIMIT')
                            line = '\t'.join(render_json({'hex':v.hex()} if isinstance(v,bytes) else v, True) for v in row)
                            total += len(line) + 1
                            if total > 16*1024*1024: raise ValueError('Result exceeds 16 MiB; select fewer rows or columns')
                            print(line)
                    elif cursor.rowcount >= 0: print(f'{cursor.rowcount} row(s) affected')
                if a.sql is not None: run(a.sql)
                else:
                    if sys.stdin.isatty(): print('SQLite '+sqlite3.sqlite_version+' | '+('write enabled' if a.write else 'read-only')+' | .quit to exit')
                    pending = ''
                    while True:
                        try: line = input(('   ...> ' if pending else 'sqlite> ') if sys.stdin.isatty() else '')
                        except EOFError: break
                        except KeyboardInterrupt: print(); pending = ''; continue
                        if not pending and line.strip() in ('.quit','.exit'): break
                        pending += line+'\n'
                        if sqlite3.complete_statement(pending):
                            try: run(pending)
                            except (sqlite3.Error, ValueError) as e:
                                if not sys.stdin.isatty(): raise
                                print('sqlite: '+str(e), file=sys.stderr)
                            pending = ''
                    if pending.strip(): raise ValueError('Incomplete SQL statement; terminate with semicolon')
                if con.in_transaction:
                    con.rollback()
                    raise ValueError('Uncommitted transaction rolled back')
            finally: con.close()
        
        
        def convert_cmd(args):
            p = argparse.ArgumentParser(prog='xq convert', description='File conversions; destination must not exist.')
            p.add_argument('format', choices=['gzip','gunzip','hex','unhex','csv-json','json-csv','text'])
            p.add_argument('input'); p.add_argument('output')
            p.add_argument('--from-encoding', default='utf-8'); p.add_argument('--to-encoding', default='utf-8')
            a = p.parse_args(args)
            def save(out):
                if a.format in ('gzip','gunzip'):
                    if not Path(a.input).is_file(): raise ValueError('Input must be a regular file')
                    with open(a.input,'rb') as raw:
                        if not stat.S_ISREG(os.fstat(raw.fileno()).st_mode): raise ValueError('Input must be a regular file')
                        if os.fstat(raw.fileno()).st_size > LIMIT: raise ValueError('Input exceeds 512 MiB')
                        if a.format == 'gzip':
                            with gzip.GzipFile(fileobj=out, mode='wb', filename='', mtime=0) as z: copy_bounded(raw,z)
                            if out.tell() > LIMIT: raise ValueError('Output exceeds 512 MiB')
                        else:
                            with gzip.GzipFile(fileobj=raw, mode='rb') as z: copy_bounded(z,out)
                else:
                    data = read_file(a.input)
                    if a.format == 'hex': result = data.hex().encode('ascii')+b'\n'
                    elif a.format == 'unhex': result = bytes.fromhex(data.decode('ascii'))
                    elif a.format == 'text': result = data.decode(a.from_encoding).encode(a.to_encoding)
                    elif a.format == 'csv-json':
                        reader = csv.reader(io.StringIO(data.decode('utf-8-sig'), newline=''), strict=True)
                        names = next(reader, None)
                        if not names or len(set(names)) != len(names) or not all(names): raise ValueError('CSV requires unique nonempty headers')
                        rows = []
                        for row in reader:
                            if len(row) != len(names): raise ValueError('CSV row width differs from header')
                            rows.append(dict(zip(names,row)))
                            if len(rows)>100000: raise ValueError('Too many CSV rows')
                        result = (render_json(rows)+'\n').encode('utf-8')
                    else:
                        rows = parse_json(data)
                        if not isinstance(rows,list) or not rows or not all(isinstance(r,dict) for r in rows): raise ValueError('Expected nonempty JSON array of objects')
                        names = list(dict.fromkeys(k for row in rows for k in row))
                        if not names: raise ValueError('No columns')
                        text = io.StringIO(newline=''); writer = csv.DictWriter(text, fieldnames=names); writer.writeheader()
                        for row in rows:
                            if any(isinstance(v,(dict,list)) for v in row.values()): raise ValueError('Nested JSON is not supported in CSV')
                            writer.writerow(row)
                        result = text.getvalue().encode('utf-8')
                    if len(result)>LIMIT: raise ValueError('Output exceeds size limit')
                    out.write(result)
            write_new(a.output, save)
        
        
        def main():
            try:
                {'jq':json_cmd,'http':http_cmd,'sqlite':sqlite_cmd,'convert':convert_cmd}[sys.argv[1]](sys.argv[2:])
            except KeyboardInterrupt:
                print('\nCancelled',file=sys.stderr); return 130
            except (OSError, ValueError, LookupError, OverflowError, RecursionError, sqlite3.Error, csv.Error, urllib.error.URLError) as e:
                print('xq '+sys.argv[1]+': '+repr(str(e)),file=sys.stderr); return 1
            return 0
        
        if __name__ == '__main__': sys.exit(main())
    """.trimIndent()

    fun shellFunctions(): String = """
        xq() {
            case "${'$'}{1-}" in
                jq|http|sqlite|convert)
                    if ! command -v __xq_python_base >/dev/null 2>&1; then
                        printf '%s\n' 'Advanced xq utilities require the bundled CPython runtime.' >&2
                        return 127
                    fi

                    PYTHONPATH='' __xq_python_base -s -P -c @HELPER@ "${'$'}@" ;;
                *) __xq_native_utilities "${'$'}@" ;;
            esac
        }
    """.trimIndent().replace("@HELPER@", shellQuote(helper))
}
