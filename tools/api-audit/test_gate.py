import tempfile
import unittest
from pathlib import Path

from compare import ABSTRACT, PUBLIC, STATIC
from gate import baseline, check, guarded, signatures
from scan import PREFIX


def api(name, method='draw', access=PUBLIC):
    member = ['method', method, '()V'] if method else ['class', '-', '-']
    return ['geometry', 'lib.jar', 'Draw.kt', PREFIX + name, *member, str(access), 'PUBLIC', '-']


def indexed(*items):
    return {tuple(r[3:7]): r for r in items}


class GateTest(unittest.TestCase):
    def test_scope(self):
        for name in ('api/Draw', 'api/ParticleRecipe$Builder', 'math/Vec3', 'animation/AnimKeyframe'):
            self.assertTrue(guarded(api(name)))
        for name in ('api/procedural/Frame', 'api/EffectCallbacks', 'core/network/NetworkHandler'):
            self.assertFalse(guarded(api(name)))
        self.assertFalse(guarded(api('api/ParticleManager', 'getEngine')))

    def test_changes_with_frozen_additions(self):
        before = indexed(api('api/Draw', None))
        added = indexed(api('api/Draw'))
        check(before, before | added, added)
        with self.assertRaisesRegex(ValueError, 'removed'):
            check(before, before, added)
        with self.assertRaisesRegex(ValueError, 'static'):
            check(before, before | indexed(api('api/Draw', access=PUBLIC | STATIC)), added)
        with self.assertRaisesRegex(ValueError, 'abstract'):
            check(before, before | indexed(api('api/Draw', access=PUBLIC | ABSTRACT)), {})

    def test_hidden_members_and_empty_facades_do_not_leak(self):
        empty = api('api/DrawKt', None)
        empty[8] = 'FACADE'
        private = api('api/DrawKt')
        private[9] = 'INTERNAL'
        with tempfile.TemporaryDirectory() as d:
            inventory = Path(d) / 'jvm.tsv'
            inventory.write_text(''.join('\t'.join(row[1:]) + '\n' for row in (empty, private, api('api/Draw'))))
            self.assertEqual(signatures(Path(d), 'lib.jar'), indexed(api('api/Draw')))
            with self.assertRaisesRegex(ValueError, 'digest mismatch'):
                baseline(inventory)

    def test_reviewed_delta_cannot_override_published_contracts(self):
        owner = indexed(api('api/Draw', None))
        abstract = indexed(api('api/Draw', access=PUBLIC | ABSTRACT))
        with self.assertRaisesRegex(ValueError, 'new abstract member'):
            check(owner, owner | abstract, abstract)
        with self.assertRaisesRegex(ValueError, 'overlap'):
            check(owner | indexed(api('api/Draw')), owner | abstract, abstract)
        # Declaring a new interface with its own required methods is additive.
        check({}, owner | abstract, owner | abstract)
