"""Manual tool, not run by CI: run a packaged publisher built with -Pjava-ig-tools against a disposable local IG.

It needs a publisher jar built outside this repository, and it writes the upstream SUSHI version (3.21.1)
into the trial fsh.ini: update that when the port moves to a new upstream release.

Pass the publisher jar and a scratch root. The root may be reused for the FHIR package cache.
Each run creates a new IG directory. Package downloads require network access on a cold cache.
"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('publisher', type=Path)
parser.add_argument('scratch', type=Path)
args = parser.parse_args()
root = args.scratch.resolve()
root.mkdir(parents=True, exist_ok=True)
project = Path(tempfile.mkdtemp(prefix='trial-', dir=root)) / 'test-ig'
shutil.copytree(Path(__file__).resolve().parents[1] / 'sushi/tests/e2e/ig', project)
with (project / 'sushi-config.yaml').open('a', encoding='utf-8') as config:
    config.write('\nlicense: BSD-3-Clause\n')
(project / 'fsh.ini').write_text('[FSH]\nsushi-version = 3.21.1\n', encoding='utf-8')
(project / 'ig.ini').write_text(
    '[IG]\nig = fsh-generated/resources/ImplementationGuide-example.fhir-ig-tools.sushi-e2e.json\n'
    'template = #template\n', encoding='utf-8')
for folder in ('input/pagecontent', 'template/content', 'template/includes', 'template/layouts'):
    (project / folder).mkdir(parents=True, exist_ok=True)
(project / 'template/config.json').write_text(json.dumps({
    'template-parameters': ['copyrightyear', 'releaselabel'], 'extraTemplates': [],
    'defaults': {'Any': {'template-base': 'template/layout.html', 'base': '{{[type]}}-{{[id]}}.html'}}
}), encoding='utf-8')
(project / 'template/layout.html').write_text(
    '---\n---\n<html lang="en"><body>Fixture</body></html>\n', encoding='utf-8')
(project / 'input/pagecontent/index.md').write_text('# Example Guide\n', encoding='utf-8')
log = project.parent / 'publisher.log'
print(f'Publisher log at {log}', flush=True)
with log.open('wb') as output:
    process = subprocess.run(['java', f'-Duser.home={root}', '-jar', str(args.publisher.resolve()),
                              '-ig', str(project / 'ig.ini'), '-java-sushi', '-java-jekyll', '-tx', 'n/a'],
                             cwd=project.parent, stdout=output, stderr=subprocess.STDOUT, timeout=600)
if process.returncode:
    raise SystemExit(f'Publisher exited {process.returncode}')
messages = log.read_text(encoding='utf-8', errors='replace')
for engine in ('SUSHI', 'Jekyll'):
    if f'Using bundled Java {engine}' not in messages:
        raise SystemExit(f'{engine} did not run')
qa = json.loads((project / 'output/qa.json').read_text(encoding='utf-8'))
print({key: qa[key] for key in ('errs', 'warnings', 'hints', 'broken-links')})
if qa['errs'] or qa['broken-links']:
    raise SystemExit('Unexpected publisher QA errors or broken links')
if 'Fixture' not in (project / 'output/StructureDefinition-example-patient.html').read_text(encoding='utf-8'):
    raise SystemExit('Missing rendered profile')
