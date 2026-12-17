"""Manual tool, not run by CI: exercise the upstream and Java SUSHI compilers on the same Windows/Linux fixture.

It needs a local fsh-sushi install and the package registry, and it names the upstream version (3.21.1)
this port tracks: update that when the port moves to a new upstream release.

Pass the path to fsh-sushi 3.21.1 dist/app.js and an empty work directory.
Both compilers need registry access on first use. The trial keeps all logs and files.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess


def inventory(directory):
    return {p.relative_to(directory).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in directory.rglob('*') if p.is_file()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('upstream', type=Path)
    parser.add_argument('workspace', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    work = args.workspace.resolve()
    work.mkdir(parents=True, exist_ok=True)
    if any(work.iterdir()):
        parser.error('Use an empty workspace')
    app = args.upstream.resolve()
    version = json.loads((app.parents[1] / 'package.json').read_text(encoding='utf-8'))['version']
    if version != '3.21.1':
        parser.error(f'Expected fsh-sushi 3.21.1, got {version}')
    env = dict(os.environ, HOME=str(work), USERPROFILE=str(work))
    cache = work / '.fhir/packages'
    engines = {
        'upstream': ['node', str(app)],
        'java': ['java', f'-Dsushi.fhirCache={cache}', '-jar', str(root / 'sushi/target/sushi.jar')],
    }
    results = {}
    for name, command in engines.items():
        project = work / name
        shutil.copytree(root / 'sushi/tests/e2e/ig', project)
        fsh = project / 'input/fsh'
        (fsh / 'sub').mkdir()
        (fsh / 'example.fsh').rename(fsh / 'sub/example.fsh')
        examples = project / 'input/examples'
        examples.mkdir(exist_ok=True)
        (examples / 'Patient-one.xml').write_text(
            '<Patient xmlns="http://hl7.org/fhir"><id value="one"/><active value="true"/></Patient>\n',
            encoding='utf-8')
        args = command + ['build', str(project), '-o', str(project)]
        if name == 'java':
            args.extend(['--sushi-version', version])
        log = work / f'{name}.log'
        with log.open('wb') as output:
            result = subprocess.run(args, env=env, stdout=output, stderr=subprocess.STDOUT, timeout=300)
        if result.returncode:
            raise SystemExit(f'{name} exited {result.returncode}. See {log}')
        generated = project / 'fsh-generated'
        guide = next((generated / 'resources').glob('ImplementationGuide-*.json'))
        entries = json.loads(guide.read_text(encoding='utf-8'))['definition']['resource']
        if not any(r['reference']['reference'] == 'Patient/one' for r in entries):
            raise SystemExit(f'{name} omitted the XML Patient')
        results[name] = inventory(generated)
    expected, actual = results.values()
    changed = sorted(k for k in expected.keys() | actual.keys() if expected.get(k) != actual.get(k))
    if changed:
        raise SystemExit('Different files: ' + ', '.join(changed))
    print(f'{len(expected)} files byte-identical. Logs in {work}')


if __name__ == '__main__':
    main()
