"""Check compiled production dependencies with the JDK's jdeps. Run after Maven package."""
from pathlib import Path
import subprocess

adapters = {'org.hl7.fhir.jekyll.io.SiteFiles', 'org.hl7.fhir.sushi.utils.Fs'}
file_types = {'java.io.File', 'java.io.FileReader', 'java.io.FileWriter', 'java.io.FileInputStream',
              'java.io.FileOutputStream', 'java.io.RandomAccessFile', 'java.nio.file.Files',
              'java.nio.file.FileSystems', 'java.nio.channels.FileChannel',
              'java.nio.channels.AsynchronousFileChannel', 'java.util.zip.ZipFile', 'java.util.jar.JarFile'}
execution_types = {'java.lang.Process', 'java.lang.ProcessBuilder', 'java.lang.ProcessHandle',
                   'java.lang.reflect.Method', 'java.lang.ClassLoader'}
errors = []
for module in ('common', 'jekyll', 'sushi'):
    folder = Path(module, 'target', 'classes')
    result = subprocess.run(['jdeps', '-verbose:class', '-filter:none', str(folder)],
                            check=True, capture_output=True, text=True)
    classes = set()
    for line in result.stdout.splitlines():
        parts = line.split()
        if len(parts) < 3 or parts[1] != '->' or not parts[0].startswith('org.hl7.fhir.' + module + '.'):
            continue
        owner, dependency = parts[0], parts[2]
        classes.add(owner)
        if owner.split('$')[0] in adapters:
            continue
        # ManagedIoRuleTest checks individual File members in SUSHI, including these separator constants.
        if dependency == 'java.io.File' and owner in {'org.hl7.fhir.sushi.utils.NodePath',
                                                     'org.hl7.fhir.sushi.fhirdefs.DiskBasedVirtualPackage'}:
            continue
        # The SUSHI bytecode rule separately permits only the console descriptor constructor.
        if owner == 'org.hl7.fhir.sushi.App' and dependency == 'java.io.FileOutputStream':
            continue
        if dependency in file_types or (module != 'sushi' and (dependency in execution_types or
                dependency.startswith(('javax.script.', 'org.graalvm.polyglot.', 'org.mozilla.javascript.')))):
            errors.append(f'{owner} -> {dependency}')
    if not classes:
        raise SystemExit(f'No production classes found under {folder}')
    print(f'{module}: checked {len(classes)} classes')
if errors:
    raise SystemExit('\n'.join(sorted(errors)))
