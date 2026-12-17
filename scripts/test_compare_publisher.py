import tempfile
import unittest
from pathlib import Path

from compare_publisher import compare, matches


class TestPublisherComparison(unittest.TestCase):
    def test_inventory_metadata_links_qa_and_static_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            a, b = Path(tmp) / 'reference', Path(tmp) / 'candidate'
            with self.assertRaises(ValueError):
                compare(a, b)
            for root in (a, b):
                (root / 'output').mkdir(parents=True)
                (root / 'fsh-generated/resources').mkdir(parents=True)
                (root / 'fsh-generated/resources/ImplementationGuide-ig.json').write_text(
                    '{"definition":{"resource":[{"isExample":true}]}}')
                (root / 'fsh-generated/fsh-link-references.md').write_text('[id]: first')
                (root / 'output/qa.json').write_text('{"warnings":1}')
                (root / 'output/index.html').write_text('<p id="p" class="a">same</p>')
                (root / 'output/site.css').write_bytes(b'body {}')
            (b / 'output/index.html').write_text('<p class="a" id="p">same</p>')
            self.assertTrue(matches(compare(a, b)))
            (b / 'fsh-generated/resources/ImplementationGuide-ig.json').write_text(
                '{"definition":{"resource":[{"isExample":false}]}}')
            (b / 'fsh-generated/fsh-link-references.md').write_text('[id]: second')
            (b / 'output/qa.json').write_text('{"warnings":2}')
            (b / 'output/site.css').write_bytes(b'body {} ')
            (b / 'output/index.html').rename(b / 'output/new.html')
            result = compare(a, b, ignores=())
            self.assertFalse(matches(result))
            changes = result['fsh-generated']['differences']
            self.assertEqual(changes[str(Path('resources/ImplementationGuide-ig.json'))]['changed_resource_indexes'], [0])
            self.assertIn('fsh-link-references.md', changes)
            self.assertEqual(set(result['output']['differences']), {'qa.json', 'site.css'})
            self.assertEqual(result['output']['missing'], ['index.html'])
            self.assertEqual(result['output']['extra'], ['new.html'])

    def test_run_records_are_ignored_by_default_but_must_exist(self):
        with tempfile.TemporaryDirectory() as tmp:
            a, b = Path(tmp) / 'reference', Path(tmp) / 'candidate'
            for root, warnings in ((a, 1), (b, 2)):
                (root / 'output/sub').mkdir(parents=True)
                (root / 'output/qa.json').write_text('{"warnings":%d}' % warnings)
                (root / 'output/sub/stamp.txt').write_text(str(warnings))
                (root / 'output/site.css').write_bytes(b'body {}')
            # No fsh-generated on either side: only output is compared.
            result = compare(a, b)
            self.assertEqual(set(result), {'output'})
            self.assertEqual(result['output']['ignored'], ['qa.json'])
            self.assertEqual(set(result['output']['differences']), {str(Path('sub/stamp.txt'))})
            result = compare(a, b, ignores=('output/qa.json', 'output/sub/*'))
            self.assertTrue(matches(result))
            self.assertEqual(set(compare(a, b, ignores=())['output']['differences']),
                             {'qa.json', str(Path('sub/stamp.txt'))})
            # An ignored file missing from one side is still reported.
            (b / 'output/qa.json').unlink()
            result = compare(a, b)
            self.assertEqual(result['output']['missing'], ['qa.json'])
            self.assertFalse(matches(result))
            # fsh-generated on one side only is an error, not a skipped stage.
            (a / 'fsh-generated').mkdir()
            (a / 'fsh-generated/x.json').write_text('{}')
            with self.assertRaises(ValueError):
                compare(a, b)


if __name__ == '__main__':
    unittest.main()
