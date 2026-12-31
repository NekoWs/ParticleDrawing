import unittest

from check_docs import check_links, parse


class CheckDocsTest(unittest.TestCase):
    def test_relative_paths_fragments_images_and_directories(self):
        docs = {
            'doc/index.md': (
                '# Start\n[here](#start) [up](../) [docs](/doc/)\n'
                '[guide](./my%20guide.md?plain=1#%E7%AB%A0-api)\n'
                '[![logo](../images/logo.png)](<my guide.md> "guide")\n'
                '[source]: ../src/Main.kt#L10-L15\n'
            ),
            'doc/my guide.md': '## 章 `API`',
        }
        files = set(docs) | {'images/logo.png', 'src/Main.kt'}
        self.assertEqual(check_links(docs, files), (7, []))

    def test_reports_every_broken_link_with_source_line(self):
        docs = {
            'doc/index.md': (
                '# Index\n\n[x](../readme.md) [y](../README.md#gone)\n'
                '![image](missing.png) [local](../AGENTS.md)\n[escape](../../README.md)'
            ),
            'README.md': '# Hello',
        }
        self.assertEqual(check_links(docs, set(docs)), (5, [
            'doc/index.md:3: missing or untracked path: ../readme.md',
            'doc/index.md:3: missing anchor: ../README.md#gone',
            'doc/index.md:4: missing or untracked path: missing.png',
            'doc/index.md:4: missing or untracked path: ../AGENTS.md',
            'doc/index.md:5: missing or untracked path: ../../README.md',
        ]))

    def test_only_project_master_blobs_are_checked_offline(self):
        repo = 'https://github.com/NekoWs/ParticleDrawing'
        docs = {
            'doc/index.md': (
                f'[ok]({repo}/blob/master/README.md#api)\n'
                f'[bad]({repo}/blob/master/README.md#old)\n'
                f'[missing]({repo}/blob/master/gone.md)\n'
                f'[tag]({repo}/blob/v1/gone.md) [issues]({repo}/issues)\n'
                '[other](https://github.com/other/ParticleDrawing/blob/master/gone.md)\n'
                '[mail](mailto:example@example.org) [web](//example.org/missing)'
            ),
            'README.md': '## API',
        }
        self.assertEqual(check_links(docs, set(docs)), (3, [
            f'doc/index.md:2: missing anchor: {repo}/blob/master/README.md#old',
            f'doc/index.md:3: missing or untracked path: {repo}/blob/master/gone.md',
        ]))

    def test_github_headings_and_legacy_aliases(self):
        anchors, _ = parse(
            '## 3.2 外观 `look`\n## [API](guide.md) / Kotlin（示例） ###\n'
            '### Title\n### Title-1\n### TITLE!\n<a id="旧标题"></a> <a name="old"></a>'
        )
        self.assertEqual(anchors, {
            '32-外观-look', 'api--kotlin示例', 'title', 'title-1', 'title-2', '旧标题', 'old',
        })

    def test_ignores_code_and_preserves_line_numbers(self):
        anchors, links = parse(
            '````md\n## Fake\n```\n[example](fake.md)\n````\n'
            '  ~~~text\n[example](fake.md)\n  ~~~~\n'
            '`[example](fake.md)` and [`real`](real.md)\n'
        )
        self.assertEqual(anchors, set())
        self.assertEqual(links, [(9, 'real.md')])

    def test_comments_and_quoted_examples_do_not_hide_live_links(self):
        anchors, links = parse(
            '> ```md\n> [example](example.md)\n> ```\n'
            '<!--\n# Draft\n[hidden](hidden.md)\n--> [visible](visible.md)\n'
            '<!-- [hidden](hidden.md) --> `<!--`\n# Real\n'
        )
        self.assertEqual(anchors, {'real'})
        self.assertEqual(links, [(7, 'visible.md')])


if __name__ == '__main__':
    unittest.main()
