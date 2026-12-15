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
            result = compare(a, b)
            self.assertFalse(matches(result))
            changes = result['fsh-generated']['differences']
            self.assertEqual(changes[str(Path('resources/ImplementationGuide-ig.json'))]['changed_resource_indexes'], [0])
            self.assertIn('fsh-link-references.md', changes)
            self.assertEqual(set(result['output']['differences']), {'qa.json', 'site.css'})
            self.assertEqual(result['output']['missing'], ['index.html'])
            self.assertEqual(result['output']['extra'], ['new.html'])


if __name__ == '__main__':
    unittest.main()
