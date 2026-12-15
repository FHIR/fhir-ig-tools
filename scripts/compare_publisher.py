"""Compare two complete publisher workspaces. Exit nonzero for any unexplained difference."""
import argparse
import filecmp
import json
from pathlib import Path

import domdiff


def compare(reference, candidate):
    report = {}
    for stage in ('fsh-generated', 'output'):
        left, right = reference / stage, candidate / stage
        for directory in (left, right):
            if not directory.is_dir() or not domdiff.walk(directory):
                raise ValueError(f'Missing or empty stage: {directory}')
        expected, actual = domdiff.walk(left), domdiff.walk(right)
        differences = {}
        for name in sorted(expected & actual):
            a, b = left / name, right / name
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
                         'differences': differences}
    return report


def matches(report):
    return all(not any(stage[key] for key in ('missing', 'extra', 'differences'))
               for stage in report.values())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reference', type=Path)
    parser.add_argument('candidate', type=Path)
    args = parser.parse_args()
    if args.reference.resolve() == args.candidate.resolve():
        parser.error('Use independent reference and candidate workspaces')
    try:
        result = compare(args.reference, args.candidate)
    except (ValueError, OSError) as exc:
        parser.error(str(exc))
    print(json.dumps(result, indent=2))
    raise SystemExit(0 if matches(result) else 1)
