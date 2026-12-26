#!/usr/bin/env python3
"""Set the per-app GLSL version override in a drirc file.

    set_dric_gl_version.py <file> <package> <version>

<version> is Mesa's integer form: 300 = GLSL 3.00, 310 = 3.10, 320 = 3.20.
The value is the one in the drirc's
`<option name="force_glsl_version" value="..."/>` inside the
`<application ... executable="<package>">` block.

"none" means "not forced", and that is the value 0: Mesa applies the GLSL
version only when it is greater than zero. It is not the absence of the
option, because the port reads the image's file FIRST and the runtime file
SECOND, and a runtime file can only OVERRIDE an option -- never remove one.
A file with the option missing leaves the image's value in force.

A package the file does not mention gets an application block of its own,
with the option in it: the file being edited is the person's own copy, and
it is the copy Mesa reads for that package.

Prints the previous value on stdout so a caller can log it.
"""
import re
import sys

# "Not forced", in Mesa's integer form.
NOT_FORCED = "0"

# The versions that mean "do not force a version".
NONE_WORDS = ("none", "remove", "off")


def application_block(pkg):
    """The pattern of the application block of one package."""
    return re.compile(
        r'(<application\b[^>]*\bexecutable="' + re.escape(pkg) + r'"[^>]*>)(.*?)(</application>)',
        re.S)


def option_pattern():
    """The pattern of the GLSL version option."""
    return re.compile(r'(<option\s+name="force_glsl_version"\s+value=")([^"]*)(")')


def add_block(text, pkg, version):
    """Adds an application block for a package the file does not mention."""
    found = re.search(r'([ \t]*)<application\b', text)
    indent = found.group(1) if found else '    '
    inner = indent + '  '
    block = (indent + '<application name="' + pkg + '" executable="' + pkg + '">\n'
             + inner + '<option name="force_glsl_version" value="' + version + '" />\n'
             + indent + '</application>\n')
    device = re.search(r'</device>', text)
    if device is None:
        raise ValueError('no <device> element in the file')
    return text[:device.start()] + block + text[device.start():]


def main():
    if len(sys.argv) != 4:
        print(__doc__, file=sys.stderr)
        return 2
    path, pkg, version = sys.argv[1], sys.argv[2], sys.argv[3]
    with open(path, encoding='utf-8') as f:
        text = f.read()

    block = application_block(pkg)
    m = block.search(text)
    if m is None:
        if version in NONE_WORDS:
            # The package is not in the file, so there is nothing to override.
            print('none')
            return 0
        # The package is not in the file: it gets a block of its own.
        text = add_block(text, pkg, version)
        with open(path, 'w', encoding='utf-8') as f:
            f.write(text)
        print('none')
        return 0

    body = m.group(2)
    opt = option_pattern()
    om = opt.search(body)
    if om is None:
        # The option is not in the block, so it is put in. The value is the one
        # that was asked for, or zero for "not forced" -- the image's file may
        # pin a version for this package, and only a value can override it.
        value = NOT_FORCED if version in NONE_WORDS else version
        found = re.search(r'([ \t]*)<option\s+name="force_gl_renderer"[^>]*/>\n', body)
        if found is None:
            found = re.search(r'([ \t]*)<option\b[^>]*/>\n', body)
        if found is None:
            print(f'no option to put the version next to for {pkg}', file=sys.stderr)
            return 1
        indent = found.group(1)
        ins = (indent + '<option name="force_glsl_version" value="' + value + '" />\n')
        body = body[:found.end()] + ins + body[found.end():]
        text = text[:m.start(2)] + body + text[m.end(2):]
        with open(path, 'w', encoding='utf-8') as f:
            f.write(text)
        print('none')
        return 0

    previous = om.group(2)
    value = NOT_FORCED if version in NONE_WORDS else version
    new_body = body[:om.start(2)] + value + body[om.end(2):]
    text = text[:m.start(2)] + new_body + text[m.end(2):]

    with open(path, 'w', encoding='utf-8') as f:
        f.write(text)
    print(previous)
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except ValueError as e:
        print(str(e), file=sys.stderr)
        sys.exit(1)
