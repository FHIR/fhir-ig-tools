"""Compare two complete publisher workspaces. Exit nonzero for any unexplained difference.

Files that record the run itself (date, duration, tool versions) differ between any two runs. Those named
in DEFAULT_IGNORES must still be present on both sides, but their content is not compared; the report lists
them under "ignored". Add patterns with --ignore, or compare everything with --no-default-ignores.
fsh-generated is compared when either workspace has it (an IG without FSH has none).
"""
import argparse
import filecmp
from fnmatch import fnmatchcase
import json
from pathlib import Path

import domdiff


# <stage>/<path> patterns (fnmatch; * also matches /). The publisher's QA reports carry the run's date and time.
DEFAULT_IGNORES = ('output/qa.json', 'output/qa.html', 'output/qa.min.html', 'output/qa.txt')


def compare(reference, candidate, ignores=DEFAULT_IGNORES):
    report = {}
    for stage in ('fsh-generated', 'output'):
        left, right = reference / stage, candidate / stage
        if stage == 'fsh-generated' and not left.exists() and not right.exists():
            continue
        for directory in (left, right):
            if not directory.is_dir() or not domdiff.walk(directory):
                raise ValueError(f'Missing or empty stage: {directory}')
        expected, actual = domdiff.walk(left), domdiff.walk(right)
        differences, ignored = {}, []
        for name in sorted(expected & actual):
            a, b = left / name, right / name
            if any(fnmatchcase(f'{stage}/{Path(name).as_posix()}', pattern) for pattern in ignores):
                ignored.append(name)
                continue
            if stage == 'output' and a.suffix.lower() in domdiff.HTML_EXT:
                delta = domdiff.compare_files(a, b)
                if delta:
                    differences[name] = {'location': delta[0], 'difference': delta[1]}
            elif not filecmp.cmp(a, b, shallow=False):
                detail = {'difference': 'bytes'}
                if a.match('ImplementationGuide-*.json'):
                    def resources(path):
                        return json.loads(path.read_text(encoding='utf-8-sig')).get('definition', {}).get('resource', [])
                    old, new = resources(a), resources(b)
                    detail['changed_resource_indexes'] = [
                        i for i in range(max(len(old), len(new)))
                        if old[i:i + 1] != new[i:i + 1]
                    ]
                differences[name] = detail
        report[stage] = {'reference_files': len(expected), 'candidate_files': len(actual),
                         'missing': sorted(expected - actual), 'extra': sorted(actual - expected),
                         'differences': differences, 'ignored': ignored}
    return report


def matches(report):
    return all(not any(stage[key] for key in ('missing', 'extra', 'differences'))
               for stage in report.values())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reference', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('--ignore', action='append', default=[], metavar='PATTERN',
                        help='also skip the content of files matching this <stage>/<path> pattern, '
                             'for example output/qa-tx.html (repeatable)')
    parser.add_argument('--no-default-ignores', action='store_true',
                        help='compare the content of ' + ', '.join(DEFAULT_IGNORES) + ' as well')
    args = parser.parse_args()
    if args.reference.resolve() == args.candidate.resolve():
        parser.error('Use independent reference and candidate workspaces')
    try:
        result = compare(args.reference, args.candidate,
                         ([] if args.no_default_ignores else list(DEFAULT_IGNORES)) + args.ignore)
    except (ValueError, OSError) as exc:
        parser.error(str(exc))
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if matches(result) else 1)
